"""职位匹配路由（AI-MTC）：向量化入库、匹配评估与推荐。"""

from fastapi import APIRouter, status
from fastapi.responses import JSONResponse

from app.core.errors import not_implemented
from app.schemas.common import NotImplementedResponse
from app.schemas.matching import (
    MatchingEmbedRequest,
    MatchingEvaluateRequest,
    MatchingRecommendRequest,
)

router = APIRouter(prefix="/api/ai/matching", tags=["职位匹配 AI-MTC"])


@router.post(
    "/embed",
    status_code=status.HTTP_501_NOT_IMPLEMENTED,
    response_model=NotImplementedResponse,
    summary="简历 / 岗位画像 Embedding 写入 Milvus（AI-MTC-01）",
    response_description="M0 骨架占位：能力待实现（HTTP 501）",
)
async def embed_matching_vectors(payload: MatchingEmbedRequest | None = None) -> JSONResponse:
    """AI-MTC-01 职位匹配（向量检索 · Embedding 入库）。

    输入（见 MatchingEmbedRequest）：业务类型（简历 / 岗位画像）、业务 id、待向量化内容与标量过滤字段
    （状态、城市、职位类别等）。
    输出（M1 实现）：写入 Milvus 集合 ``vec_resume`` / ``vec_job_profile`` 的结果
    （业务 id、Embedding 模型与版本、标量过滤字段、updatedAt），供推荐与匹配召回。
    当前 M0 骨架未实现，固定返回 HTTP 501（不返回编造结果）。
    """
    return not_implemented(requirement="AI-MTC-01", message="M1 待实现")


@router.post(
    "/evaluate",
    status_code=status.HTTP_501_NOT_IMPLEMENTED,
    response_model=NotImplementedResponse,
    summary="匹配评估（AI-MTC-02）",
    response_description="M0 骨架占位：能力待实现（HTTP 501）",
)
async def evaluate_matching(payload: MatchingEvaluateRequest | None = None) -> JSONResponse:
    """AI-MTC-02 职位匹配（匹配评估）。

    输入（见 MatchingEvaluateRequest）：职位（JD 文本 + 岗位画像）+ 简历。
    输出（M1 实现）：匹配总分（0–100）+ 分维度分（技能、经验、学历、薪资、城市，PRD D7）+
    引用简历证据的推荐理由，结构化 JSON；评估维度不得包含性别、民族、婚育等歧视性因素（NFR-10）。
    当前 M0 骨架未实现，固定返回 HTTP 501（不返回编造的评分或理由）。
    """
    return not_implemented(requirement="AI-MTC-02", message="M1 待实现")


@router.post(
    "/recommend",
    status_code=status.HTTP_501_NOT_IMPLEMENTED,
    response_model=NotImplementedResponse,
    summary="职位 / 候选人推荐（AI-MTC-03）",
    response_description="M0 骨架占位：能力待实现（HTTP 501）",
)
async def recommend_matching(payload: MatchingRecommendRequest | None = None) -> JSONResponse:
    """AI-MTC-03 职位匹配（推荐）。

    输入（见 MatchingRecommendRequest）：推荐侧（求职者侧职位推荐 / HR 侧候选人推荐，HR 侧为 P1）、
    主体业务 id、Top-K 数量。
    输出（M1 实现）：Milvus 向量 Top-K 召回 + 规则过滤 + 重排后的推荐列表（含分数与理由）。
    当前 M0 骨架未实现，固定返回 HTTP 501（不返回编造的推荐列表）。
    """
    return not_implemented(requirement="AI-MTC-03", message="M1 待实现")
