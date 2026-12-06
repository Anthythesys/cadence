# ONNX export status

**Status: success (2026-12-02).**

`artifacts/ranker.onnx` was exported from `LoopedTrackRanker` with
`torch.onnx.export(..., dynamo=False, opset_version=17, do_constant_folding=True)`.

Verified contract (using the `onnx` package):

- input `track_ids`: int64, shape `(1, L)`, `L` dynamic
- output `logits`: float32, shape `(1, L, 64)`
- opset: 17

Why a virtual environment was needed: system Python is externally managed (PEP 668),
and the legacy ONNX exporter requires the `onnx` package. The export was run with:

```
python3 -m venv --system-site-packages ~/.cache/cadence-venv
~/.cache/cadence-venv/bin/pip install onnx onnxscript
PYTHONPATH=. ~/.cache/cadence-venv/bin/python train.py --epochs 20
```

`train.py` degrades gracefully when these packages are absent: it still writes
`ranker.npz`, `manifest.json` and `ranker.json`, and overwrites this file with the
failure reason. To (re)export the model, use an environment with `onnx` installed.

The model was copied to `android/app/src/main/assets/ranker.onnx`, with
`manifest.json` alongside it for `n_tracks` (64) and `max_len` (12).
