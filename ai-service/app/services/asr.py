"""AI-VOC-01 语音识别（ASR）适配层（M2；PRD D20：DeepSeek 官方暂无 ASR 接口，按可配置预留）。

行为约定（M2_CONTRACTS §3）：
- 未配置（``DEEPSEEK_ASR_BASE_URL`` 或 ``DEEPSEEK_ASR_MODEL`` 为空，或缺少 API Key）→ HTTP 503
  ``{"code":"ASR_NOT_CONFIGURED","message":"语音识别未配置，请改用文字作答","requirement":"AI-VOC-01"}``；
- 已配置 → 以 multipart 向 ``{DEEPSEEK_ASR_BASE_URL}/audio/transcriptions`` 发送
  ``file`` + ``model=DEEPSEEK_ASR_MODEL``（Header ``Authorization: Bearer <DEEPSEEK_API_KEY>``，
  超时 connect 10s / read 60s），解析上游响应 ``text`` 返回 ``{"text": ...}``；
- 上游非 2xx / 连接异常 / 响应非法 → HTTP 502 ``ASR_FAILED``；超时 → HTTP 504 ``ASR_FAILED``；
  调用方（application-service）映射为 50002 并提示候选人改用文字作答，不中断面试（NFR-09）。

日志只记录观测字段（traceId、耗时、字节数、上游状态码），**不记录 API Key 与音频 / 转写正文**。
"""

from __future__ import annotations

import logging
import mimetypes
import time
from typing import Any

import httpx

from app.core.config import get_settings
from app.core.errors import AIError
from app.schemas.voice import VoiceAsrResponse

logger = logging.getLogger("ai_service.asr")

REQUIREMENT = "AI-VOC-01"
ASR_CONNECT_TIMEOUT_SECONDS = 10.0
ASR_READ_TIMEOUT_SECONDS = 60.0
# 单个音频大小保护上限（application-service 已限制 5MB，此处仅防止异常大文件耗尽内存）
MAX_ASR_AUDIO_BYTES = 25 * 1024 * 1024

_DEFAULT_FILENAME = "audio.webm"
_DEFAULT_CONTENT_TYPE = "application/octet-stream"


def _error(code: str, message: str, status_code: int, trace_id: str | None) -> AIError:
    return AIError(
        code=code,
        message=message,
        requirement=REQUIREMENT,
        status_code=status_code,
        trace_id=trace_id,
    )


def _not_configured(trace_id: str | None) -> AIError:
    return _error("ASR_NOT_CONFIGURED", "语音识别未配置，请改用文字作答", 503, trace_id)


def _failed(trace_id: str | None, *, timeout: bool = False) -> AIError:
    message = "语音识别超时，可改用文字作答" if timeout else "语音识别失败，可改用文字作答"
    return _error("ASR_FAILED", message, 504 if timeout else 502, trace_id)


def _build_file_part(
    filename: str | None, content_type: str | None, data: bytes
) -> tuple[str, bytes, str]:
    """构造 multipart 的 file 元组（文件名与 Content-Type 缺失时给出安全默认值）。"""
    name = (filename or "").strip().replace("\\", "/").rsplit("/", 1)[-1] or _DEFAULT_FILENAME
    mime = (content_type or "").split(";", 1)[0].strip()
    if not mime or mime == _DEFAULT_CONTENT_TYPE:
        mime = mimetypes.guess_type(name)[0] or _DEFAULT_CONTENT_TYPE
    return name, data, mime


def _extract_text(body: Any) -> str | None:
    """从上游响应 JSON 中解析转写文本 ``text``；缺失或类型非法返回 None。"""
    if not isinstance(body, dict):
        return None
    text = body.get("text")
    if not isinstance(text, str):
        return None
    return text.strip()


async def transcribe(
    *,
    filename: str | None,
    content_type: str | None,
    data: bytes,
    trace_id: str | None = None,
) -> VoiceAsrResponse:
    """调用可配置的 OpenAI 兼容 ASR 接口转写音频，返回 ``{text}``（失败抛 AIError）。"""
    settings = get_settings()
    if not settings.asr_configured:
        # 不记录配置细节（避免泄露环境变量值）
        logger.warning("asr_call requirement=%s traceId=%s status=not_configured", REQUIREMENT, trace_id or "-")
        raise _not_configured(trace_id)

    if not data:
        raise _error("VALIDATION_ERROR", "音频文件为空，请重新录制后再试", 422, trace_id)
    if len(data) > MAX_ASR_AUDIO_BYTES:
        raise _error("VALIDATION_ERROR", "音频文件过大，请缩短录音后重试", 422, trace_id)

    url = f"{settings.deepseek_asr_base_url.strip().rstrip('/')}/audio/transcriptions"
    headers = {"Authorization": f"Bearer {settings.deepseek_api_key.strip()}"}
    file_part = _build_file_part(filename, content_type, data)
    timeout = httpx.Timeout(ASR_READ_TIMEOUT_SECONDS, connect=ASR_CONNECT_TIMEOUT_SECONDS)
    started = time.perf_counter()

    try:
        async with httpx.AsyncClient(timeout=timeout) as client:
            response = await client.post(
                url,
                headers=headers,
                data={"model": settings.deepseek_asr_model.strip()},
                files={"file": file_part},
            )
    except httpx.TimeoutException:
        latency_ms = int((time.perf_counter() - started) * 1000)
        logger.warning(
            "asr_call requirement=%s traceId=%s model=%s status=timeout latencyMs=%d bytes=%d",
            REQUIREMENT,
            trace_id or "-",
            settings.deepseek_asr_model.strip(),
            latency_ms,
            len(data),
        )
        raise _failed(trace_id, timeout=True) from None
    except httpx.HTTPError as exc:
        latency_ms = int((time.perf_counter() - started) * 1000)
        logger.warning(
            "asr_call requirement=%s traceId=%s model=%s status=connection_error latencyMs=%d bytes=%d errorType=%s",
            REQUIREMENT,
            trace_id or "-",
            settings.deepseek_asr_model.strip(),
            latency_ms,
            len(data),
            type(exc).__name__,
        )
        raise _failed(trace_id) from None

    latency_ms = int((time.perf_counter() - started) * 1000)
    if not response.is_success:
        logger.warning(
            "asr_call requirement=%s traceId=%s model=%s status=http_error httpStatus=%d latencyMs=%d bytes=%d",
            REQUIREMENT,
            trace_id or "-",
            settings.deepseek_asr_model.strip(),
            response.status_code,
            latency_ms,
            len(data),
        )
        raise _failed(trace_id)

    try:
        body = response.json()
    except ValueError:
        body = None
    text = _extract_text(body)
    if text is None:
        logger.warning(
            "asr_call requirement=%s traceId=%s model=%s status=invalid_output httpStatus=%d latencyMs=%d bytes=%d",
            REQUIREMENT,
            trace_id or "-",
            settings.deepseek_asr_model.strip(),
            response.status_code,
            latency_ms,
            len(data),
        )
        raise _failed(trace_id)

    logger.info(
        "asr_call requirement=%s traceId=%s model=%s status=ok httpStatus=%d latencyMs=%d bytes=%d textChars=%d",
        REQUIREMENT,
        trace_id or "-",
        settings.deepseek_asr_model.strip(),
        response.status_code,
        latency_ms,
        len(data),
        len(text),
    )
    return VoiceAsrResponse(text=text)
