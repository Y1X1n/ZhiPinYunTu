"""安全收口回归：默认内部 Token 告警、上传分块限长读取、LLM 校验日志脱敏、Milvus 删除分页上限。"""
from __future__ import annotations

import asyncio
import io
import logging
from typing import Any
from unittest import mock

import pytest
from fastapi import UploadFile
from pydantic import BaseModel, ValidationError

from app.core import config, uploads
from app.core.config import DEFAULT_INTERNAL_TOKEN, Settings
from app.services import talent_milvus
from app.services.llm import _safe_validation_error


# ---------------------------------------------------------------------------
# config：非 dev 环境仍使用默认内部 Token → 仅告警不抛异常
# ---------------------------------------------------------------------------
def _settings_with_spied_logger(**kwargs: Any) -> tuple[Settings, mock.MagicMock]:
    spy = mock.MagicMock()
    with mock.patch.object(config, "logger", spy):
        settings = Settings(**kwargs)
    return settings, spy


def test_default_internal_token_in_non_dev_warns_but_does_not_raise() -> None:
    settings, spy = _settings_with_spied_logger(app_env="prod", internal_token=DEFAULT_INTERNAL_TOKEN)
    assert settings.internal_token == DEFAULT_INTERNAL_TOKEN  # 不阻断启动
    spy.warning.assert_called_once()
    assert "INTERNAL_TOKEN" in spy.warning.call_args.args[0]


def test_default_internal_token_in_dev_does_not_warn() -> None:
    _settings, spy = _settings_with_spied_logger(app_env="dev", internal_token=DEFAULT_INTERNAL_TOKEN)
    spy.warning.assert_not_called()


def test_custom_internal_token_in_non_dev_does_not_warn() -> None:
    _settings, spy = _settings_with_spied_logger(app_env="prod", internal_token="prod-secret-token-xyz")
    spy.warning.assert_not_called()


# ---------------------------------------------------------------------------
# uploads：先按声明大小拦截，再分块读取并在超限时立即中止
# ---------------------------------------------------------------------------
def _upload(content: bytes, *, declared_size: int | None) -> UploadFile:
    return UploadFile(io.BytesIO(content), size=declared_size, filename="f.bin")


def test_read_upload_rejects_declared_oversize_without_reading() -> None:
    file = _upload(b"x" * 64, declared_size=65)
    with pytest.raises(uploads.UploadTooLargeError) as exc_info:
        asyncio.run(uploads.read_upload_limited(file, max_bytes=64))
    assert exc_info.value.max_bytes == 64
    assert file.file.tell() == 0  # 未读取任何内容


def test_read_upload_aborts_as_soon_as_stream_exceeds_limit(monkeypatch: pytest.MonkeyPatch) -> None:
    monkeypatch.setattr(uploads, "UPLOAD_READ_CHUNK_BYTES", 10)
    file = _upload(b"x" * 100, declared_size=None)  # 声明大小未知：只能边读边判
    with pytest.raises(uploads.UploadTooLargeError):
        asyncio.run(uploads.read_upload_limited(file, max_bytes=20))
    assert file.file.tell() == 30  # 第 3 块累计 30 > 20 即中止，未读完 100 字节


def test_read_upload_returns_all_bytes_within_limit(monkeypatch: pytest.MonkeyPatch) -> None:
    monkeypatch.setattr(uploads, "UPLOAD_READ_CHUNK_BYTES", 10)
    content = b"y" * 25
    data = asyncio.run(uploads.read_upload_limited(_upload(content, declared_size=25), max_bytes=25))
    assert data == content


