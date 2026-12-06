# cadence ML core

Python ML core for the Android music app `cadence` (codename). Trains a small
looped ranker over track IDs and exports artifacts that Android / Kotlin can
consume.

## Architecture

Adapted from the private repo `Anthythesys/ai-dev` — file
`tiny_trm/loop_min.py` (design only; code here is an adaptation, not a copy).

The model, `LoopedTrackRanker`, is a single transformer-like block whose
weights are **shared across `n_iter` passes** (depth comes from iteration, not
from stacked layers):

- **`SparseLoRA`** projections everywhere: a frozen ternary substrate `W`
  (values in `{-0.25, +0.20, +1.00}` at ~50% density) plus a trainable
  rank-4 correction `y = W_frozen @ x + A @ (B @ x)`.
- **Memory-only recurrence, no momentum**: `m_k = alpha * m_{k-1} + (1 - alpha) * h_k`,
  with per-channel learnable `alpha = sigmoid(logit)` (init alpha = 0.7).
- **`IterGate(m, e_k)`** produces 4 `tanh` gains in `(-1, 1)` that scale the
  q, k, v and FFN contributions; `e_k` is a learned iteration embedding.
- **`qk_norm`**: unit-RMS normalization per attention head on q and k plus a
  learned per-head scale. **`stream_norm`**: LayerNorm applied to h each
  pass. Causal attention.
- **Readout**: mean over passes, then a `nn.Linear(d_model, n_tracks)` head.

Input: track-history embeddings (`nn.Embedding(n_tracks, d_model)` +
positional embedding up to `max_len`). Output: next-track logits of shape
`(B, L, n_tracks)`; loss is cross-entropy on the next track at each position
(the last position is masked out during training).

Total parameters at defaults (n_tracks=64, d_model=32, n_heads=4, d_inner=64,
n_iter=3, lora_rank=4) are on the order of ~6.7k trainable — comfortably in
the 15k–100k budget for these hyperparameters.

## Layout

```
ml/
  cadence_rec/
    __init__.py     exports LoopedTrackRanker, SparseLoRA, count_params, data helpers
    model.py        SparseLoRA + LoopBlock + LoopedTrackRanker + count_params
    data.py         deterministic synthetic session generator (n_tracks=64, 8 artists/genres)
    export.py       export_model / load_export  (ranker.npz + manifest.json, numpy only)
    infer.py        RankerInference — numpy-only forward pass, scores(), top_k()
    export_onnx.py  export_onnx — torch.onnx.export (legacy, dynamo=False)
  train.py          training CLI
  tests/
    test_ranker.py  pytest suite
  artifacts/        training output (populated by train.py)
```

## Train

From `ml/`:

```bash
PYTHONPATH=. python3 -m cadence_rec.train --epochs 20
```

Useful flags:

| flag          | default    | meaning                         |
|---------------|------------|---------------------------------|
| `--epochs`    | `30`       | training epochs                 |
| `--d-model`   | `32`       | model width                     |
| `--n-iter`    | `3`        | loop iterations (shared block)  |
| `--seed`      | `42`       | RNG seed (deterministic data)   |
| `--out`       | `artifacts`| output directory                |
| `--no-onnx`   | off        | skip ONNX export                |

The run prints total / trainable parameter counts and initial vs final loss,
then writes artifacts into `--out` (default `artifacts/`).

## Artifacts

| file             | format / meaning                                                        |
|------------------|-------------------------------------------------------------------------|
| `ranker.npz`     | every tensor as a named numpy array (stable `module_param` names)       |
| `manifest.json`  | config (n_tracks, d_model, n_heads, d_inner, n_iter, lora_rank, alpha_init, max_len) plus array names/shapes/dtypes |
| `ranker.json`    | flat/nested float `logits` (a real forward pass) plus `config`, for Kotlin sanity checks without reading `.npz` |
| `ranker.onnx`    | ONNX graph (see status below)                                           |
| `ONNX_STATUS.md` | written only when ONNX export fails, explaining why                     |

`ranker.npz` + `manifest.json` are the canonical artifacts:
`load_export(path_dir)` returns `(config, arrays)` using **numpy only** (no
torch import), so Android / Kotlin can consume the same format later.

## Run tests

```bash
cd /home/bruno/Projects/cadence/ml && PYTHONPATH=. pytest -q tests
```

Covers: output shape `(B, L, n_tracks)`, param counts, frozen substrate
(`requires_grad=False`, frozen share > 50% of projection params), training
convergence on synthetic data, export/load round-trip
(`RankerInference.scores()` finite and close to torch), and deterministic,
distinct `top_k`.

## Android consumption

Kotlin side loads `ranker.npz` (or the `.onnx` once produced) — see
`RankerInference` in `cadence_rec/infer.py` for the exact math the mobile
implementation must mirror (embedding + shared loop + mean readout + linear
head). `ranker.json` is provided so Kotlin tests can compare scores without
parsing the `.npz`.

## ONNX status

The exporter uses the **legacy** `torch.onnx.export(..., dynamo=False)` path
(opset 17, `do_constant_folding=True`). In this environment ONNX export
**fails** because the `onnx` Python package is not installed (and `onnxscript`
is not installed either, which the default `dynamo=True` path would also
require). Nothing is installed here. When `onnx` is available, export works
and produces a non-empty `artifacts/ranker.onnx`. See
`artifacts/ONNX_STATUS.md` for the exact failure reason from the last run.
