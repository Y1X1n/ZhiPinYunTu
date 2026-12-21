"""求职助手（AI-QA-01/02）能力编排（M3 真实调用 DeepSeek，沿用 ``app/services/llm.py`` 封装）。

- 输入：``{messages:[{role, content}], context?: {page?, resume?, job?}}``（校验见 ``app.schemas.qa``）；
- 处理：版本化提示词 ``AI-QA-01:v1``（``app/prompts/qa.py``）把完整对话与可选上下文以 ``<data>``
  数据块（防提示词注入）送入 DeepSeek，要求输出 JSON ``{reply, suggestions}`` 并经 pydantic 校验；
  ``chat_json`` 自带「校验失败带纠错提示重试一次」；仍失败（``LLMOutputInvalidError``）则**降级为纯文本**：
  用降级提示词调用 ``chat_text`` 把纯文本回复放入 ``reply``（``suggestions`` 为空），不让整次对话失败；
- 输出：``{reply, suggestions}``（suggestions 0-3 条、每条 ≤30 字，服务端归一去重 / 截断）；
- 异常：超时 / 上游失败 / 未配置密钥统一映射为 :class:`app.core.errors.AIError`（504 / 502 / 503）。
- 流式问答（M8，``POST /api/ai/qa/chat/stream``）：``stream_chat_frames`` 为 SSE 帧异步生成器，
  版本化提示词 ``AI-QA-01:stream-v1``（纯文本中文回答），逐块输出 ``data: {"delta": "..."}``，
  结束输出 ``data: {"done": true}`` + ``data: [DONE]``；流中异常转为 ``data: {"error": {...}}`` +
  ``data: [DONE]``（不重试已输出部分）；Key 未配置由 ``ensure_stream_configured`` 在开始流之前抛出
  ``AIError(503 AI_NOT_CONFIGURED)``。
"""

from __future__ import annotations

import asyncio
import json
import logging
from typing import Any, AsyncIterator

from app.core.errors import (
    AIError,
    LLMError,
    LLMNotConfiguredError,
    LLMOutputInvalidError,
    to_ai_error,
)
from app.prompts import qa as qa_prompts
from app.schemas.qa import (
    QaChatLLMOutput,
    QaChatRequest,
    QaChatResponse,
    truncate_context_object,
)
from app.services.llm import get_llm_client

logger = logging.getLogger("ai_service.qa")

# 送入模型的回答 token 上限（简洁分点回答足够）
MAX_QA_REPLY_TOKENS = 1500
# SSE 流结束标记帧
SSE_DONE_FRAME = "data: [DONE]\n\n"


def _build_data(payload: QaChatRequest) -> dict[str, Any]:
    """构造送入模型的 ``<data>`` 数据：完整多轮消息 + 可选上下文（超长对象裁剪）。"""
    data: dict[str, Any] = {
        "messages": [{"role": item.role, "content": item.content} for item in payload.messages],
    }
    if payload.context is not None:
        context_view = payload.context.model_dump(exclude_none=True)
        for key in ("resume", "job"):
            value = context_view.get(key)
            if isinstance(value, dict):
                context_view[key] = truncate_context_object(value)
        if context_view:
            data["context"] = context_view
    return data


async def _fallback_plain_text(data: dict[str, Any], *, trace_id: str | None) -> QaChatResponse:
    """结构化 JSON 输出重试后仍失败时的纯文本降级：纯文本回复放入 reply，suggestions 为空。"""
    messages = qa_prompts.build_plain_fallback_messages(data)
    client = get_llm_client()
    try:
        text = await client.chat_text(
            messages,
            trace_id=trace_id,
            requirement=qa_prompts.PROMPT_ID,
            prompt_version=qa_prompts.PROMPT_FULL_VERSION,
            temperature=0.4,
            max_tokens=MAX_QA_REPLY_TOKENS,
        )
    except LLMError as exc:
        raise to_ai_error(exc, requirement=qa_prompts.PROMPT_ID, trace_id=trace_id) from exc
    reply = text.strip()
    if not reply:
        raise AIError(
            code="AI_INVALID_OUTPUT",
            message="模型返回结果格式异常，请稍后重试",
            requirement=qa_prompts.PROMPT_ID,
            status_code=502,
            trace_id=trace_id,
        )
    logger.info(
        "qa_chat_answered requirement=%s traceId=%s replyChars=%d suggestions=0 fallback=true",
        qa_prompts.PROMPT_ID,
        trace_id or "-",
        len(reply),
    )
    return QaChatResponse(reply=reply, suggestions=[])


async def chat(payload: QaChatRequest) -> QaChatResponse:
    """求职助手多轮问答（真实调用 DeepSeek；JSON 校验失败重试一次，仍失败降级纯文本）。"""
    data = _build_data(payload)
    messages = qa_prompts.build_messages(data)
    client = get_llm_client()
    try:
        raw = await client.chat_json(
            messages,
            response_schema=QaChatLLMOutput,
            trace_id=payload.traceId,
            requirement=qa_prompts.PROMPT_ID,
            prompt_version=qa_prompts.PROMPT_FULL_VERSION,
            temperature=0.4,
            max_tokens=MAX_QA_REPLY_TOKENS,
        )
        output = QaChatLLMOutput.model_validate(raw)
    except LLMOutputInvalidError as exc:
        logger.warning(
            "qa_chat_json_invalid_fallback requirement=%s traceId=%s error=%s",
            qa_prompts.PROMPT_ID,
            payload.traceId or "-",
            type(exc).__name__,
        )
        return await _fallback_plain_text(data, trace_id=payload.traceId)
    except LLMError as exc:
        raise to_ai_error(exc, requirement=qa_prompts.PROMPT_ID, trace_id=payload.traceId) from exc

    logger.info(
        "qa_chat_answered requirement=%s traceId=%s messages=%d replyChars=%d suggestions=%d fallback=false",
        qa_prompts.PROMPT_ID,
        payload.traceId or "-",
        len(payload.messages),
        len(output.reply),
        len(output.suggestions),
    )
    return QaChatResponse(reply=output.reply, suggestions=output.suggestions)


