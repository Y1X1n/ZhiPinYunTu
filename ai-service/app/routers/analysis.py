"""招聘分析路由（AI-ANL）：基于平台 / 企业统计数据的分析洞察（M3 真实调用 DeepSeek）。"""

from fastapi import APIRouter

from app.schemas.analysis import AnalysisInsightRequest, AnalysisInsightResponse
from app.schemas.common import DEFAULT_ERROR_RESPONSES
from app.services import analysis as analysis_service

router = APIRouter(prefix="/api/ai/analysis", tags=["招聘分析 AI-ANL"])


@router.post(
    "/insight",
    response_model=AnalysisInsightResponse,
    response_model_exclude_none=True,
    responses=DEFAULT_ERROR_RESPONSES,
    summary="招聘分析洞察（AI-ANL-01）",
)
async def analysis_insight(payload: AnalysisInsightRequest) -> AnalysisInsightResponse:
    """AI-ANL-01 招聘分析洞察（真实调用 DeepSeek）。

    输入：``{scope:"HR"|"PLATFORM", stats: object}``；``scope`` 非法 / 缺失或 ``stats`` 非对象 / 空对象
    → HTTP 422 ``VALIDATION_ERROR``（requirement ``AI-ANL-01``）。

    输出：``{summary, highlights:[2-5], suggestions:[2-5]}``；中文、简洁可执行，只依据 stats 中的
    真实数字（及其直接计算的比例），不得编造 stats 中没有的指标；HR 视角聚焦招聘漏斗
    （投递→面试→Offer→入职）、匹配分、职位状态与优化建议；PLATFORM 视角聚焦用户 / 企业 / 职位 /
    投递 / 中枢任务健康度。pydantic 校验：条目超限截断至 5 条，不足 2 条校验失败重试一次
    （仍失败 → 502 ``AI_INVALID_OUTPUT``）。提示词版本 ``AI-ANL-01:v1``。
    """
    return await analysis_service.insight(payload)
