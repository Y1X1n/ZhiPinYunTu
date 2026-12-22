"""人才知识向量底座 AI 路由（AI-KNB-01~03，内部接口，必须校验 X-Internal-Token）。

端点（裸 JSON 返回，不包 Result）：
- ``POST /api/ai/talent-kb/embed``：已发布知识条目 ONNX 向量化并写入 Milvus ``talent_kb_vec``
- ``POST /api/ai/talent-kb/remove``：按 itemIds 或 packageId 删除向量
- ``POST /api/ai/talent-kb/search``：向量检索（Milvus 不可用时返回 ``retrievalMode="DB_FALLBACK_NEEDED"``）
"""

from __future__ import annotations

from typing import Any

from fastapi import APIRouter, Header

from app.core.internal_auth import INTERNAL_TOKEN_HEADER, internal_guard, verify_internal_token
from app.schemas.common import DEFAULT_ERROR_RESPONSES
from app.schemas.talent_kb import TalentKbEmbedRequest, TalentKbRemoveRequest, TalentKbSearchRequest
from app.services import talent_kb as talent_kb_service

router = APIRouter(prefix="/api/ai/talent-kb", tags=["人才知识向量 AI-KNB"])


@router.post("/embed", responses=DEFAULT_ERROR_RESPONSES, summary="人才知识向量写入（AI-KNB-01）", dependencies=[internal_guard("AI-KNB-01")])
async def embed_talent_kb(
    payload: TalentKbEmbedRequest,
    x_internal_token: str | None = Header(default=None, alias=INTERNAL_TOKEN_HEADER),
) -> dict[str, Any]:
    verify_internal_token(x_internal_token, "AI-KNB-01")
    return await talent_kb_service.embed_kb_items(payload)


@router.post("/remove", responses=DEFAULT_ERROR_RESPONSES, summary="人才知识向量删除（AI-KNB-02）", dependencies=[internal_guard("AI-KNB-02")])
async def remove_talent_kb(
    payload: TalentKbRemoveRequest,
    x_internal_token: str | None = Header(default=None, alias=INTERNAL_TOKEN_HEADER),
) -> dict[str, Any]:
    verify_internal_token(x_internal_token, "AI-KNB-02")
    return await talent_kb_service.remove_kb_items(payload)


@router.post("/search", responses=DEFAULT_ERROR_RESPONSES, summary="人才知识向量检索（AI-KNB-03）", dependencies=[internal_guard("AI-KNB-03")])
async def search_talent_kb(
    payload: TalentKbSearchRequest,
    x_internal_token: str | None = Header(default=None, alias=INTERNAL_TOKEN_HEADER),
) -> dict[str, Any]:
    verify_internal_token(x_internal_token, "AI-KNB-03")
    return await talent_kb_service.search_kb(payload)
