"""国金人才域 E2E 共享客户端与断言工具（真实网关 HTTP，不 mock）。"""
from __future__ import annotations

import json
import os
import sys
import time
from pathlib import Path
from typing import Any

import httpx

CONTEXT_FILE = Path(os.environ.get("TEMP") or os.environ.get("TMP") or "/tmp") / "zpy_guojin_demo.json"


class AssertCounter:
    def __init__(self) -> None:
        self.passed = 0
        self.failed: list[str] = []
        self.current = ""

    def section(self, name: str) -> None:
        self.current = name
        print(f"\n=== {name} ===", flush=True)

    def check(self, cond: bool, msg: str, detail: Any = None) -> None:
        if cond:
            self.passed += 1
            return
        text = f"[{self.current}] {msg}" + (f" | detail={str(detail)[:300]}" if detail is not None else "")
        self.failed.append(text)
        print("FAIL:", text, flush=True)

    def summary(self, script_name: str) -> int:
        total = self.passed + len(self.failed)
        print(f"\n[{script_name}] {self.passed}/{total} assertions passed, {len(self.failed)} failed")
        if self.failed:
            for f in self.failed:
                print("  -", f)
            return 1
        return 0


class GjClient:
    def __init__(self, base_url: str, token: str | None = None) -> None:
        self.base_url = base_url.rstrip("/")
        self.token = token
        self.http = httpx.Client(timeout=httpx.Timeout(120.0, connect=5.0))

    def with_token(self, token: str) -> "GjClient":
        return GjClient(self.base_url, token)

    def _headers(self, extra: dict[str, str] | None = None) -> dict[str, str]:
        h = dict(extra or {})
        if self.token:
            h["Authorization"] = f"Bearer {self.token}"
        return h

    def raw(self, method: str, path: str, body: Any = None, files: dict | None = None,
            headers: dict[str, str] | None = None, params: dict | None = None) -> httpx.Response:
        if path.startswith("http://") or path.startswith("https://"):
            url = path
        else:
            url = self.base_url + path if path.startswith("/api") else f"{self.base_url}/api{path if path.startswith('/') else '/' + path}"
        return self.http.request(method, url, json=body, files=files, headers=self._headers(headers), params=params)

    def call(self, method: str, path: str, body: Any = None, files: dict | None = None,
             params: dict | None = None, expect_code: int = 0) -> Any:
        resp = self.raw(method, path, body=body, files=files, params=params)
        try:
            payload = resp.json()
        except ValueError:
            raise AssertionError(f"{method} {path} non-JSON HTTP {resp.status_code}: {resp.text[:200]}")
        code = payload.get("code")
        if expect_code is not None and code != expect_code:
            raise AssertionError(f"{method} {path} expected code={expect_code} got code={code} message={payload.get('message')} http={resp.status_code}")
        return payload

    def data(self, method: str, path: str, body: Any = None, files: dict | None = None, params: dict | None = None) -> Any:
        return self.call(method, path, body=body, files=files, params=params, expect_code=0).get("data")

    def expect_biz_code(self, method: str, path: str, expected_code: int, body: Any = None,
                        files: dict | None = None, params: dict | None = None) -> dict[str, Any]:
        resp = self.raw(method, path, body=body, files=files, params=params)
        payload = resp.json()
        if payload.get("code") != expected_code:
            raise AssertionError(f"{method} {path} expected biz code={expected_code}, got {payload.get('code')} msg={payload.get('message')}")
        return payload

    def close(self) -> None:
        self.http.close()


def load_demo_context() -> dict[str, Any]:
    if not CONTEXT_FILE.exists():
        raise SystemExit(f"Demo context not found: {CONTEXT_FILE}. Run bootstrap_guojin_demo.py first.")
    return json.loads(CONTEXT_FILE.read_text(encoding="utf-8"))


def clients_from_context(ctx: dict[str, Any]) -> dict[str, GjClient]:
    out = {}
    base = ctx["baseUrl"]
    for key, info in ctx["accounts"].items():
        out[key] = GjClient(base, info["token"])
    out["admin"] = GjClient(base, ctx["adminToken"])
    return out


def wait_until(fn, timeout_sec: float = 90.0, interval: float = 2.0, desc: str = "condition"):
    deadline = time.time() + timeout_sec
    last = None
    while time.time() < deadline:
        last = fn()
        if last is not None and last is not False:
            return last
        time.sleep(interval)
    raise TimeoutError(f"Timed out after {timeout_sec}s waiting for {desc}; last={last}")


def fresh_headers_id() -> str:
    import uuid
    return str(uuid.uuid4())
