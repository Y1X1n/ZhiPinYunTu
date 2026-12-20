"""招聘分析洞察（AI-ANL-01）能力编排（M3 真实调用 DeepSeek，沿用 ``app/services/llm.py`` 封装）。

- 输入：``{scope:"HR"|"PLATFORM", stats: object}``（校验见 ``app.schemas.analysis``）；
- 处理：版本化提示词 ``AI-ANL-01:v1``（``app/prompts/analysis.py``）把 scope 与 stats 以 ``<data>``
  数据块送入 DeepSeek，要求只依据 stats 中的真实数字输出 JSON ``{summary, highlights, suggestions}``；
  highlights / suggestions 各 2-5 条：超限由 pydantic 归一截断至 5 条，不足 2 条校验失败并由
  ``chat_json`` 带纠错提示重试一次（仍失败 → 502 ``AI_INVALID_OUTPUT``）；
- 异常：超时 / 上游失败 / 未配置密钥统一映射为 :class:`app.core.errors.AIError`（504 / 502 / 503）。
"""

from __future__ import annotations

import logging
from typing import Any

from app.core.errors import LLMError, to_ai_error
from app.prompts import analysis as analysis_prompts
from app.schemas.analysis import (
    AnalysisInsightLLMOutput,
    AnalysisInsightRequest,
    AnalysisInsightResponse,
    truncate_stats,
)
from app.services.llm import get_llm_client

logger = logging.getLogger("ai_service.analysis")


async def insight(payload: AnalysisInsightRequest) -> AnalysisInsightResponse:
    """基于平台 / 企业统计数据生成中文分析洞察（摘要 + 关键发现 + 可执行建议）。"""
    data: dict[str, Any] = {
        "scope": payload.scope,
        "stats": truncate_stats(payload.stats),
    }
    messages = analysis_prompts.build_messages(data)
    client = get_llm_client()
    try:
        raw = await client.chat_json(
            messages,
            response_schema=AnalysisInsightLLMOutput,
            trace_id=payload.traceId,
            requirement=analysis_prompts.PROMPT_ID,
            prompt_version=analysis_prompts.PROMPT_FULL_VERSION,
            temperature=0.2,
            max_tokens=1600,
        )
    except LLMError as exc:
        raise to_ai_error(exc, requirement=analysis_prompts.PROMPT_ID, trace_id=payload.traceId) from exc

    output = AnalysisInsightLLMOutput.model_validate(raw)
    logger.info(
        "analysis_insight_generated requirement=%s traceId=%s scope=%s highlights=%d suggestions=%d",
        analysis_prompts.PROMPT_ID,
        payload.traceId or "-",
        payload.scope,
        len(output.highlights),
        len(output.suggestions),
    )
    return AnalysisInsightResponse(
        summary=output.summary,
        highlights=output.highlights,
        suggestions=output.suggestions,
    )
