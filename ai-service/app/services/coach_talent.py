"""识人模拟对练 AI 服务编排（AI-CCH-01 / AI-CCH-02）。

- ``run_coach_turn``：驱动 ``coach_turn_graph``（LangGraph 编译缓存 + 条件边修复/拒绝），
  返回契约 §6.1 裸 JSON（含 ``tokenUsage`` 估算值，绝不缺字段）；
- ``run_coach_eval``：驱动 ``coach_eval_graph``（证据守卫 + 一次修复 + Decimal 确定性算分），
  返回契约 §6.2 外层**平铺** JSON（不嵌套 ``report``）；
- LLM 统一经 ``get_llm_client().chat_json`` 结构化调用，``LLMError`` 由 ``to_ai_error`` 映射为统一 ``AIError``。
"""

from __future__ import annotations

import logging
from typing import Any

from app.core.config import get_settings
from app.core.errors import AIError, LLMError, to_ai_error
from app.graphs.coach_eval_graph import get_coach_eval_graph
from app.graphs.coach_turn_graph import get_coach_turn_graph
from app.schemas.coach_talent import (
    CoachEvalRequest,
    CoachTokenUsage,
    CoachTurnGuardReport,
    CoachTurnRequest,
    CoachTurnResponse,
)
from app.services.llm import get_llm_client

logger = logging.getLogger("ai_service.coach_talent")

TURN_REQUIREMENT = "AI-CCH-01"
EVAL_REQUIREMENT = "AI-CCH-02"
TURN_PROMPT_VERSION = "AI-CCH-01:v1"
EVAL_PROMPT_VERSION = "AI-CCH-02:v1"


async def _call_structured(
    *,
    messages: list[dict[str, str]],
    response_schema: type[Any],
    requirement: str,
    prompt_version: str,
    trace_id: str | None,
    temperature: float,
    max_tokens: int,
) -> dict[str, Any]:
    """调用 DeepSeek ``chat_json`` 结构化输出；``LLMError`` 统一映射为 ``AIError``。"""
    client = get_llm_client()
    try:
        return await client.chat_json(
            messages,
            response_schema=response_schema,
            trace_id=trace_id,
            requirement=requirement,
            prompt_version=prompt_version,
            temperature=temperature,
            max_tokens=max_tokens,
        )
    except LLMError as exc:
        raise to_ai_error(exc, requirement=requirement, trace_id=trace_id) from exc


def _model_name() -> str:
    try:
        name = getattr(get_llm_client(), "chat_model", None)
        if isinstance(name, str) and name.strip():
            return name
    except Exception:  # noqa: BLE001 - 模型名兜底不影响主流程
        pass
    return get_settings().deepseek_chat_model


async def run_coach_turn(payload: CoachTurnRequest) -> dict[str, Any]:
    """AI-CCH-01：执行 ``coach_turn_graph``，返回候选人单轮回答裸 JSON。"""
    graph = get_coach_turn_graph()
    initial_state: dict[str, Any] = {
        "payload": payload.model_dump(),
        "retryCount": 0,
        "promptChars": 0,
        "completionChars": 0,
        "visitedNodes": [],
    }
    try:
        final = await graph.ainvoke(initial_state)
    except AIError:
        raise
    except LLMError as exc:
        raise to_ai_error(exc, requirement=TURN_REQUIREMENT, trace_id=payload.traceId) from exc

    answer_text = str(final.get("answerText") or "")
    candidate_question = final.get("candidateQuestion")
    prompt_chars = int(final.get("promptChars") or 0)
    completion_chars = int(final.get("completionChars") or 0)
    # chat_json 只返回校验后的 dict 不携带 usage：按契约允许给确定性估算值（约 2 字符/token）
    prompt_tokens = max(1, prompt_chars // 2) if prompt_chars > 0 else max(1, len(answer_text) // 2)
    completion_tokens = (
        max(1, completion_chars // 2)
        if completion_chars > 0
        else max(1, (len(answer_text) + len(candidate_question or "")) // 2)
    )
    retrieval_mode = (payload.retrievalModeHint or "").strip() or "VECTOR"

    response = CoachTurnResponse(
        answerText=answer_text,
        candidateQuestion=candidate_question if isinstance(candidate_question, str) else None,
        usedFactKeys=list(final.get("usedFactKeys") or []),
        intentTags=list(final.get("intentTags") or []),
        retrievalMode=retrieval_mode,
        guardReport=CoachTurnGuardReport(
            totalItems=int(final.get("totalItems") or 0),
            droppedItems=int(final.get("droppedItems") or 0),
            retryCount=int(final.get("retryCount") or 0),
            warnings=[str(w) for w in (final.get("warnings") or [])],
            visitedNodes=[str(n) for n in (final.get("visitedNodes") or [])],
        ),
        model=_model_name(),
        promptVersion=TURN_PROMPT_VERSION,
        tokenUsage=CoachTokenUsage(
            promptTokens=prompt_tokens,
            completionTokens=completion_tokens,
            totalTokens=prompt_tokens + completion_tokens,
        ),
    )
    logger.info(
        "coach_turn_done requirement=%s traceId=%s retryCount=%s usedFacts=%d",
        TURN_REQUIREMENT,
        payload.traceId or "-",
        response.guardReport.retryCount,
        len(response.usedFactKeys),
    )
    return response.model_dump()


async def run_coach_eval(payload: CoachEvalRequest) -> dict[str, Any]:
    """AI-CCH-02：执行 ``coach_eval_graph``，返回外层平铺评估报告裸 JSON（不嵌套 ``report``）。"""
    graph = get_coach_eval_graph()
    initial_state: dict[str, Any] = {
        "payload": payload.model_dump(),
        "retryCount": 0,
        "visitedNodes": [],
    }
    try:
        final = await graph.ainvoke(initial_state)
    except AIError:
        raise
    except LLMError as exc:
        raise to_ai_error(exc, requirement=EVAL_REQUIREMENT, trace_id=payload.traceId) from exc

    return {
        "overallScore": float(final.get("overallScore") or 0.0),
        "dimensionScores": list(final.get("dimensionScores") or []),
        "checkpoints": list(final.get("checkpoints") or []),
        "missedCheckpoints": list(final.get("missedCheckpoints") or []),
        "strengths": [str(s) for s in (final.get("strengths") or [])],
        "improvementSuggestions": list(final.get("improvementSuggestions") or []),
        "attractionFeedback": final.get("attractionFeedback")
        or {"summary": "", "answeredConcerns": [], "unansweredConcerns": []},
        "summary": str(final.get("summary") or ""),
        "guardReport": {
            "totalItems": int(final.get("totalItems") or 0),
            "droppedItems": int(final.get("droppedItems") or 0),
            "retryCount": int(final.get("retryCount") or 0),
            "warnings": [str(w) for w in (final.get("warnings") or [])],
            "visitedNodes": [str(n) for n in (final.get("visitedNodes") or [])],
        },
        "model": _model_name(),
        "promptVersion": EVAL_PROMPT_VERSION,
    }


# 语义化别名（便于直接 await 调用）
coach_turn = run_coach_turn
coach_eval = run_coach_eval
