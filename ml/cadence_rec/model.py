"""Looped sparse-adapter ranker, adapted from ai-dev/tiny_trm/loop_min.py.

The design keeps one transformer-like block and reuses it for several iterations.
"""
from __future__ import annotations
import math
from typing import Optional
import torch
from torch import nn
import torch.nn.functional as F


class SparseLoRA(nn.Module):
    """Frozen ternary projection with a small trainable rank-r correction."""
    def __init__(self, in_features: int, out_features: int, rank: int = 4, density: float = .5,
                 seed: int = 1234):
        super().__init__()
        g = torch.Generator().manual_seed(seed + in_features * 31 + out_features * 17)
        mask = torch.rand(out_features, in_features, generator=g) < density
        choices = torch.tensor([-0.25, 0.20, 1.0])
        w = choices[torch.randint(0, 3, (out_features, in_features), generator=g)] * mask
        self.register_buffer("W_frozen", w)
        self.A = nn.Parameter(torch.empty(out_features, rank))
        self.B = nn.Parameter(torch.empty(rank, in_features))
        nn.init.normal_(self.A, std=.02)
        nn.init.normal_(self.B, std=.02)

    def forward(self, x: torch.Tensor) -> torch.Tensor:
        # x: (..., in_features)
        # W_frozen: (out_features, in_features) -> (..., out_features)
        frozen_part = F.linear(x, self.W_frozen)
        # trainable correction: A @ (B @ x)
        # B: (rank, in_features), A: (out_features, rank)
        x_flat = x.reshape(-1, x.shape[-1])
        correction = F.linear(F.linear(x_flat, self.B), self.A)
        # reshape back
        if x.ndim > 1:
            correction = correction.reshape(x.shape[:-1] + (-1,))
        else:
            correction = correction.squeeze()
        return frozen_part + correction


