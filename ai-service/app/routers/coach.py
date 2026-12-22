"""识人模拟对练 AI 路由（AI-CCH-01 / AI-CCH-02，内部接口，必须校验 X-Internal-Token）。

端点：
- ``POST /api/ai/coach/turn``：AI 候选人单轮动态应答（LangGraph ``coach_turn_graph``）
- ``POST /api/ai/coach/evaluate``：对练报告评估（LangGraph ``coach_eval_graph``，锚点判级 + 逐字证据守卫 + 确定性加权）

约定（契约 §6）：
- 端点函数体首行执行 ``verify_internal_token``，失败 403 ``FORBIDDEN``；
- 鉴权先于请求体校验（手动 ``model_validate``，校验失败 422 ``VALIDATION_ERROR`` 且 requirement 归属本接口）；
- 成功返回裸 JSON dict（不包 ``Result``，不剔除 ``candidateQuestion=None``）。
"""

from __future__ import annotations

from typing import Any

from fastapi import APIRouter, Body, Header
from pydantic import BaseModel, ValidationError

from app.core.errors import AIError
from app.core.internal_auth import INTERNAL_TOKEN_HEADER, internal_guard, verify_internal_token
from app.schemas.common import DEFAULT_ERROR_RESPONSES
from app.schemas.coach_talent import CoachEvalRequest, CoachTurnRequest
from app.services.coach_talent import run_coach_eval, run_coach_turn

router = APIRouter(prefix="/api/ai/coach", tags=["识人模拟对练 AI-CCH"])


def _parse_request(raw: Any, schema: type[BaseModel], requirement: str, trace_id: str | None = None) -> Any:
    """请求体 Pydantic 校验：失败抛 HTTP 422 ``VALIDATION_ERROR``（requirement 为本端点编号）。"""
    try:
        return schema.model_validate(raw if raw is not None else {})
    except ValidationError as exc:
        errors = exc.errors()
        first = errors[0] if errors else {}
        location = ".".join(
            str(part) for part in first.get("loc", ()) if part not in ("body",)
        )
        detail = str(first.get("msg", "参数不合法"))
        message = f"请求参数校验失败：{location + ' ' if location else ''}{detail}"[:300]
        tid = trace_id
        if tid is None and isinstance(raw, dict) and isinstance(raw.get("traceId"), str):
            tid = raw["traceId"]
        raise AIError(
            code="VALIDATION_ERROR",
            message=message,
            requirement=requirement,
            status_code=422,
            trace_id=tid,
        ) from None


@router.post(
    "/turn",
    responses=DEFAULT_ERROR_RESPONSES,
    summary="AI 候选人单轮动态应答（AI-CCH-01）",
    dependencies=[internal_guard("AI-CCH-01")],
)
async def create_coach_turn(
    raw: Any = Body(default=None),
    x_internal_token: str | None = Header(default=None, alias=INTERNAL_TOKEN_HEADER),
) -> dict[str, Any]:
    """AI-CCH-01 候选人单轮应答：只使用公开事实与已解锁层，经 ``coach_turn_graph`` 事实边界守卫。"""
    verify_internal_token(x_internal_token, "AI-CCH-01")
    payload: CoachTurnRequest = _parse_request(raw, CoachTurnRequest, "AI-CCH-01")
    return await run_coach_turn(payload)


@router.post(
    "/evaluate",
    responses=DEFAULT_ERROR_RESPONSES,
    summary="对练报告评估（AI-CCH-02）",
    dependencies=[internal_guard("AI-CCH-02")],
)
async def evaluate_coach_session(
    raw: Any = Body(default=None),
    x_internal_token: str | None = Header(default=None, alias=INTERNAL_TOKEN_HEADER),
) -> dict[str, Any]:
    """AI-CCH-02 对练报告评估：经 ``coach_eval_graph`` 逐字证据守卫与确定性算分，外层平铺返回。"""
    verify_internal_token(x_internal_token, "AI-CCH-02")
    payload: CoachEvalRequest = _parse_request(raw, CoachEvalRequest, "AI-CCH-02")
    return await run_coach_eval(payload)
