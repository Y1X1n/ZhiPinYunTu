"""招聘分析路由（AI-ANL）：基于平台 / 企业统计数据的分析洞察与趋势预测（真实调用 DeepSeek）。"""

from fastapi import APIRouter

from app.schemas.analysis import (
    AnalysisForecastRequest,
    AnalysisForecastResponse,
    AnalysisInsightRequest,
    AnalysisInsightResponse,
)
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


@router.post(
    "/forecast",
    response_model=AnalysisForecastResponse,
    responses=DEFAULT_ERROR_RESPONSES,
    summary="招聘趋势预测（AI-ANL-02）",
)
async def analysis_forecast(payload: AnalysisForecastRequest) -> AnalysisForecastResponse:
    """AI-ANL-02 招聘趋势预测（真实调用 DeepSeek）。

    输入：``{scope:"HR"|"PLATFORM", stats: object(非空), horizonDays?: int(7-90，默认 30，越界钳制),
    traceId?}``；``scope`` 非法 / 缺失或 ``stats`` 非对象 / 空对象 → HTTP 422 ``VALIDATION_ERROR``。

    输出：``{summary, demandTrend{level,score,reasons}, recruitmentDifficulty{level,score,reasons},
    timeToHire{estimatedDays,rangeMin,rangeMax,basis}, supplyGap{ratio|null,conclusion}, risks, actions}``：
    - level：demandTrend ∈ RISING / STABLE / FALLING；recruitmentDifficulty ∈ LOW / MEDIUM / HIGH；
    - score：0-100 整数（服务端钳制取整）；reasons 2-4 条；risks / actions 2-5 条（超限截断、不足重试）；
    - timeToHire：服务端规范化 ``rangeMin ≥ 1``、``rangeMax ≥ rangeMin``、``estimatedDays`` 钳制在
      ``[rangeMin, rangeMax]`` 内；``supplyGap.ratio`` 可为 null（响应保留该字段）。

    只依据 stats 中的真实数字，结合 horizonDays 预测需求趋势、招聘难度、预计到岗周期与供需缺口；
    提示词版本 ``AI-ANL-02:v1``。模型 JSON 输出经 pydantic 校验，失败带纠错提示重试一次，仍失败 →
    502 ``AI_INVALID_OUTPUT``；超时 504 ``AI_TIMEOUT`` / 上游失败 502 ``AI_UPSTREAM_ERROR`` /
    未配置 503 ``AI_NOT_CONFIGURED``。
    """
    return await analysis_service.forecast(payload)
