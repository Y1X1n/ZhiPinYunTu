"""职位匹配路由（AI-MTC）：向量化入库（占位）、匹配评估（M1）、推荐（占位）。"""

from fastapi import APIRouter, status
from fastapi.responses import JSONResponse

from app.core.errors import not_implemented
from app.schemas.common import DEFAULT_ERROR_RESPONSES, NotImplementedResponse
from app.schemas.matching import (
    MatchingEmbedRequest,
    MatchingEvaluateRequest,
    MatchingEvaluateResponse,
    MatchingRecommendRequest,
)
from app.services import capabilities

router = APIRouter(prefix="/api/ai/matching", tags=["职位匹配 AI-MTC"])


@router.post(
    "/embed",
    status_code=status.HTTP_501_NOT_IMPLEMENTED,
    response_model=NotImplementedResponse,
    summary="简历 / 岗位画像 Embedding 写入 Milvus（AI-MTC-01）",
    response_description="M1 占位：DeepSeek 无 embedding 接口（PRD D19），向量召回延期",
)
async def embed_matching_vectors(payload: MatchingEmbedRequest | None = None) -> JSONResponse:
    """AI-MTC-01 职位匹配（向量检索 · Embedding 入库）——M1 保持 501 占位。

    DeepSeek 无 embedding 接口（PRD D19）：M1 推荐采用 ES 检索 + 简历意向 / 技能规则实现；
    Milvus 向量化入库待引入 embedding 能力后启用。当前固定返回 HTTP 501（不返回编造结果）。
    """
    return not_implemented(requirement="AI-MTC-01", message="受限于 embedding 能力（PRD D19），后续里程碑实现")


@router.post(
    "/evaluate",
    response_model=MatchingEvaluateResponse,
    responses=DEFAULT_ERROR_RESPONSES,
    summary="匹配评估（AI-MTC-02）",
)
async def evaluate_matching(payload: MatchingEvaluateRequest) -> MatchingEvaluateResponse:
    """AI-MTC-02 职位匹配评估（真实调用 DeepSeek + 服务端加权总分）。

    输入（见 MatchingEvaluateRequest）：``{applicationId?, job:{title, description?, profile?, city?,
    category?, workType?, experience?, education?, salaryMin?, salaryMax?}, resume: object}``。

    输出：``{score, dimensions:{skill, experience, education, salary, city}, reason}``；
    总分由服务端按契约权重（技能 40%、经验 25%、学历 10%、薪资 15%、城市 10%）加权四舍五入，
    LLM 只输出各维度分与理由；缺信息维度统一取中性 60 并在 reason 说明；评估不接收性别、年龄、
    婚育、民族等歧视性字段（NFR-10）。提示词版本 ``AI-MTC-02:v1``。
    """
    return await capabilities.evaluate_matching(payload)


@router.post(
    "/recommend",
    status_code=status.HTTP_501_NOT_IMPLEMENTED,
    response_model=NotImplementedResponse,
    summary="职位 / 候选人推荐（AI-MTC-03）",
    response_description="M1 占位：求职者侧推荐由 job-service 以 ES + 意向规则实现（PRD D19）",
)
async def recommend_matching(payload: MatchingRecommendRequest | None = None) -> JSONResponse:
    """AI-MTC-03 职位匹配（推荐）——M1 保持 501 占位。

    M1 求职者侧职位推荐由 job-service 直接采用 ES 检索 + 简历意向 / 技能规则实现（PRD D19）；
    Milvus 向量召回与重排待 embedding 能力后在本接口启用。当前固定返回 HTTP 501（不返回编造的推荐列表）。
    """
    return not_implemented(requirement="AI-MTC-03", message="受限于 embedding 能力（PRD D19），后续里程碑实现")
