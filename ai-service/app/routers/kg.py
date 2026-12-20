"""知识图谱路由（AI-KG）：技能图谱构建与关系召回（Neo4j，P1）。"""

from fastapi import APIRouter, status
from fastapi.responses import JSONResponse

from app.core.errors import not_implemented
from app.schemas.common import NotImplementedResponse
from app.schemas.kg import KgBuildRequest, KgRecallRequest

router = APIRouter(prefix="/api/ai/kg", tags=["知识图谱 AI-KG"])


@router.post(
    "/build",
    status_code=status.HTTP_501_NOT_IMPLEMENTED,
    response_model=NotImplementedResponse,
    summary="技能图谱构建（AI-KG-01）",
    response_description="M0 骨架占位：能力待实现（HTTP 501）",
)
async def build_skill_graph(payload: KgBuildRequest | None = None) -> JSONResponse:
    """AI-KG-01 知识图谱（技能图谱构建，Neo4j）。

    输入（见 KgBuildRequest）：来源类型（岗位画像 / 简历）、待抽取技能实体的内容或业务 id 列表、
    是否全量重建。
    输出（M3 实现，P1）：从岗位画像与简历抽取技能实体并归一 / 同义合并，建立技能共现与关联关系
    写入 Neo4j（节点 Candidate / Job / Skill / Company，关系 HAS_SKILL / REQUIRES_SKILL /
    RELATED_TO / POSTS）；支持增量更新与全量重建（DEV_STANDARDS §6.4）。
    当前 M0 骨架未实现，固定返回 HTTP 501（不返回编造结果）。
    """
    return not_implemented(requirement="AI-KG-01", message="M3 待实现（P1）")


@router.post(
    "/recall",
    status_code=status.HTTP_501_NOT_IMPLEMENTED,
    response_model=NotImplementedResponse,
    summary="图谱关系召回（AI-KG-02）",
    response_description="M0 骨架占位：能力待实现（HTTP 501）",
)
async def recall_from_graph(payload: KgRecallRequest | None = None) -> JSONResponse:
    """AI-KG-02 知识图谱（关系召回）。

    输入（见 KgRecallRequest）：技能列表（用于图谱扩展）、目标业务 id（候选人 / 职位）、Top-K 数量。
    输出（M3 实现，P1）：基于 Neo4j 图谱查询做技能扩展与相似候选人 / 职位关系召回，
    与 Milvus 向量召回、ES 检索融合用于推荐，并为匹配理由提供图谱解释。
    当前 M0 骨架未实现，固定返回 HTTP 501（不返回编造结果）。
    """
    return not_implemented(requirement="AI-KG-02", message="M3 待实现（P1）")
