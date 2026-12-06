#!/usr/bin/env python3
"""Verification harness for the Cadence prototype.

Usage: python3 verify.py
"""
import json
import os
import subprocess
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent

checks: list[tuple[str, bool | str]] = []


def check(name: str, fn):
    try:
        result = fn()
        if result is True or result is None:
            checks.append((name, True))
            print(f"PASS {name}")
        elif result == "skip":
            # "skip" means intentionally skipped, not a failure.
            checks.append((name, "skip"))
            print(f"SKIP {name}")
        elif isinstance(result, str):
            checks.append((name, False))
            print(f"FAIL {name} {result}")
        else:
            checks.append((name, False))
            print(f"FAIL {name} unexpected return: {result!r}")
    except Exception as e:
        checks.append((name, False))
        print(f"FAIL {name} {e}")


# ── File existence & non-empty ───────────────────────────────────────────────
REQUIRED_FILES = [
    "README.md", "NOTICE.md", "LICENSE",
    "docs/ARCHITECTURE.md", "docs/BUG_ANALYSIS.md",
    "ml/train.py", "ml/cadence_rec/model.py", "ml/cadence_rec/infer.py",
    "ml/tests/test_ranker.py",
    "ml/artifacts/ranker.npz", "ml/artifacts/manifest.json",
    "ml/artifacts/ranker.json", "ml/artifacts/ranker.onnx",
    "policy/resolver.py", "policy/tests/test_resolver.py", "policy/pytest.ini",
    "android/app/build.gradle.kts",
    "android/app/src/main/assets/ranker.onnx",
    "android/app/src/main/kotlin/com/cadence/app/playback/ResilientStreamResolver.kt",
    "android/app/src/main/kotlin/com/cadence/app/playback/CadencePlayerService.kt",
    "android/app/src/main/kotlin/com/cadence/app/recommend/RankerRunner.kt",
]


def _all_files_ok():
    missing = [p for p in REQUIRED_FILES if not (ROOT / p).is_file()]
    if missing:
        return f"missing: {', '.join(missing)}"
    empty = [p for p in REQUIRED_FILES if (ROOT / p).stat().st_size == 0]
    if empty:
        return f"empty files: {', '.join(empty)}"
    return True


check("files_exist_nonempty", _all_files_ok)
# ── pytest suites ───────────────────────────────────────────────────────────
def _run_pytest(cwd: Path, *, pythonpath: str):
    env = {**os.environ, "PYTHONPATH": pythonpath}
    r = subprocess.run(
        [sys.executable, "-m", "pytest", "-q", "tests"],
        cwd=str(cwd), env=env, capture_output=True, text=True, timeout=120,
    )
    lines = r.stdout.strip().splitlines()
    if r.returncode != 0:
        tail = lines[-1] if lines else (r.stderr.strip().splitlines()[-1] if r.stderr.strip() else "")
        return f"exit={r.returncode}: {tail}"
    return True


check("pytest_ml", lambda: _run_pytest(ROOT / "ml", pythonpath=str(ROOT / "ml")))
check("pytest_policy", lambda: _run_pytest(ROOT / "policy", pythonpath=str(ROOT / "policy")))
# ── ONNX contract ───────────────────────────────────────────────────────────
ONNX_VENV_PY = Path.home() / ".cache" / "cadence-venv" / "bin" / "python"
ARTIFACT_ONNX = ROOT / "ml" / "artifacts" / "ranker.onnx"


def _onnx_check():
    if not ONNX_VENV_PY.is_file():
        hint = f"SKIP onnx_contract (venv not found at {ONNX_VENV_PY})"
        readme = ROOT / "README.md"
        if readme.is_file() and ("venv" in readme.read_text(errors="replace").lower()):
            hint += "; see README.md for venv setup commands"
        print(hint)
        return "skip"
    # Build a self-contained inline script to avoid complex escaping
    script_lines = [
        "import onnx, json, sys",
        f"m = onnx.load(r'{ARTIFACT_ONNX}')",
        "print(json.dumps([i.name for i in m.graph.input]))",
        "print(json.dumps([o.name for o in m.graph.output]))",
        "print(m.graph.output[0].type.tensor_type.shape.dim[-1].dim_value)",
    ]
    script = "\n".join(script_lines)
    r = subprocess.run([str(ONNX_VENV_PY), "-c", script],
                       capture_output=True, text=True, timeout=30)
    if r.returncode != 0:
        return f"onnx load failed: {r.stderr.strip()}"
    lines = r.stdout.strip().splitlines()
    try:
        inputs = json.loads(lines[0])
        outputs = json.loads(lines[1])
        last_dim = int(lines[2])
    except (json.JSONDecodeError, ValueError, IndexError) as e:
        return f"parse error: {e}"
    issues = []
    if "track_ids" not in inputs:
        issues.append(f"input 'track_ids' missing (got {inputs})")
    if "logits" not in outputs:
        issues.append(f"output 'logits' missing (got {outputs})")
    if last_dim != 64:
        issues.append(f"output last dim is {last_dim}, expected 64")
    return True if not issues else ", ".join(issues)


