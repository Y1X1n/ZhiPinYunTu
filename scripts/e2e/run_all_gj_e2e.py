#!/usr/bin/env python3
"""国金人才域 E2E 编排器：先跑零 LLM 成本的确定性测试，通过后再跑真实 DeepSeek 测试，避免浪费 token。

用法（ai-service venv python）：
    python scripts/e2e/run_all_gj_e2e.py [--only g1,g3] [--with-ui]
"""
from __future__ import annotations

import argparse
import subprocess
import sys
import time
from pathlib import Path

SCRIPT_DIR = Path(__file__).resolve().parent

STEPS = [
    ("bootstrap", SCRIPT_DIR / "bootstrap_guojin_demo.py"),
    ("g1", SCRIPT_DIR / "e2e_talent_g1_base.py"),
    ("g3", SCRIPT_DIR / "e2e_talent_g3_inventory.py"),
    ("g4", SCRIPT_DIR / "e2e_talent_g4_dev.py"),
    ("g2", SCRIPT_DIR / "e2e_talent_g2_coach.py"),
    ("flow", SCRIPT_DIR / "e2e_talent_flow.py"),
]


def clear_rate_limit() -> None:
    subprocess.run(
        ["docker", "exec", "zpy-redis", "redis-cli", "EVAL",
         "for _,k in ipairs(redis.call('keys','zpy:rl:*')) do redis.call('del',k) end return 0", "0"],
        capture_output=True, text=True, timeout=20,
    )


def main() -> int:
    parser = argparse.ArgumentParser()
    parser.add_argument("--only", default="", help="逗号分隔阶段代号：bootstrap,g1,g3,g4,g2,flow,ui")
    parser.add_argument("--with-ui", action="store_true", help="后端脚本全绿后执行 ui_check_talent.mjs")
    parser.add_argument("--base-url", default="http://127.0.0.1:18080")
    args = parser.parse_args()

    only = {s.strip() for s in args.only.split(",") if s.strip()}
    results: list[tuple[str, int, float]] = []

    for name, script in STEPS:
        if only and name not in only and "bootstrap" not in only and "all" not in only:
            continue
        if only and "bootstrap" in only and name != "bootstrap":
            continue
        clear_rate_limit()
        t0 = time.time()
        print(f"\n================ RUN {name}: {script.name} ================", flush=True)
        proc = subprocess.run([sys.executable, str(script), "--base-url", args.base_url] if name == "bootstrap" else [sys.executable, str(script)])
        dt = time.time() - t0
        results.append((name, proc.returncode, dt))
        print(f"================ END {name}: exit={proc.returncode} time={dt:.1f}s ================", flush=True)
        if proc.returncode != 0 and name in ("g1", "g3"):
            print(f"[abort] 零成本确定性阶段 {name} 失败，提前中止以避免消耗 DeepSeek LLM 费用。")
            break

    if args.with_ui and all(r[1] == 0 for r in results) and (not only or "ui" in only or "all" in only):
        t0 = time.time()
        proc = subprocess.run(["node", str(SCRIPT_DIR / "ui_check_talent.mjs")], cwd=str(SCRIPT_DIR.parent.parent))
        results.append(("ui", proc.returncode, time.time() - t0))

    print("\n================ SUMMARY ================")
    for name, code, dt in results:
        print(f"{name:12s} exit={code} {dt:.1f}s")
    failed = [r for r in results if r[1] != 0]
    return 1 if failed else 0


if __name__ == "__main__":
    sys.exit(main())
