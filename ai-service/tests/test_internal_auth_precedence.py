"""验证全部内部 AI 端点的 X-Internal-Token 鉴权先于请求体校验（空 body 无 token 返回 403 而非 422）。

覆盖：AI-CCH / AI-KNB / AI-INV / AI-DVP（既有），以及本次收口新增的 AI-KG-01、AI-MTC-01/02/03、AI-INT-01/03/04。
``/api/ai/kg/recall``（前端 / E2E 公开只读）与 ``/api/ai/interview/followup``（application-service 调用）不在列表内。
"""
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
    # ---- 本次安全收口新增 ----
    ("/api/ai/kg/build", "AI-KG-01"),
    ("/api/ai/matching/embed", "AI-MTC-01"),
    ("/api/ai/matching/embed/remove", "AI-MTC-01"),
    ("/api/ai/matching/evaluate", "AI-MTC-02"),
    ("/api/ai/matching/recommend", "AI-MTC-03"),
    ("/api/ai/interview/questions", "AI-INT-01"),
    ("/api/ai/interview/score", "AI-INT-03"),
    ("/api/ai/interview/report", "AI-INT-04"),
]


@pytest.mark.parametrize("path,requirement", PATHS)
def test_missing_and_wrong_token_with_invalid_body_returns_403(path: str, requirement: str) -> None:
    with TestClient(app, raise_server_exceptions=False) as client:
        r_missing = client.post(path, json={})
        assert r_missing.status_code == 403, (path, r_missing.status_code, r_missing.text)
        assert r_missing.json().get("code") == "FORBIDDEN"
        assert r_missing.json().get("requirement") == requirement, (path, r_missing.text)
        r_wrong = client.post(path, json={"bad": 1}, headers={"X-Internal-Token": "wrong"})
        assert r_wrong.status_code == 403
        assert r_wrong.json().get("code") == "FORBIDDEN"


def test_matching_embed_remove_wrong_token_beats_manual_body_validation() -> None:
    """/embed/remove 手动 model_validate 请求体：token 错误时必须先 403，而不是 422 VALIDATION_ERROR。"""
    with TestClient(app, raise_server_exceptions=False) as client:
        r = client.post("/api/ai/matching/embed/remove", json={"type": "BOGUS"}, headers={"X-Internal-Token": "wrong"})
        assert r.status_code == 403, r.text
        assert r.json().get("code") == "FORBIDDEN"
