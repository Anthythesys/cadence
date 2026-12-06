"""numpy-only ranker inference for Android/Kotlin consumption."""

import json
import math
from pathlib import Path
import numpy as np
from typing import List


def _gelu(x):
    """PyTorch-accurate GELU using the error function."""
    return 0.5 * x * (1.0 + np.vectorize(math.erf, otypes=[float])(x / math.sqrt(2.0)))


class RankerInference:
    """Load a model export and run forward with numpy only."""
    def __init__(self, config: dict, arrays: dict):
        self.n_tracks = config["n_tracks"]
        self.d_model = config["d_model"]
        self.n_heads = config["n_heads"]
        self.d_inner = config["d_inner"]
        self.n_iter = config["n_iter"]
        self.lora_rank = config["lora_rank"]
        self.max_len = config["max_len"]
        self.alpha_init = config["alpha_init"]
        self.head_dim = self.d_model // self.n_heads

        # Embeddings (required)
        self.track_emb = arrays["track_embedding_weight"]       # (n_tracks, d_model)
        self.pos_emb   = arrays["position_embedding_weight"]     # (max_len, d_model)

        # Norm on stream input
        self.norm_weight = arrays["block_stream_norm_weight"]    # (d_model,)
        self.norm_bias   = arrays["block_stream_norm_bias"]      # (d_model,)

        # Per-head QK scale
        self.qk_scale = arrays.get("block_qk_scale", np.ones(self.n_heads))  # (n_heads,)

        # Alpha logit -> sigmoid gives per-channel alpha
        self.alpha_logit = arrays.get("block_alpha_logit", np.zeros(self.d_model))

        # Iteration embedding
        self.iter_embedding = arrays.get("block_iter_embedding")  # (n_iter, d_model)

        # Projections – each is a SparseLoRA: W_frozen + B @ A
        # Q, K, V, O
        self._load_lora(arrays, "q_proj")
        self._load_lora(arrays, "k_proj")
        self._load_lora(arrays, "v_proj")
        self._load_lora(arrays, "o_proj")
        # FF layers
        self.ff1_W = arrays.get("block_ff1_W_frozen")
        self.ff1_A = arrays.get("block_ff1_A")
        self.ff1_B = arrays.get("block_ff1_B")
        self.ff2_W = arrays.get("block_ff2_W_frozen")
        self.ff2_A = arrays.get("block_ff2_A")
        self.ff2_B = arrays.get("block_ff2_B")
        # Gate
        self.gate_W = arrays.get("block_gate_W_frozen")
        self.gate_A = arrays.get("block_gate_A")
        self.gate_B = arrays.get("block_gate_B")
        # Head
        self.head_weight = arrays["head_weight"]  # (n_tracks, d_model)

    def _load_lora(self, arrays: dict, name: str):
        key = f"block_{name}_"
        w = arrays.get(f"{key}W_frozen")
        a = arrays.get(f"{key}A")
        b = arrays.get(f"{key}B")
        setattr(self, f"{name}_W", w)
        setattr(self, f"{name}_A", a)
        setattr(self, f"{name}_B", b)

    def _sparse_lora(self, x: np.ndarray, W: np.ndarray, A: np.ndarray, B: np.ndarray) -> np.ndarray:
        """SparseLoRA forward: y = x @ W.T + (x @ B.T) @ A.T"""
        frozen = x @ W.T                          # (..., out)
        correction = (x @ B.T) @ A.T              # (..., out)
        return frozen + correction

    def _layer_norm(self, h: np.ndarray) -> np.ndarray:
        """LayerNorm over last dim, eps=1e-5, biased variance."""
        mu = h.mean(axis=-1, keepdims=True)       # (1, L, 1)
        var = (h - mu) ** 2
        var_mean = var.mean(axis=-1, keepdims=True)  # biased (no -1)
        return self.norm_weight * (h - mu) * (var_mean + 1e-5) ** (-0.5) + self.norm_bias

    def _qk_norm(self, x: np.ndarray) -> np.ndarray:
        """RMS normalize per head, then apply learned per-head scale."""
        # x: (1, L, d_model) -> view (1, L, n_heads, head_dim)
        B, L, _ = x.shape
        x_ = x.reshape(B, L, self.n_heads, self.head_dim)   # (B, L, H, dh)
        rms = np.sqrt((x_ ** 2).mean(axis=-1, keepdims=True) + 1e-6)  # (B, L, H, 1)
        x_ = x_ / rms
        x_ = x_ * self.qk_scale[np.newaxis, np.newaxis, :, np.newaxis]  # broadcast (1,1,H,1)
        return x_.reshape(B, L, self.d_model)

    def forward_numpy(self, track_ids: np.ndarray) -> np.ndarray:
        """Run full forward pass in numpy, returning logits (L, n_tracks)."""
        if track_ids.size == 0:
            return np.zeros((0, self.n_tracks), dtype=np.float32)

        # Ensure 1D or 2D input
        if track_ids.ndim == 0:
            track_ids = track_ids.reshape(1)
        if track_ids.ndim == 1:
            track_ids = track_ids[None]  # (1, L)
        B, L = track_ids.shape

        # Embedding lookup
        x = self.track_emb[track_ids]             # (1, L, d_model)
        pos = self.pos_emb[np.arange(L)]          # (L, d_model)
        h = x + pos[None, :]                      # (1, L, d_model)

        # Memory & alpha
        memory = np.zeros(self.d_model, dtype=h.dtype)   # (d_model,)
        alpha = 1.0 / (1.0 + np.exp(-self.alpha_logit))    # (d_model,), sigmoid
        causal = np.triu(np.ones((L, L), dtype=bool), 1)   # (L, L) bool mask

        outputs = []
        for i in range(self.n_iter):
            # Layer norm
            hn = self._layer_norm(h)                 # (1, L, d_model)

            # Memory recurrence: alpha*memory + (1-alpha)*hn.mean(dim=1)
            hn_mean = hn.mean(axis=1)                # (1, d_model)
            memory = alpha * memory + (1.0 - alpha) * hn_mean[0]  # (d_model,)

            # Iteration embedding & gains
            e = self.iter_embedding[i]               # (d_model,)
            cat = np.concatenate([memory[None], e[None]], axis=-1)  # (1, 2*d_model)
            gate_out = self._sparse_lora(cat, self.gate_W, self.gate_A, self.gate_B)  # (1, 4)
            gains = np.tanh(gate_out)                 # (1, 4)

            # Projections with gains
            q_out = self._sparse_lora(hn, self.q_proj_W, self.q_proj_A, self.q_proj_B) * gains[:, None, 0:1]
            k_out = self._sparse_lora(hn, self.k_proj_W, self.k_proj_A, self.k_proj_B) * gains[:, None, 1:2]
            v_out = self._sparse_lora(hn, self.v_proj_W, self.v_proj_A, self.v_proj_B) * gains[:, None, 2:3]
            q = self._qk_norm(q_out)
            k = self._qk_norm(k_out)

            # Attention: reshape to (B, H, L, dh)
            q_h = q.reshape(B, L, self.n_heads, self.head_dim).transpose(0, 2, 1, 3)   # (B, H, L, dh)
            k_h = k.reshape(B, L, self.n_heads, self.head_dim).transpose(0, 2, 1, 3)
            v_h = v_out.reshape(B, L, self.n_heads, self.head_dim).transpose(0, 2, 1, 3)

            scores = (q_h @ k_h.transpose(0, 1, 3, 2)) / math.sqrt(self.head_dim)      # (B, H, L, L)
            scores = np.where(causal[None], -np.inf, scores)
            att = np.exp(scores - scores.max(axis=-1, keepdims=True))                  # numerically stable softmax numerator
            att = att / att.sum(axis=-1, keepdims=True)                                 # softmax
            # att_v = (att @ v_h).transpose(1, 2).reshape(B, L, d_model)
            att_v = att @ v_h                            # (B, H, L, dh)
            att_v = att_v.transpose(0, 2, 1, 3).reshape(B, L, self.d_model)  # (B, L, d_model)

            # FFN: ff2(gelu(ff1(hn))) * gains[:, None, 3:4]
            ff1_out = self._sparse_lora(hn, self.ff1_W, self.ff1_A, self.ff1_B)        # (1, L, d_inner)
            ff_gelu = _gelu(ff1_out)
            ff_out = self._sparse_lora(ff_gelu, self.ff2_W, self.ff2_A, self.ff2_B) * gains[:, None, 3:4]  # (1, L, d_model)

            h = h + att_v + ff_out
            outputs.append(h.copy())

        # Mean across iterations
        collected = np.stack(outputs, axis=0)           # (n_iter, B, L, d_model)
        out = collected.mean(axis=0)                     # (B, L, d_model)

        # Linear head
        logits = out @ self.head_weight.T                # (B, L, n_tracks)
        return logits[0]                                 # (L, n_tracks)

    def scores(self, session: np.ndarray) -> np.ndarray:
        """Return score vector over tracks for a single session.

        session: numpy array of track IDs (length L)
        Returns logits at the LAST position: (n_tracks,)
        """
        if session.ndim > 1 and session.shape[0] == 1:
            session = session[0]
        logits = self.forward_numpy(session[None])       # (L, n_tracks)
        if logits.shape[0] == 1:
            return logits[0]
        return logits[-1]                                # (n_tracks,)

    def top_k(self, session: np.ndarray, k: int = 5) -> List[int]:
        """Return k distinct track IDs with highest scores."""
        scores = self.scores(session)                    # (n_tracks,)
        indices = np.argsort(-scores)[:k]
        return [int(x) for x in indices]

    @classmethod
    def load(cls, path: str) -> tuple:
        """Load manifest.json, return (config, ranker_instance)."""
        from cadence_rec.export import load_export as _load_export
        config, arrays = _load_export(str(path))
        instance = cls(config, arrays)
        return config, instance

    @classmethod
    def from_dir(cls, path: str) -> "RankerInference":
        """Convenience: return just the ranker instance."""
        _, instance = cls.load(path)
        return instance
