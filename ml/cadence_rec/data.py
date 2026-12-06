"""Deterministic synthetic sessions for development and tests."""
import numpy as np
import torch

def encode_session(track_ids):
    return torch.tensor(track_ids, dtype=torch.long)

def track_metadata(n_tracks=64):
    return {i: {"artist": i // 8, "genre": i // 16} for i in range(n_tracks)}

def make_sessions(n=400, length=12, seed=42):
    rng = np.random.default_rng(seed)
    trans = np.full((64, 64), .01, dtype=np.float64)
    for i in range(64):
        artist = i // 8; cluster = i // 16
        trans[i, artist*8:(artist+1)*8] += 1.8
        trans[i, cluster*16:(cluster+1)*16] += .5
        trans[i, i] += .8
    trans /= trans.sum(1, keepdims=True)
    sessions = np.empty((n, length), dtype=np.int64)
    sessions[:, 0] = rng.integers(0, 64, n)
    for t in range(1, length):
        for b in range(n): sessions[b, t] = rng.choice(64, p=trans[sessions[b, t-1]])
    split = int(n * .8)
    return torch.from_numpy(sessions[:split]), torch.from_numpy(sessions[split:])
