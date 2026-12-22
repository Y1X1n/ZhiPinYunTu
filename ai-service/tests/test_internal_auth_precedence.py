"""验证全部 7 个内部 AI 端点的 X-Internal-Token 鉴权先于请求体校验（空 body 无 token 返回 403 而非 422）。"""
from __future__ import annotations

import pytest
from fastapi.testclient import TestClient

from app.main import app

PATHS = [
    ("/api/ai/coach/turn", "AI-CCH-01"),
    ("/api/ai/coach/evaluate", "AI-CCH-02"),
    ("/api/ai/talent-kb/embed", "AI-KNB-01"),
    ("/api/ai/talent-kb/remove", "AI-KNB-02"),
    ("/api/ai/talent-kb/search", "AI-KNB-03"),
    ("/api/ai/talent-insight/inventory", "AI-INV-01"),
    ("/api/ai/talent-insight/development", "AI-DVP-01"),
]


@pytest.mark.parametrize("path,requirement", PATHS)
def test_missing_and_wrong_token_with_invalid_body_returns_403(path: str, requirement: str) -> None:
    with TestClient(app, raise_server_exceptions=False) as client:
        r_missing = client.post(path, json={})
        assert r_missing.status_code == 403, (path, r_missing.status_code, r_missing.text)
        assert r_missing.json().get("code") == "FORBIDDEN"
        r_wrong = client.post(path, json={"bad": 1}, headers={"X-Internal-Token": "wrong"})
        assert r_wrong.status_code == 403
        assert r_wrong.json().get("code") == "FORBIDDEN"
