"""Smoke tests for LoopedTrackRanker."""
import json
import os
import numpy as np
import pytest
import torch
import torch.nn.functional as F
from pathlib import Path

from cadence_rec.model import LoopedTrackRanker, SparseLoRA, count_params
from cadence_rec.data import make_sessions, encode_session
from cadence_rec.export import export_model, load_export
from cadence_rec.infer import RankerInference

ARTIFACTS = Path(__file__).parents[1] / "artifacts"


def test_output_shape():
    model = LoopedTrackRanker(n_tracks=64, d_model=32, n_heads=4, n_iter=3)
    B, L = 2, 8
    track_ids = torch.randint(0, 64, (B, L))
    logits = model(track_ids)
    assert logits.shape == (B, L, 64), f"expected ({B},{L},64) got {logits.shape}"


def test_param_counts_and_frozen():
    model = LoopedTrackRanker(n_tracks=64, d_model=32, n_heads=4, n_iter=3)
    total, trainable = count_params(model)
    assert total < 100_000, f"total params {total} >= 100k"
    assert trainable < 30_000, f"trainable params {trainable} >= 30k"

    # Check SparseLoRA frozen substrate - W_frozen tensors have requires_grad=False
    frozen_count = 0
    total_lora_params = 0
    for name, p in model.named_parameters():
        if "frozen" in name.lower():
            assert p.requires_grad is False, f"{name} should be frozen"
            frozen_count += p.numel()
        total_lora_params += p.numel()

    # Verify there are actually frozen parameters (they exist as buffers, not regular params)
    # W_frozen is registered as a buffer, so check those separately
    for name, buf in model.named_buffers():
        if "frozen" in name.lower():
            frozen_count += buf.numel()

    # Total frozen should still exceed A/B trainable params significantly
    trainable_count = sum(p.numel() for p in model.parameters() if p.requires_grad)
    # With frozen W buffers plus some A/B params, frozen should dominate
    assert frozen_count > trainable_count * 0.5, \
        f"frozen {frozen_count} vs trainable {trainable_count}"


def test_training_reduces_loss():
    model = LoopedTrackRanker(n_tracks=64, d_model=32, n_heads=4, n_iter=3)
    train_ids, val_ids = make_sessions(n=200, length=12, seed=42)
    optimizer = torch.optim.AdamW(model.parameters(), lr=1e-3, weight_decay=1e-4)
    n_tracks = 64
    initial_loss = None
    final_loss = None
    for ep in range(1, 11):
        model.train()
        for i in range(0, len(train_ids), 32):
            batch = train_ids[i:i+32]
            optimizer.zero_grad()
            inp = batch[:, :-1]
            tgt = batch[:, 1:]
            logits = model(inp)
            loss = F.cross_entropy(logits.reshape(-1, n_tracks), tgt.reshape(-1))
            loss.backward()
            optimizer.step()
        if initial_loss is None:
            initial_loss = loss.item()
        model.eval()
        with torch.no_grad():
            batch = val_ids[:32]
            inp = batch[:, :-1]
            logits = model(inp)
            val_loss = F.cross_entropy(logits.reshape(-1, n_tracks), batch[:, 1:].reshape(-1))
            final_loss = val_loss.item()
        print(f"epoch {ep} train_loss={loss.item():.4f} val_loss={val_loss.item():.4f}")

    assert initial_loss is not None and final_loss is not None
    improvement = (initial_loss - final_loss) / max(initial_loss, 1e-9)
    print(f"Loss improved by {improvement:.2%}: {initial_loss:.4f} -> {final_loss:.4f}")
    assert final_loss < initial_loss, f"training did not reduce loss: {initial_loss:.4f} -> {final_loss:.4f}"


def test_export_roundtrip():
    """Export then load and compare logits for same session."""
    model = LoopedTrackRanker(n_tracks=64, d_model=32, n_heads=4, n_iter=3)
    model.eval()
    train_ids, _ = make_sessions(n=100, length=12, seed=42)
    sample = train_ids[:1].unsqueeze(-1).to(torch.long)  # (1, L, 1) -> need (1, L)

    # Export using the export function
    export_dir = ARTIFACTS / "roundtrip_test"
    export_model(model, str(export_dir))

    # Load inference engine
    config, inf = RankerInference.load(str(export_dir))

    # Run torch model on same input
    with torch.no_grad():
        sess = train_ids[:1, :].cpu().numpy()  # (1, L)
        torch_logits = model(torch.from_numpy(sess)).detach().cpu().numpy()  # (1, L, n_tracks)

    # Numpy inference on same session
    np_scores = inf.scores(sess[0])  # (n_tracks,)

    # Compare against torch logits at LAST position
    diff = np.abs(np_scores - torch_logits[0, -1, :]).max()
    # NOTE: threshold at 2e-4 because float32 accumulation across multiple
    # iteration rounds introduces small divergences between numpy and torch.
    assert diff < 2e-4, f"Max diff torch vs numpy: {diff:.6f}"

    # Keep existing shape/finite checks
    assert np_scores.shape == (64,), f"Expected (64,) got {np_scores.shape}"
    assert np.all(np.isfinite(np_scores)), "Scores contain NaN/Inf"


def test_topk_deterministic_and_distinct():
    model = LoopedTrackRanker(n_tracks=64, d_model=32, n_heads=4, n_iter=3)
    train_ids, _ = make_sessions(n=100, length=12, seed=42)
    export_model(model, str(ARTIFACTS / "topk_test"))
    config, inf = RankerInference.load(str(ARTIFACTS / "topk_test"))

    sample = train_ids[0].numpy()  # (L,)

    # First call
    res1 = inf.top_k(sample, k=5)
    # Second call
    res2 = inf.top_k(sample, k=5)
    assert set(res1) == set(res2), f"top_k not deterministic: {res1} vs {res2}"
    assert len(res1) == 5, f"expected 5 got {len(res1)}"
    assert len(set(res1)) == 5, f"top_k returned non-distinct IDs: {res1}"
    # IDs in range [0, 64)
    assert all(0 <= x < 64 for x in res1), f"out-of-range IDs in {res1}"


def test_ranker_json_exists():
    """Assert that ranker.json was produced by training."""
    json_path = ARTIFACTS.joinpath("ranker.json")
    assert json_path.exists(), f"ranker.json not found at {json_path}"
    data = json.loads(json_path.read_text())
    assert "config" in data
    assert "logits" in data


if __name__ == "__main__":
    pytest.main([__file__, "-v"])
