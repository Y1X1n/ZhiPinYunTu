"""AI-VOC-01 语音识别（ASR）：DeepSeek 工具 API ``POST {DEEPSEEK_BASE_URL}/v1/tools/asr``（PRD D21）。

官方规格（https://api-docs.deepseek.com/api/asr/）：
- 请求：multipart/form-data，仅一个字段 ``file``（16-bit PCM WAV 或 Ogg Opus，采样率 8k/16k/22.05k/24k/32k/44.1k/48k，
  单声道或立体声（仅识别左声道），≤8MiB、≤120 秒；语言自动检测，无 model 参数）；
- 响应 200：``{"request_id": "...", "text": "...", "duration_ms": 3200}``；
- 错误：400（非 WAV/Ogg Opus 或缺 file）/ 408 / 413 / 429 / 503 / 504。

本服务行为：
- 缺少 ``DEEPSEEK_API_KEY`` → HTTP 503 ``ASR_NOT_CONFIGURED``（由调用方降级为文字作答，NFR-09）；
- 空文件 / 超过 8MiB → HTTP 422 ``VALIDATION_ERROR``；
- 上游非 2xx / 连接异常 / 响应非法 → HTTP 502 ``ASR_FAILED``；超时（含上游 504）→ HTTP 504 ``ASR_FAILED``；
  调用方（application-service）统一映射为 50002 并提示候选人改用文字作答，不中断面试。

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
# 官方上限 8MiB（application-service 另有限制 5MB，此处兜底防异常大文件耗尽内存）
MAX_ASR_AUDIO_BYTES = 8 * 1024 * 1024

_DEFAULT_FILENAME = "audio.wav"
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


def _extract_transcript(body: Any) -> tuple[str, int | None] | None:
    """从上游响应 JSON 解析 ``(text, duration_ms)``；``text`` 缺失或类型非法返回 None。"""
    if not isinstance(body, dict):
        return None
    text = body.get("text")
    if not isinstance(text, str):
        return None
    duration_ms = body.get("duration_ms")
    if isinstance(duration_ms, bool) or not isinstance(duration_ms, int):
        duration_ms = None
    return text.strip(), duration_ms


async def transcribe(
    *,
    filename: str | None,
    content_type: str | None,
    data: bytes,
    trace_id: str | None = None,
) -> VoiceAsrResponse:
    """调用 DeepSeek 工具 API ASR 转写音频，返回 ``{text, durationMs}``（失败抛 AIError）。"""
    settings = get_settings()
    if not settings.asr_configured:
        # 不记录配置细节（避免泄露环境变量值）
        logger.warning("asr_call requirement=%s traceId=%s status=not_configured", REQUIREMENT, trace_id or "-")
        raise _not_configured(trace_id)

    if not data:
        raise _error("VALIDATION_ERROR", "音频文件为空，请重新录制后再试", 422, trace_id)
    if len(data) > MAX_ASR_AUDIO_BYTES:
        raise _error("VALIDATION_ERROR", "音频文件过大，请缩短录音后重试", 422, trace_id)

    url = settings.asr_endpoint
    headers = {"Authorization": f"Bearer {settings.deepseek_api_key.strip()}"}
    file_part = _build_file_part(filename, content_type, data)
    timeout = httpx.Timeout(ASR_READ_TIMEOUT_SECONDS, connect=ASR_CONNECT_TIMEOUT_SECONDS)
    started = time.perf_counter()

    try:
        async with httpx.AsyncClient(timeout=timeout) as client:
            # 官方接口仅接收 multipart 字段 file，无 model / language 参数（语言自动检测）
            response = await client.post(url, headers=headers, files={"file": file_part})
    except httpx.TimeoutException:
        latency_ms = int((time.perf_counter() - started) * 1000)
        logger.warning(
            "asr_call requirement=%s traceId=%s status=timeout latencyMs=%d bytes=%d",
            REQUIREMENT,
            trace_id or "-",
            latency_ms,
            len(data),
        )
        raise _failed(trace_id, timeout=True) from None
    except httpx.HTTPError as exc:
        latency_ms = int((time.perf_counter() - started) * 1000)
        logger.warning(
            "asr_call requirement=%s traceId=%s status=connection_error latencyMs=%d bytes=%d errorType=%s",
            REQUIREMENT,
            trace_id or "-",
            latency_ms,
            len(data),
            type(exc).__name__,
        )
        raise _failed(trace_id) from None

    latency_ms = int((time.perf_counter() - started) * 1000)
    if not response.is_success:
        logger.warning(
            "asr_call requirement=%s traceId=%s status=http_error httpStatus=%d latencyMs=%d bytes=%d",
            REQUIREMENT,
            trace_id or "-",
            response.status_code,
            latency_ms,
            len(data),
        )
        if response.status_code == 504:
            raise _failed(trace_id, timeout=True)
        raise _failed(trace_id)

    try:
        body = response.json()
    except ValueError:
        body = None
    parsed = _extract_transcript(body)
    if parsed is None:
        logger.warning(
            "asr_call requirement=%s traceId=%s status=invalid_output httpStatus=%d latencyMs=%d bytes=%d",
            REQUIREMENT,
            trace_id or "-",
            response.status_code,
            latency_ms,
            len(data),
        )
        raise _failed(trace_id)
    text, duration_ms = parsed

    logger.info(
        "asr_call requirement=%s traceId=%s status=ok httpStatus=%d latencyMs=%d bytes=%d textChars=%d durationMs=%s",
        REQUIREMENT,
        trace_id or "-",
        response.status_code,
        latency_ms,
        len(data),
        len(text),
        duration_ms if duration_ms is not None else "-",
    )
    return VoiceAsrResponse(text=text, durationMs=duration_ms)
