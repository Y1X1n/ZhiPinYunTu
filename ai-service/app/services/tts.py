"""AI-VOC-02 语音合成（TTS）：DeepSeek 工具 API ``POST {DEEPSEEK_BASE_URL}/v1/tools/tts``（PRD D21）。

官方规格（https://api-docs.deepseek.com/api/tts/ 与 /guides/tts/）：
- 请求 JSON：``{text, voice_id, format, filter_markdown}``；
  ``voice_id``：``stella``（女声，默认）/ ``tide``（男声）；``format``：``wav``（默认，audio/wav）/
  ``pcm``（24kHz 16-bit 有符号单声道裸流，audio/pcm）；``filter_markdown`` 默认 true；
- 响应 200：流式音频（单次最多 30 分钟音频）；若合成中途失败响应会被截断，按失败处理；
- 限制：文本非空、≤10000 计费字符（中文字符按 2 计，其余按 1 计）、请求体 ≤64KiB；
- 上游错误：400（无可读文本或内容审核未通过）/ 429（并发过多）/ 503（繁忙）/ 504（合成超时）。

本服务错误映射：
- 缺少 ``DEEPSEEK_API_KEY`` → HTTP 503 ``TTS_NOT_CONFIGURED``；
- 文本为空 / 超长 / 请求体超限 → HTTP 422 ``VALIDATION_ERROR``；上游 400 → HTTP 422 ``TTS_TEXT_REJECTED``；
- 上游 429/503/5xx、连接异常、响应非音频 / 非法 / 截断 → HTTP 502 ``TTS_FAILED``；
  超时（含上游 504）→ HTTP 504 ``TTS_FAILED``。

日志只记录观测字段（traceId、音色、格式、耗时、字符数、音频字节数、上游状态码），不记录 API Key 与正文。
"""

from __future__ import annotations

import json
import logging
import time
from dataclasses import dataclass

import httpx

from app.core.config import get_settings
from app.core.errors import AIError

logger = logging.getLogger("ai_service.tts")

REQUIREMENT = "AI-VOC-02"
TTS_CONNECT_TIMEOUT_SECONDS = 10.0
TTS_READ_TIMEOUT_SECONDS = 60.0
MAX_TTS_BILLED_CHARS = 10_000
MAX_TTS_BODY_BYTES = 64 * 1024
ALLOWED_VOICES = ("stella", "tide")
ALLOWED_FORMATS = ("wav", "pcm")
DEFAULT_VOICE_ID = "stella"
DEFAULT_FORMAT = "wav"

_MEDIA_TYPES = {"wav": "audio/wav", "pcm": "audio/pcm"}


@dataclass(frozen=True)
class TtsResult:
    """一次成功合成的结果：音频字节 + 媒体类型 + 实际参数。"""

    audio: bytes
    media_type: str
    voice_id: str
    audio_format: str
    billed_chars: int


def _error(code: str, message: str, status_code: int, trace_id: str | None) -> AIError:
    return AIError(
        code=code,
        message=message,
        requirement=REQUIREMENT,
        status_code=status_code,
        trace_id=trace_id,
    )


def _not_configured(trace_id: str | None) -> AIError:
    return _error("TTS_NOT_CONFIGURED", "语音合成未配置，请联系管理员", 503, trace_id)


def _failed(trace_id: str | None, *, timeout: bool = False) -> AIError:
    message = "语音合成超时，请稍后重试" if timeout else "语音合成失败，请稍后重试"
    return _error("TTS_FAILED", message, 504 if timeout else 502, trace_id)


def billed_char_count(text: str) -> int:
    """计费字符数：中文 / 全角等 CJK 字符按 2 计，其余（字母、数字、空格等）按 1 计。"""
    return sum(2 if ord(ch) >= 0x2E80 else 1 for ch in text)


def normalize_wav(body: bytes) -> tuple[bytes, bool]:
    """校验 WAV 结构并把流式响应的占位长度（RIFF / data 的 0xFFFFFFFF）改写为实际长度。

    官方接口以 HTTP chunked 流式返回 WAV，头部 RIFF size 与 data size 常为 ``0xFFFFFFFF`` 占位；
    返回值 ``(audio, True)`` 表示结构合法，``(body, False)`` 表示非法或截断（按失败处理）。
    """
    if len(body) < 44 or body[:4] != b"RIFF" or body[8:12] != b"WAVE":
        return body, False
    riff_size = int.from_bytes(body[4:8], "little")
    riff_wild = riff_size in (0, 0xFFFFFFFF)
    if not riff_wild and riff_size + 8 != len(body):
        return body, False
    pos = 12
    data_offset = -1
    data_size = 0
    data_wild = False
    while pos + 8 <= len(body):
        chunk_id = body[pos : pos + 4]
        chunk_size = int.from_bytes(body[pos + 4 : pos + 8], "little")
        if chunk_id == b"data":
            data_offset = pos + 8
            if chunk_size in (0, 0xFFFFFFFF):
                data_wild = True
                data_size = len(body) - data_offset
            else:
                data_size = chunk_size
                if data_size == 0 or data_offset + data_size != len(body):
                    return body, False
            break
        payload_end = pos + 8 + chunk_size
        if payload_end > len(body):
            return body, False
        pos = payload_end + (chunk_size & 1)
    if data_offset < 0 or data_size < 2 or data_size % 2 != 0:
        return body, False
    if not riff_wild and not data_wild:
        return body, True
    out = bytearray(body)
    out[4:8] = (len(body) - 8).to_bytes(4, "little")
    out[data_offset - 4 : data_offset] = data_size.to_bytes(4, "little")
    return bytes(out), True


