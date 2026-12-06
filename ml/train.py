"""Train LoopedTrackRanker on synthetic listening sessions; export npz + JSON."""
import argparse
import os
import json
import numpy as np
import torch
import torch.nn.functional as F
from torch import optim
from cadence_rec.data import make_sessions, encode_session
from cadence_rec.model import LoopedTrackRanker, count_params
from cadence_rec.export import export_model


def main():
    parser = argparse.ArgumentParser(description="Train LoopedTrackRanker")
    parser.add_argument("--epochs", type=int, default=30, help="training epochs")
    parser.add_argument("--d-model", type=int, default=32, help="model dimension")
    parser.add_argument("--n-iter", type=int, default=3, help="iteration count")
    parser.add_argument("--seed", type=int, default=42, help="RNG seed")
    parser.add_argument("--out", type=str, default="artifacts", help="output directory")
    parser.add_argument("--no-onnx", action="store_true", help="skip ONNX export")
    args = parser.parse_args()

    device = torch.device("cpu")

    # Build model
    n_tracks = 64
    d_model = args.d_model
    n_heads = 4
    d_inner = 64
    model = LoopedTrackRanker(n_tracks=n_tracks, d_model=d_model, n_heads=n_heads,
                              d_inner=d_inner, n_iter=args.n_iter,
                              lora_rank=4, max_len=12, alpha_init=.7)
    total, trainable = count_params(model)
    print(f"total params={total:,} trainable={trainable:,}")

    # Data
    train_ids, val_ids = make_sessions(n=400, length=12, seed=args.seed)

    optimizer = optim.AdamW(model.parameters(), lr=1e-3, weight_decay=1e-4)
    best_val = float("inf")
    initial_loss = None

    for epoch in range(1, args.epochs + 1):
        model.train()
        running_loss = 0.0
        for i in range(0, len(train_ids), 32):
            batch = train_ids[i:i+32].to(device)
            optimizer.zero_grad()
            inp = batch[:, :-1]
            tgt = batch[:, 1:]
            logits = model(inp)
            loss = F.cross_entropy(logits.reshape(-1, n_tracks), tgt.reshape(-1))
            loss.backward()
            optimizer.step()
            running_loss += loss.item()

        model.eval()
        with torch.no_grad():
            batch = val_ids[:32].to(device)
            inp = batch[:, :-1]
            logits = model(inp)
            val_loss = F.cross_entropy(logits.reshape(-1, n_tracks), batch[:, 1:].reshape(-1))

        avg_train = running_loss / max(1, len(train_ids) // 32)
        if initial_loss is None:
            initial_loss = avg_train
        print(f"epoch {epoch:02d} train_loss={avg_train:.4f} val_loss={val_loss.item():.4f}")

        if val_loss.item() < best_val:
            best_val = val_loss.item()

    print(f"initial train_loss={initial_loss:.4f} final val_loss={best_val:.4f}")
    if initial_loss > 0:
        improvement = (initial_loss - best_val) / initial_loss * 100
        print(f"improvement: {improvement:.1f}%")

    # Export model
    out_dir = args.out
    os.makedirs(out_dir, exist_ok=True)
    npz_path, manifest_path = export_model(model, out_dir)
    print(f"exported {npz_path} and {manifest_path}")

    # Write ranker.json with config + sample logits
    config = {
        "n_tracks": n_tracks,
        "d_model": d_model,
        "n_heads": n_heads,
        "d_inner": d_inner,
        "n_iter": args.n_iter,
        "lora_rank": 4,
        "alpha_init": .7,
        "max_len": 12,
    }
    with torch.no_grad():
        sample = train_ids[:1].to(device)
        logits = model(sample)
        logits_flat = logits.detach().cpu().numpy().tolist()

    ranker_json = {"config": config, "logits": logits_flat}
    json_path = os.path.join(out_dir, "ranker.json")
    with open(json_path, "w") as f:
        json.dump(ranker_json, f, indent=2)
    print(f"wrote {json_path}")

    # ONNX export (optional)
    if not args.no_onnx:
        try:
            from cadence_rec.export_onnx import export_onnx
            export_onnx(model, os.path.join(out_dir, "ranker.onnx"), seq_len=12)
            print("ONNX export done")
        except Exception as e:
            status_file = os.path.join(out_dir, "ONNX_STATUS.md")
            msg = (
                f"ONNX export failed: {type(e).__name__}: {e}\n\n"
                f"To enable ONNX export, install onnxscript:\n"
                f"  pip install onnxscript\n"
                f"The model supports opset 17 but torch 2.15 defaults to dynamo=True "
                f"which requires onnxscript."
            )
            with open(status_file, "w") as f:
                f.write(msg)
            print(f"Wrote ONNX_STATUS.md: {status_file}")


if __name__ == "__main__":
    main()