# ---------------------------------------------------------------------------
# 流式问答（M8 · POST /api/ai/qa/chat/stream）
# ---------------------------------------------------------------------------
def ensure_stream_configured(trace_id: str | None = None) -> None:
    """流开始前检查 LLM Key：未配置抛 ``AIError(503 AI_NOT_CONFIGURED)``（此时尚未开始流，返回统一 JSON 错误体）。"""
    if not get_llm_client().configured:
        raise to_ai_error(
            LLMNotConfiguredError("未配置 DEEPSEEK_API_KEY，无法调用 DeepSeek API"),
            requirement=qa_prompts.PROMPT_ID,
            trace_id=trace_id,
        )


def _sse_data_frame(payload_obj: dict[str, Any]) -> str:
    """构造单个 SSE 数据帧：``data: {...}\\n\\n``（JSON 保留中文不转义）。"""
    return f"data: {json.dumps(payload_obj, ensure_ascii=False)}\n\n"


def _sse_error_frame(code: str, message: str) -> str:
    """构造流中错误帧：``data: {"error": {"code": "...", "message": "..."}}\\n\\n``。"""
    return _sse_data_frame({"error": {"code": code, "message": message}})


async def stream_chat_frames(payload: QaChatRequest) -> AsyncIterator[str]:
    """流式问答 SSE 帧生成器（AI-QA-01 流式；提示词 ``AI-QA-01:stream-v1``）。

    帧格式：
    - 文本增量：``data: {"delta": "..."}\\n\\n``
    - 正常结束：``data: {"done": true}\\n\\n`` + ``data: [DONE]\\n\\n``
    - 流中错误：``data: {"error": {"code": "AI_TIMEOUT|AI_UPSTREAM_ERROR|AI_INVALID_OUTPUT|AI_NOT_CONFIGURED",
      "message": "..."}}\\n\\n`` + ``data: [DONE]\\n\\n``
    """
    data = _build_data(payload)
    messages = qa_prompts.build_stream_messages(data)
    client = get_llm_client()
    emitted_chunks = 0
    emitted_chars = 0
    try:
        async for piece in client.chat_stream(
            messages,
            trace_id=payload.traceId,
            requirement=qa_prompts.PROMPT_ID,
            prompt_version=qa_prompts.STREAM_PROMPT_FULL_VERSION,
            temperature=0.4,
            max_tokens=MAX_QA_REPLY_TOKENS,
        ):
            if not piece:
                continue
            emitted_chunks += 1
            emitted_chars += len(piece)
            yield _sse_data_frame({"delta": piece})
    except asyncio.CancelledError:
        # 客户端断开 / 服务关闭：停止上游流，不补发结束帧（重试 / 收尾均不再继续）
        logger.info(
            "qa_chat_stream_cancelled requirement=%s traceId=%s chunks=%d chars=%d",
            qa_prompts.PROMPT_ID,
            payload.traceId or "-",
            emitted_chunks,
            emitted_chars,
        )
        raise
    except LLMError as exc:
        ai_error = to_ai_error(exc, requirement=qa_prompts.PROMPT_ID, trace_id=payload.traceId)
        logger.warning(
            "qa_chat_stream_failed requirement=%s traceId=%s code=%s chunks=%d chars=%d errorType=%s",
            qa_prompts.PROMPT_ID,
            payload.traceId or "-",
            ai_error.code,
            emitted_chunks,
            emitted_chars,
            type(exc).__name__,
        )
        yield _sse_error_frame(ai_error.code, ai_error.message)
        yield SSE_DONE_FRAME
        return
    except Exception as exc:  # noqa: BLE001 - 流中异常必须转为 SSE 错误帧，避免响应中途异常中断
        logger.warning(
            "qa_chat_stream_error requirement=%s traceId=%s chunks=%d chars=%d errorType=%s",
            qa_prompts.PROMPT_ID,
            payload.traceId or "-",
            emitted_chunks,
            emitted_chars,
            type(exc).__name__,
        )
        yield _sse_error_frame("AI_UPSTREAM_ERROR", "模型服务调用失败，请稍后重试")
        yield SSE_DONE_FRAME
        return

    if emitted_chars <= 0:
        logger.warning(
            "qa_chat_stream_empty requirement=%s traceId=%s",
            qa_prompts.PROMPT_ID,
            payload.traceId or "-",
        )
        yield _sse_error_frame("AI_INVALID_OUTPUT", "模型返回结果格式异常，请稍后重试")
    else:
        logger.info(
            "qa_chat_stream_answered requirement=%s promptVersion=%s traceId=%s messages=%d chunks=%d chars=%d",
            qa_prompts.PROMPT_ID,
            qa_prompts.STREAM_PROMPT_FULL_VERSION,
            payload.traceId or "-",
            len(payload.messages),
            emitted_chunks,
            emitted_chars,
        )
        yield _sse_data_frame({"done": True})
    yield SSE_DONE_FRAME
