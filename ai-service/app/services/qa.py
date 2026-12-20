"""求职助手（AI-QA-01/02）能力编排（M3 真实调用 DeepSeek，沿用 ``app/services/llm.py`` 封装）。

- 输入：``{messages:[{role, content}], context?: {page?, resume?, job?}}``（校验见 ``app.schemas.qa``）；
- 处理：版本化提示词 ``AI-QA-01:v1``（``app/prompts/qa.py``）把完整对话与可选上下文以 ``<data>``
  数据块（防提示词注入）送入 DeepSeek，要求输出 JSON ``{reply, suggestions}`` 并经 pydantic 校验；
  ``chat_json`` 自带「校验失败带纠错提示重试一次」；仍失败（``LLMOutputInvalidError``）则**降级为纯文本**：
  用降级提示词调用 ``chat_text`` 把纯文本回复放入 ``reply``（``suggestions`` 为空），不让整次对话失败；
- 输出：``{reply, suggestions}``（suggestions 0-3 条、每条 ≤30 字，服务端归一去重 / 截断）；
- 异常：超时 / 上游失败 / 未配置密钥统一映射为 :class:`app.core.errors.AIError`（504 / 502 / 503）。
"""

from __future__ import annotations

import logging
from typing import Any

from app.core.errors import AIError, LLMError, LLMOutputInvalidError, to_ai_error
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
