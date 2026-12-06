"""ONNX export for Android ONNX Runtime Mobile."""
from pathlib import Path
import torch
from .model import LoopedTrackRanker

__all__ = ["export_onnx"]


def export_onnx(model: LoopedTrackRanker, path, seq_len: int):
    """Export model to ONNX with dynamo=False (legacy exporter).

    Requires ``onnx`` and ``onnxscript`` Python packages.
    """
    path = Path(path)
    path.parent.mkdir(parents=True, exist_ok=True)
    was_training = model.training
    model.eval()
    dummy = torch.zeros((1, seq_len), dtype=torch.long)
    try:
        torch.onnx.export(
            model, (dummy,), str(path),
            input_names=["track_ids"],
            output_names=["logits"],
            dynamic_axes={"track_ids": {1: "L"}, "logits": {1: "L"}},
            opset_version=17,
            do_constant_folding=True,
            dynamo=False,  # legacy exporter — does not need onnxscript
        )
    finally:
        model.train(was_training)
    return path
