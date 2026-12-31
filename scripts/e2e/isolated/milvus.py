"""Exercise the repository AI tests against a fresh Milvus with no published ports or egress."""

import argparse
import secrets
import subprocess
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parents[3]
SERVER = r"""
set -eu
cat > /tmp/gj-etcd.yaml <<'END'
listen-client-urls: http://127.0.0.1:2379
advertise-client-urls: http://127.0.0.1:2379
quota-backend-bytes: 4294967296
auto-compaction-mode: revision
auto-compaction-retention: "1000"
END
export ETCD_USE_EMBED=true ETCD_CONFIG_PATH=/tmp/gj-etcd.yaml ETCD_DATA_DIR=/var/lib/milvus/etcd
export COMMON_STORAGETYPE=local ETCD_ENDPOINTS=127.0.0.1:2379
milvus run standalone >/tmp/milvus.log 2>&1 &
for i in $(seq 1 90); do
    if curl --silent --fail --max-time 1 http://127.0.0.1:9091/healthz >/dev/null; then
        echo READY
        read -r -t 420 finished || true
        exit 0
    fi
    sleep 1
done
echo UNAVAILABLE
exit 3
"""


CHECK = r"""
import pytest
from app.services import milvus_store as store

# A blank cluster has no pre-existing recruitment collections. Create them with the real adapter.
vectors = {store.TYPE_JOB: [1.0]+[0.0]*511, store.TYPE_RESUME: [0.0,1.0]+[0.0]*510}
for typ, method in [(store.TYPE_JOB,store.upsert_jobs), (store.TYPE_RESUME,store.upsert_resumes)]:
    assert method([dict(id="gj-control",vector=vectors[typ])]) == 1

def check_recruitment():
    for typ, vector in vectors.items():
        assert store.get_vector(typ, "gj-control") == vector

check_recruitment()
rc = pytest.main(["-q","--tb=short","-p","no:cacheprovider","tests"])
check_recruitment()
print("PASS two unrelated recruitment vectors unchanged")
raise SystemExit(rc)
"""


def mount(src, target):
    path = Path(src).resolve(strict=True)
    return ["--mount", f"type=bind,src={path},dst={target},readonly"]


def main():
    ap = argparse.ArgumentParser(description=__doc__)
    ap.add_argument("--models", type=Path, required=True)
    ap.add_argument("--pytest-site", type=Path, required=True)
    ap.add_argument("--server-image", default="milvusdb/milvus:v2.4.15")
    ap.add_argument("--client-image", default="zhipinyuntu-ai-service:latest")
    args = ap.parse_args()
    name = "gjtest-" + secrets.token_hex(8) + "-milvus"
    # Only the new server's network namespace is used. A fresh writable layer holds all vectors.
    base = ["docker", "run", "--pull", "never", "--rm", "--cpus=3"]
    server = base + [
        "--network",
        "none",
        "--name",
        name,
        "-i",
        "--entrypoint",
        "/usr/bin/bash",
        args.server_image,
        "-c",
        SERVER,
    ]
    client = base + [
        "--read-only",
        "--tmpfs",
        "/tmp:rw,size=256m",
        "--workdir",
        "/check",
        "--entrypoint",
        "/usr/bin/env",
        "--network",
        "container:" + name,
    ]
    for folder in ("app", "tests"):
        client += mount(ROOT / "ai-service" / folder, "/check/" + folder)
    client += mount(args.models, "/model")
    for package in ("pytest", "_pytest", "pluggy", "iniconfig", "pygments", "py.py"):
        client += mount(args.pytest_site / package, "/testlibs/" + package)
    client += [
        args.client_image,
        "-i",
        "HOME=/tmp",
        "PATH=/usr/local/bin:/usr/bin:/bin",
        "LANG=C.UTF-8",
        "PYTHONPATH=/testlibs",
        "PYTEST_DISABLE_PLUGIN_AUTOLOAD=1",
        "HF_HUB_OFFLINE=1",
        "OPENBLAS_NUM_THREADS=1",
        "OMP_NUM_THREADS=1",
        "RAYON_NUM_THREADS=3",
        "MILVUS_URI=http://127.0.0.1:19530",
        "EMBEDDING_MODEL_DIR=/model",
        "python",
        "-B",
        "-c",
        CHECK,
    ]
    print("Fresh Milvus", name, "network=none", flush=True)
    with subprocess.Popen(
        server, stdin=subprocess.PIPE, stdout=subprocess.PIPE, text=True
    ) as proc:
        try:
            if proc.stdout.readline().strip() != "READY":
                print("BLOCKED Milvus readiness")
                return 3
            print("Milvus ready, running AI tests with local ONNX", flush=True)
            rc = subprocess.run(client, check=False, timeout=360).returncode
        finally:
            proc.stdin.close()
            proc.wait(timeout=40)
        return rc or proc.returncode


if __name__ == "__main__":
    sys.exit(main())