def is_valid_pcm(body: bytes) -> bool:
    """裸 PCM（16-bit 有符号单声道）至少一个采样点且字节数为偶数。"""
    return len(body) >= 2 and len(body) % 2 == 0


async def synthesize(
    *,
    text: str,
    voice_id: str | None = None,
    audio_format: str | None = None,
    filter_markdown: bool | None = None,
    trace_id: str | None = None,
) -> TtsResult:
    """调用 DeepSeek 工具 API TTS 合成语音，返回音频字节与媒体类型（失败抛 AIError）。"""
    settings = get_settings()
    if not settings.tts_configured:
        logger.warning("tts_call requirement=%s traceId=%s status=not_configured", REQUIREMENT, trace_id or "-")
        raise _not_configured(trace_id)

    cleaned = (text or "").strip()
    if not cleaned:
        raise _error("VALIDATION_ERROR", "待合成文本不能为空", 422, trace_id)

    voice = (voice_id or DEFAULT_VOICE_ID).strip().lower() or DEFAULT_VOICE_ID
    if voice not in ALLOWED_VOICES:
        raise _error("VALIDATION_ERROR", "不支持的音色（可选：stella / tide）", 422, trace_id)
    fmt = (audio_format or DEFAULT_FORMAT).strip().lower() or DEFAULT_FORMAT
    if fmt not in ALLOWED_FORMATS:
        raise _error("VALIDATION_ERROR", "不支持的音频格式（可选：wav / pcm）", 422, trace_id)

    billed_chars = billed_char_count(cleaned)
    if billed_chars > MAX_TTS_BILLED_CHARS:
        raise _error(
            "VALIDATION_ERROR",
            f"待合成文本过长（{billed_chars} 计费字符，上限 {MAX_TTS_BILLED_CHARS}）",
            422,
            trace_id,
        )
    payload = {
        "text": cleaned,
        "voice_id": voice,
        "format": fmt,
        "filter_markdown": True if filter_markdown is None else bool(filter_markdown),
    }
    body_bytes = json.dumps(payload, ensure_ascii=False).encode("utf-8")
    if len(body_bytes) > MAX_TTS_BODY_BYTES:
        raise _error("VALIDATION_ERROR", "待合成文本过长（请求体超过 64KiB 上限）", 422, trace_id)

    url = settings.tts_endpoint
    headers = {
        "Authorization": f"Bearer {settings.deepseek_api_key.strip()}",
        "Content-Type": "application/json",
    }
    timeout = httpx.Timeout(TTS_READ_TIMEOUT_SECONDS, connect=TTS_CONNECT_TIMEOUT_SECONDS)
    started = time.perf_counter()

    def log_line(status: str, extra: str, latency_ms: int, http_status: int | None = None, audio_bytes: int = 0) -> None:
        logger.info(
            "tts_call requirement=%s traceId=%s voice=%s format=%s status=%s httpStatus=%s latencyMs=%d "
            "textChars=%d billedChars=%d audioBytes=%d%s",
            REQUIREMENT,
            trace_id or "-",
            voice,
            fmt,
            status,
            http_status if http_status is not None else "-",
            latency_ms,
            len(cleaned),
            billed_chars,
            audio_bytes,
            extra,
        )

    try:
        async with httpx.AsyncClient(timeout=timeout) as client:
            response = await client.post(url, headers=headers, content=body_bytes)
    except httpx.TimeoutException:
        latency_ms = int((time.perf_counter() - started) * 1000)
        log_line("timeout", "", latency_ms)
        raise _failed(trace_id, timeout=True) from None
    except httpx.HTTPError as exc:
        latency_ms = int((time.perf_counter() - started) * 1000)
        log_line("connection_error", f" errorType={type(exc).__name__}", latency_ms)
        raise _failed(trace_id) from None

    latency_ms = int((time.perf_counter() - started) * 1000)
    if response.status_code == 400:
        log_line("text_rejected", "", latency_ms, response.status_code)
        raise _error(
            "TTS_TEXT_REJECTED",
            "文本无法朗读（可能包含不可读内容或未通过内容审核）",
            422,
            trace_id,
        )
    if not response.is_success:
        log_line("http_error", "", latency_ms, response.status_code)
        if response.status_code == 504:
            raise _failed(trace_id, timeout=True)
        raise _failed(trace_id)

    audio = response.content
    content_type = (response.headers.get("content-type") or "").split(";", 1)[0].strip().lower()
    if fmt == "wav":
        audio, complete = normalize_wav(audio)
    else:
        complete = is_valid_pcm(audio)
    if not content_type.startswith("audio/") or not complete:
        log_line(
            "invalid_output",
            f" contentType={content_type or '-'} complete={str(complete).lower()}",
            latency_ms,
            response.status_code,
            len(audio),
        )
        raise _failed(trace_id)

    log_line("ok", "", latency_ms, response.status_code, len(audio))
    return TtsResult(
        audio=audio,
        media_type=_MEDIA_TYPES[fmt],
        voice_id=voice,
        audio_format=fmt,
        billed_chars=billed_chars,
    )
