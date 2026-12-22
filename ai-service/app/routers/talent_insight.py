"""人才盘点洞察与员工发展建议 AI 路由（AI-INV-01 / AI-DVP-01，内部接口，必须校验 X-Internal-Token）。

端点（裸 JSON 返回，不包 Result）：
- ``POST /api/ai/talent-insight/inventory``：盘点三分类洞察（inventory_insight_graph）
- ``POST /api/ai/talent-insight/development``：员工发展建议草稿（dev_plan_graph）
"""

from __future__ import annotations

from typing import Any

from fastapi import APIRouter, Header

from app.core.internal_auth import INTERNAL_TOKEN_HEADER, internal_guard, verify_internal_token
from app.schemas.common import DEFAULT_ERROR_RESPONSES
from app.schemas.talent_insight import DevelopmentInsightRequest, InventoryInsightRequest
from app.services import talent_insight as talent_insight_service

router = APIRouter(prefix="/api/ai/talent-insight", tags=["人才洞察与发展 AI-INV/AI-DVP"])


@router.post("/inventory", responses=DEFAULT_ERROR_RESPONSES, summary="盘点三分类洞察（AI-INV-01）", dependencies=[internal_guard("AI-INV-01")])
async def inventory_insight(
    payload: InventoryInsightRequest,
    x_internal_token: str | None = Header(default=None, alias=INTERNAL_TOKEN_HEADER),
) -> dict[str, Any]:
    verify_internal_token(x_internal_token, "AI-INV-01")
    return await talent_insight_service.generate_inventory_insight(payload)


@router.post("/development", responses=DEFAULT_ERROR_RESPONSES, summary="员工发展建议草稿（AI-DVP-01）", dependencies=[internal_guard("AI-DVP-01")])
async def development_insight(
    payload: DevelopmentInsightRequest,
    x_internal_token: str | None = Header(default=None, alias=INTERNAL_TOKEN_HEADER),
) -> dict[str, Any]:
    verify_internal_token(x_internal_token, "AI-DVP-01")
    return await talent_insight_service.generate_development_plan(payload)
