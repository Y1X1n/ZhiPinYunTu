#!/usr/bin/env python3
"""扫描 zpy-talent-service 全部非内部 Controller 端点：未携带 JWT 请求经网关必须返回 401 / code 20001，绝不泄露数据。

同时校验标注 @InternalApi 的内部接口经网关外部访问返回 HTTP 403。
"""
from __future__ import annotations

import re
import sys
from pathlib import Path

import httpx

ROOT = Path(__file__).resolve().parents[2]
CTRL_DIR = ROOT / "backend" / "zpy-talent-service" / "src" / "main" / "java" / "com" / "zhipinyuntu" / "talent" / "controller"
BASE = "http://127.0.0.1:18080"


def clean_path(prefix: str, sub: str) -> str:
    full = (prefix.rstrip("/") + ("/" + sub.lstrip("/") if sub and sub != "/" else "")).replace("//", "/")
    full = re.sub(r"\{[^}]+\}", "1", full)
    return full if full == "/" else full.rstrip("/")


def main() -> int:
    business = []
    internal = []
    for f in sorted(CTRL_DIR.rglob("*Controller.java")):
        text = f.read_text(encoding="utf-8")
        is_internal_cls = "@InternalApi" in text.split("public class")[0]
        cls_req = re.search(r'@RequestMapping\("([^"]+)"\)', text.split("public class")[0])
        prefix = cls_req.group(1) if cls_req else ""
        if is_internal_cls or prefix.startswith("/api/talent/internal"):
            for m in re.finditer(r'@(GetMapping|PostMapping|PutMapping|DeleteMapping)\((?:value\s*=\s*)?"([^"]*)"', text):
                method = m.group(1).replace("Mapping", "").upper()
                internal.append((method, clean_path(prefix, m.group(2))))
            continue
        # 逐个方法匹配（含无参 @GetMapping 注解）
        for m in re.finditer(r'@(GetMapping|PostMapping|PutMapping|DeleteMapping|PatchMapping)(?:\(([^)]*)\))?', text):
            method = m.group(1).replace("Mapping", "").upper()
            args = m.group(2) or ""
            sub_m = re.search(r'"([^"]*)"', args)
            sub = sub_m.group(1) if sub_m else ""
            if prefix.endswith("{batchId}") or prefix.endswith("{id}"):
                full = clean_path(prefix, sub)
            else:
                full = clean_path(prefix, sub)
            if full.endswith("/health"):
                continue
            business.append((method, full))

    failures = []
    passed = 0
    with httpx.Client(timeout=15.0) as client:
        for method, path in business:
            r = client.request(method, BASE + path, json={} if method in ("POST", "PUT", "PATCH") else None)
            code = None
            if "json" in r.headers.get("content-type", ""):
                try:
                    code = r.json().get("code")
                except Exception:
                    code = None
            if r.status_code == 401 or code == 20001:
                passed += 1
            else:
                failures.append((method, path, r.status_code, code, r.text[:80]))

        internal_passed = 0
        internal_fail = []
        for method, path in internal:
            r = client.request(method, BASE + path, json={} if method in ("POST", "PUT") else None)
            if r.status_code == 403:
                internal_passed += 1
            else:
                internal_fail.append((method, path, r.status_code, r.text[:80]))

    print(f"[auth_sweep] 未登录业务接口拦截：{passed}/{len(business)} 通过")
    print(f"[auth_sweep] 内部接口网关外部阻断：{internal_passed}/{len(internal)} 通过")
    if failures:
        print("FAIL leaks on unauthenticated calls:")
        for f in failures:
            print(" ", f)
    if internal_fail:
        print("FAIL internal endpoints reachable externally:")
        for f in internal_fail:
            print(" ", f)
    return 1 if (failures or internal_fail) else 0


if __name__ == "__main__":
    sys.exit(main())