class LoopBlock(nn.Module):
    """A single shared block run repeatedly, with memory-only recurrence."""
    def __init__(self, d_model=32, n_heads=4, d_inner=64, n_iter=3, lora_rank=4,
                 alpha_init=.7):
        super().__init__()
        if d_model % n_heads:
            raise ValueError("d_model must be divisible by n_heads")
        self.d_model, self.n_heads, self.d_inner, self.n_iter = d_model, n_heads, d_inner, n_iter
        self.head_dim = d_model // n_heads
        self.q_proj = SparseLoRA(d_model, d_model, lora_rank, seed=10)
        self.k_proj = SparseLoRA(d_model, d_model, lora_rank, seed=20)
        self.v_proj = SparseLoRA(d_model, d_model, lora_rank, seed=30)
        self.o_proj = SparseLoRA(d_model, d_model, lora_rank, seed=40)
        self.ff1 = SparseLoRA(d_model, d_inner, lora_rank, seed=50)
        self.ff2 = SparseLoRA(d_inner, d_model, lora_rank, seed=60)
        self.gate = SparseLoRA(2 * d_model, 4, lora_rank, seed=70)
        self.stream_norm = nn.LayerNorm(d_model)
        self.qk_scale = nn.Parameter(torch.ones(n_heads))
        init_logit = math.log(alpha_init / (1 - alpha_init))
        self.alpha_logit = nn.Parameter(torch.full((d_model,), init_logit))
        self.iter_embedding = nn.Parameter(torch.randn(n_iter, d_model) * .02)

    def _qk_norm(self, x: torch.Tensor) -> torch.Tensor:
        """RMS normalization independently per head, then per-head scale."""
        # x: (B, L, d_model) -> (B, n_heads, L, head_dim)
        B, L, _ = x.shape
        x_ = x.view(B, L, self.n_heads, self.head_dim)
        # RMS: divide by sqrt(mean of squares per head)
        x_ = x_ / (x_.pow(2).mean(dim=-1, keepdim=True).add(1e-6).sqrt())
        # scale by learned per-head scale
        return x_ * self.qk_scale.view(1, 1, self.n_heads, 1)

    def forward(self, x: torch.Tensor) -> torch.Tensor:
        """x: (B, L, d_model)"""
        h = x
        memory = torch.zeros(h.shape[-1], device=h.device)  # per-channel memory
        outputs = []
        alpha = torch.sigmoid(self.alpha_logit).view(1, 1, -1)  # (1,1,d_model)
        causal = torch.triu(torch.ones(x.shape[1], x.shape[1],
                                       device=x.device, dtype=torch.bool), 1)
        for i in range(self.n_iter):
            hn = self.stream_norm(h)
            # memory-only recurrence (scalar memory aggregated across batch)
            memory = alpha[:, 0, :] * memory + (1 - alpha[:, 0, :]) * hn.mean(dim=1)
            e = self.iter_embedding[i].expand(h.shape[0], -1)  # (B, d_model)
            gains = torch.tanh(self.gate(torch.cat([memory, e], dim=-1)))  # (B, 4)

            # projections with gains scaling
            q = self._qk_norm(self.q_proj(hn) * gains[:, None, 0:1])  # (B, L, d_model)
            k = self._qk_norm(self.k_proj(hn) * gains[:, None, 1:2])
            v = self.v_proj(hn) * gains[:, None, 2:3]  # (B, L, d_model)

            # causal attention
            # reshape to (B, n_heads, L, head_dim)
            q_h = q.view(h.shape[0], h.shape[1], self.n_heads, self.head_dim).transpose(1, 2)  # (B, n_heads, L, head_dim)
            k_h = k.view(h.shape[0], h.shape[1], self.n_heads, self.head_dim).transpose(1, 2)
            v_h = v.view(h.shape[0], h.shape[1], self.n_heads, self.head_dim).transpose(1, 2)

            att = (q_h @ k_h.transpose(-2, -1)) / math.sqrt(self.head_dim)  # (B, n_heads, L, L)
            att = att.masked_fill(causal[None, :, :], -torch.inf).softmax(-1)  # (B, n_heads, L, L)
            att_v = (att @ v_h).transpose(1, 2).reshape(h.shape[0], h.shape[1], -1)  # (B, L, d_model)

            # ffn
            ff = self.ff2(F.gelu(self.ff1(hn))) * gains[:, None, 3:4]  # (B, L, d_model)

            h = h + att_v + ff
            outputs.append(h)
        return torch.stack(outputs, dim=0).mean(0)


class LoopedTrackRanker(nn.Module):
    """Predict the next track ID from a causal listening history."""
    def __init__(self, n_tracks=64, d_model=32, n_heads=4, d_inner=64, n_iter=3,
                 lora_rank=4, max_len=12, tie_head=False, alpha_init=.7):
        super().__init__()
        self.n_tracks, self.d_model, self.n_heads, self.d_inner = n_tracks, d_model, n_heads, d_inner
        self.n_iter, self.lora_rank, self.max_len, self.alpha_init = n_iter, lora_rank, max_len, alpha_init
        self.track_embedding = nn.Embedding(n_tracks, d_model)
        self.position_embedding = nn.Embedding(max_len, d_model)
        self.block = LoopBlock(d_model, n_heads, d_inner, n_iter, lora_rank, alpha_init)
        self.head = nn.Linear(d_model, n_tracks, bias=False)
        self.tie_head = tie_head
        if tie_head:
            self.head.weight = self.track_embedding.weight

    def forward(self, track_ids: torch.Tensor) -> torch.Tensor:
        if track_ids.shape[1] > self.max_len:
            raise ValueError("session exceeds max_len")
        pos = torch.arange(track_ids.shape[1], device=track_ids.device)
        x = self.track_embedding(track_ids) + self.position_embedding(pos)[None]  # (B, L, d_model)
        return self.head(self.block(x))  # (B, L, n_tracks)


def count_params(model: nn.Module) -> tuple[int, int]:
    return sum(p.numel() for p in model.parameters()), sum(p.numel() for p in model.parameters() if p.requires_grad)