check("onnx_contract", _onnx_check)
# ── Inference demo ──────────────────────────────────────────────────────────
ML_DIR = ROOT / "ml"
ARTIFACTS_DIR = ML_DIR / "artifacts"


def _inference_demo():
    script_lines = [
        f"import sys; sys.path.insert(0, r'{ML_DIR}')",
        "import numpy as np",
        "from cadence_rec.infer import RankerInference",
        f"config, rec = RankerInference.load(r'{ARTIFACTS_DIR}')",
        "res = rec.top_k(np.array([1,2,3,1,2,3,4]), 5)",
        "print(res)",
        "assert isinstance(res, list) and len(res) == 5",
        "assert len(set(res)) == 5",
        "assert all(0 <= x < 64 for x in res)",
    ]
    r = subprocess.run([sys.executable, "-c", "\n".join(script_lines)],
                       capture_output=True, text=True, timeout=60)
    if r.returncode != 0:
        return f"inference failed: {r.stderr.strip()}"
    vals = r.stdout.strip().splitlines()
    last = vals[-1]
    print(f"  inference top_k result: {last}")
    try:
        res = eval(last)
    except Exception as e:
        return f"could not parse result: {e}"
    if not (isinstance(res, list) and len(res) == 5 and len(set(res)) == 5
            and all(isinstance(x, int) and 0 <= x < 64 for x in res)):
        return f"bad result shape/values: {res}"
    return True


check("inference_demo", _inference_demo)
# ── Static source invariants ────────────────────────────────────────────────
def _read(rel: str) -> str:
    return (ROOT / rel).read_text(errors="replace")


def _k(text: str) -> str:
    return text.casefold()


def _resolver_check():
    txt = _k(_read("android/app/src/main/kotlin/com/cadence/app/playback/ResilientStreamResolver.kt"))
    missing = [k for k in ("refreshafterstreamrejection", "clientfailurestore.clear", "noncegenerator", "retry") if k not in txt]
    return True if not missing else f"missing: {', '.join(missing)}"


def _queue_repo_check():
    txt = _k(_read("android/app/src/main/kotlin/com/cadence/app/playback/QueueRepository.kt"))
    present = [k for k in ("streamurl", "stream_url") if k in txt]
    return True if not present else f"should not contain: {', '.join(present)}"


def _ranker_runner_check():
    txt = _read("android/app/src/main/kotlin/com/cadence/app/recommend/RankerRunner.kt")
    missing = [k for k in ('"track_ids"', "FloatArray", "takeLast(maxLen)") if k not in txt]
    return True if not missing else f"missing: {', '.join(missing)}"


def _stream_cache_check():
    txt = _k(_read("android/app/src/main/kotlin/com/cadence/app/playback/StreamUrlCache.kt"))
    hints = ["never persist", "not written", "no disk", "disk cache disabled", "in-memory only", "do not persist", "never written to disk", "persisted elsewhere"]
    found = any(h in txt for h in hints)
    return True if found else "no comment indicating URLs are never persisted to disk"


check("static_resilient_resolver", _resolver_check)
check("static_queue_repo", _queue_repo_check)
check("static_ranker_runner", _ranker_runner_check)
check("static_stream_url_cache", _stream_cache_check)
# ── Summary ─────────────────────────────────────────────────────────────────
passed = sum(1 for _, v in checks if v is True)
failed = sum(1 for _, v in checks if v is False)
skipped = sum(1 for _, v in checks if v == "skip")
print(f"\n{passed} passed, {failed} failed, {skipped} skipped")
sys.exit(0 if failed == 0 else 1)
