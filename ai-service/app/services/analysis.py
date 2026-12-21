"""招聘分析洞察（AI-ANL-01）与趋势预测（AI-ANL-02）能力编排（沿用 ``app/services/llm.py`` 封装）。

AI-ANL-01（insight）：
- 输入：``{scope:"HR"|"PLATFORM", stats: object}``（校验见 ``app.schemas.analysis``）；
- 处理：版本化提示词 ``AI-ANL-01:v1``（``app/prompts/analysis.py``）把 scope 与 stats 以 ``<data>``
  数据块送入 DeepSeek，要求只依据 stats 中的真实数字输出 JSON ``{summary, highlights, suggestions}``；
  highlights / suggestions 各 2-5 条：超限由 pydantic 归一截断至 5 条，不足 2 条校验失败并由
  ``chat_json`` 带纠错提示重试一次（仍失败 → 502 ``AI_INVALID_OUTPUT``）；
- 异常：超时 / 上游失败 / 未配置密钥统一映射为 :class:`app.core.errors.AIError`（504 / 502 / 503）。

AI-ANL-02（forecast，M8）：
- 输入：``{scope:"HR"|"PLATFORM", stats: object(非空), horizonDays?: 7-90 默认 30（越界钳制）}``；
- 处理：版本化提示词 ``AI-ANL-02:v1`` 输出 JSON ``{summary, demandTrend, recruitmentDifficulty,
  timeToHire, supplyGap, risks, actions}``，经 :class:`AnalysisForecastLLMOutput` 服务端规范化
  （score 0-100 取整、rangeMin ≥ 1、estimatedDays ∈ [rangeMin, rangeMax]、条数截断/不足重试）；
  JSON 校验失败由 ``chat_json`` 带纠错提示重试一次，仍失败 → 502 ``AI_INVALID_OUTPUT``；
- 异常映射同 insight（超时 504 ``AI_TIMEOUT`` / 上游失败 502 ``AI_UPSTREAM_ERROR`` / 未配置 503
  ``AI_NOT_CONFIGURED``）。
"""

from __future__ import annotations

import logging
from typing import Any

from app.core.errors import LLMError, to_ai_error
from app.prompts import analysis as analysis_prompts
from app.schemas.analysis import (
    AnalysisForecastLLMOutput,
    AnalysisForecastRequest,
    AnalysisForecastResponse,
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


async def forecast(payload: AnalysisForecastRequest) -> AnalysisForecastResponse:
    """基于平台 / 企业统计数据预测未来 horizonDays 天的招聘趋势（AI-ANL-02）。

    只依据 stats 中的真实数字（提示词版本 ``AI-ANL-02:v1``）；结构化输出经 pydantic 规范化与校验，
    校验失败由 ``chat_json`` 带纠错提示重试一次，仍失败 → 502 ``AI_INVALID_OUTPUT``。
    """
    data: dict[str, Any] = {
        "scope": payload.scope,
        "stats": truncate_stats(payload.stats),
        "horizonDays": payload.horizonDays,
    }
    messages = analysis_prompts.build_forecast_messages(data)
    client = get_llm_client()
    try:
        raw = await client.chat_json(
            messages,
            response_schema=AnalysisForecastLLMOutput,
            trace_id=payload.traceId,
            requirement=analysis_prompts.FORECAST_PROMPT_ID,
            prompt_version=analysis_prompts.FORECAST_PROMPT_FULL_VERSION,
            temperature=0.2,
            max_tokens=1800,
        )
    except LLMError as exc:
        raise to_ai_error(exc, requirement=analysis_prompts.FORECAST_PROMPT_ID, trace_id=payload.traceId) from exc

    output = AnalysisForecastLLMOutput.model_validate(raw)
    logger.info(
        "analysis_forecast_generated requirement=%s promptVersion=%s traceId=%s scope=%s horizonDays=%d "
        "demandTrend=%s recruitmentDifficulty=%s estimatedDays=%d risks=%d actions=%d",
        analysis_prompts.FORECAST_PROMPT_ID,
        analysis_prompts.FORECAST_PROMPT_FULL_VERSION,
        payload.traceId or "-",
        payload.scope,
        payload.horizonDays,
        output.demandTrend.level,
        output.recruitmentDifficulty.level,
        output.timeToHire.estimatedDays,
        len(output.risks),
        len(output.actions),
    )
    return AnalysisForecastResponse(
        summary=output.summary,
        demandTrend=output.demandTrend,
        recruitmentDifficulty=output.recruitmentDifficulty,
        timeToHire=output.timeToHire,
        supplyGap=output.supplyGap,
        risks=output.risks,
        actions=output.actions,
    )