def test_resume_parse_declared_oversize_file_returns_same_422_without_reading() -> None:
    """路由层：声明大小超限仍返回原错误码 RESUME_PARSE_FAILED / 422（不进入文本抽取与 LLM）。"""
    from fastapi.testclient import TestClient

    from app.main import app
    from app.services.resume_parser import MAX_UPLOAD_BYTES

    with mock.patch("app.routers.resume.extract_resume_text") as extract, TestClient(app, raise_server_exceptions=False) as client:
        resp = client.post(
            "/api/ai/resume/parse",
            files={"file": ("big.pdf", b"%PDF-1.4" + b"0" * MAX_UPLOAD_BYTES, "application/pdf")},
        )
    assert resp.status_code == 422, resp.text
    body = resp.json()
    assert body["code"] == "RESUME_PARSE_FAILED"
    assert body["requirement"] == "AI-PRS-01"
    assert "10MB" in body["message"]
    extract.assert_not_called()


# ---------------------------------------------------------------------------
# llm：pydantic ValidationError 摘要不得包含 input_value（模型原文 / PII）
# ---------------------------------------------------------------------------
class _Candidate(BaseModel):
    name: str
    age: int


def test_safe_validation_error_summary_omits_input_value_and_pii() -> None:
    with pytest.raises(ValidationError) as exc_info:
        _Candidate.model_validate({"name": "张三", "age": "秘密年龄abc"})
    summary = _safe_validation_error(exc_info.value)
    assert "input_value" not in summary
    assert "张三" not in summary
    assert "秘密年龄abc" not in summary
    assert "int_parsing" in summary and "age" in summary  # 仅保留 (type, loc)


def test_safe_validation_error_keeps_secret_masking_for_other_exceptions() -> None:
    assert _safe_validation_error(ValueError("bad key sk-abcd1234efgh in payload")) == "bad key sk-*** in payload"


# ---------------------------------------------------------------------------
# talent_milvus：删除分页循环有上限，删除未生效时告警退出而非死循环
# ---------------------------------------------------------------------------
class _FakeMilvusClient:
    def __init__(self, page_rows: int) -> None:
        self.page_rows = page_rows
        self.delete_calls = 0

    def has_collection(self, collection_name: str, timeout: float) -> bool:  # noqa: ARG002
        return True

    def query(self, collection_name: str, filter: str, output_fields: list[str], limit: int, timeout: float) -> list[dict]:  # noqa: ARG002
        return [{"item_pk": i} for i in range(min(self.page_rows, limit))]

    def delete(self, collection_name: str, ids: list[int], timeout: float) -> None:  # noqa: ARG002
        self.delete_calls += 1


def _run_remove_with_fake_client(monkeypatch: pytest.MonkeyPatch, page_rows: int) -> tuple[int, int, list[str]]:
    fake = _FakeMilvusClient(page_rows)
    monkeypatch.setattr(talent_milvus, "_invoke", lambda op, trace_id, requirement, callback: callback(fake))
    monkeypatch.setattr(talent_milvus, "_ensure_loaded", lambda client, name: None)

    captured: list[str] = []

    class _Capture(logging.Handler):
        def emit(self, record: logging.LogRecord) -> None:
            captured.append(record.getMessage())

    handler = _Capture(level=logging.WARNING)
    log = logging.getLogger("ai_service.talent_milvus")
    log.addHandler(handler)
    try:
        removed = talent_milvus.remove_items(item_ids=[1, 2, 3], trace_id="t-cap", requirement="AI-KNB-02")
    finally:
        log.removeHandler(handler)
    return removed, fake.delete_calls, captured


def test_remove_items_loop_is_capped_when_delete_never_takes_effect(monkeypatch: pytest.MonkeyPatch) -> None:
    removed, delete_calls, captured = _run_remove_with_fake_client(monkeypatch, page_rows=10_000)  # 每页始终满页
    assert removed == talent_milvus.MAX_REMOVE_PAGES * 10_000
    assert delete_calls == talent_milvus.MAX_REMOVE_PAGES * 10
    assert any("talent_milvus_remove_page_cap_reached" in m for m in captured)


def test_remove_items_partial_page_terminates_normally_without_cap_warning(monkeypatch: pytest.MonkeyPatch) -> None:
    removed, delete_calls, captured = _run_remove_with_fake_client(monkeypatch, page_rows=5)
    assert removed == 5
    assert delete_calls == 1
    assert not any("page_cap_reached" in m for m in captured)
