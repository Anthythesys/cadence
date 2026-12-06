"""Export/load helpers: numpy npz manifest + JSON config."""

from pathlib import Path
import json
import numpy as np


def export_model(model, path_dir: str):
    """Write ranker.npz and manifest.json."""
    path_dir = Path(path_dir)
    path_dir.mkdir(parents=True, exist_ok=True)

    # Collect all parameters as numpy arrays with stable names
    state = model.state_dict(keep_vars=True)
    arr_dict = {}
    for k, v in state.items():
        arr = v.detach().cpu().numpy()
        key = k.replace(".", "_")
        arr_dict[key] = arr

    # Save npz
    npz_path = path_dir / "ranker.npz"
    np.savez(str(npz_path), **arr_dict)

    # Build config from model attrs
    config = {
        "n_tracks": model.n_tracks,
        "d_model": model.d_model,
        "n_heads": model.n_heads,
        "d_inner": model.d_inner,
        "n_iter": model.n_iter,
        "lora_rank": model.lora_rank,
        "alpha_init": float(model.alpha_init) if hasattr(model.alpha_init, '__float__') else .7,
        "max_len": model.max_len,
    }

    # Write manifest.json using numpy only
    # Read back the arrays to get shapes/dtypes
    loaded = np.load(str(npz_path), allow_pickle=False)
    arrays = {}
    for name in loaded.files:
        arr = loaded[name]
        arrays[name] = {
            "shape": arr.shape,
            "dtype": arr.dtype.name,
            "data": arr.tolist(),
        }

    manifest = {
        "config": config,
        "arrays": arrays,
    }
    man_path = path_dir / "manifest.json"
    with open(man_path, "w") as f:
        json.dump(manifest, f, indent=2)

    return str(npz_path), str(man_path)


def load_export(path_dir: str) -> tuple[dict, dict]:
    """Load config and arrays from export, numpy only — no torch needed."""
    import numpy as np
    path_dir = Path(path_dir)
    manifest_path = path_dir / "manifest.json"
    with open(manifest_path) as f:
        manifest = json.load(f)
    config = manifest["config"]
    arrays = {}
    for name, info in manifest["arrays"].items():
        arr = np.array(info["data"], dtype=info["dtype"]).reshape(info["shape"])
        arrays[name] = arr
    return config, arrays
