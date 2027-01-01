"""AI 面试助手路由（AI-INT）：出题、追问、作答评分与评估报告（M2 真实调用 DeepSeek）。

鉴权：``/questions`` / ``/score`` / ``/report`` 为 Hub 内部调用（``X-Internal-Token`` 装饰器级校验，先于请求体校验）；
``/followup`` 由 application-service 调用，暂维持网关 JWT 口径。
"""

from fastapi import APIRouter

from app.core.internal_auth import internal_guard
from app.schemas.common import DEFAULT_ERROR_RESPONSES
from app.schemas.interview import (
    InterviewFollowupRequest,
    InterviewFollowupResponse,
    InterviewQuestionsRequest,
    InterviewQuestionsResponse,
    InterviewReportRequest,
    InterviewReportResponse,
    InterviewScoreRequest,
    InterviewScoreResponse,
)
from app.services import interview as interview_service

router = APIRouter(prefix="/api/ai/interview", tags=["AI 面试助手 AI-INT"])


@router.post(
    "/questions",
    response_model=InterviewQuestionsResponse,
    response_model_exclude_none=True,
    responses=DEFAULT_ERROR_RESPONSES,
    summary="面试出题（AI-INT-01）",
    dependencies=[internal_guard("AI-INT-01")],
)
async def generate_questions(payload: InterviewQuestionsRequest) -> InterviewQuestionsResponse:
    """AI-INT-01 面试出题（真实调用 DeepSeek）。

    鉴权：请求头 ``X-Internal-Token`` 须与服务端配置一致，否则 403 ``FORBIDDEN``。

    输入：``{job:{title, description?, profile?, city?, category?, experience?, education?},
    resume: object, focus?: string}``。

    输出：``{questions:[{index, text, dimension, difficulty?}]}``；题量 N 取 env
    ``INTERVIEW_QUESTION_COUNT``（3-8，默认 5）；``dimension ∈ {专业能力, 经验匹配, 沟通表达, 逻辑思维}``
    且每维度至少 1 题（N=3 时至少覆盖 3 个不同维度）；index 由服务端按顺序重排为 0..N-1；
    题目结合岗位画像与简历真实经历，不编造简历没有的经历，不询问性别 / 婚育 / 民族 / 宗教 / 健康等
    无关敏感信息。提示词版本 ``AI-INT-01:v1``。
    """
    return await interview_service.generate_questions(payload)


@router.post(
    "/followup",
    response_model=InterviewFollowupResponse,
    response_model_exclude_none=True,
    responses=DEFAULT_ERROR_RESPONSES,
    summary="面试追问决策（AI-INT-02）",
)
async def decide_followup(payload: InterviewFollowupRequest) -> InterviewFollowupResponse:
    """AI-INT-02 面试追问决策（真实调用 DeepSeek）。

    输入：``{question, answer, jobTitle?, history?:[{question, answer}]}``。

    输出：``{action:"FOLLOW_UP"|"NEXT", followupQuestion?, reason?}``；回答空泛 / 回避 / 有可疑细节
    时 FOLLOW_UP 并提出 1 个针对性追问（followupQuestion 必填非空，校验失败重试），回答充分时 NEXT。
    提示词版本 ``AI-INT-02:v1``。
    """
    return await interview_service.decide_followup(payload)


@router.post(
    "/score",
    response_model=InterviewScoreResponse,
    responses=DEFAULT_ERROR_RESPONSES,
    summary="作答评分（AI-INT-03）",
    dependencies=[internal_guard("AI-INT-03")],
)
async def score_answer(payload: InterviewScoreRequest) -> InterviewScoreResponse:
    """AI-INT-03 面试作答评分（真实调用 DeepSeek）。

    鉴权：请求头 ``X-Internal-Token`` 须与服务端配置一致，否则 403 ``FORBIDDEN``。

    输入：``{question:{index, text, dimension}, answer, followupQuestion?, followupAnswer?}``。

    输出：``{dimension, score, coveredPoints, comment}``；``dimension`` 默认回填 ``question.dimension``；
    ``score`` 为 0-100 整数（四舍五入并钳制）；未作答（主回答与追问回答均为空）时确定性返回 0 分。
    提示词版本 ``AI-INT-03:v1``。
    """
    return await interview_service.score_answer(payload)


@router.post(
    "/report",
    response_model=InterviewReportResponse,
    responses=DEFAULT_ERROR_RESPONSES,
    summary="面试评估报告（AI-INT-04）",
    dependencies=[internal_guard("AI-INT-04")],
)
async def generate_report(payload: InterviewReportRequest) -> InterviewReportResponse:
    """AI-INT-04 面试评估报告（真实调用 DeepSeek + Python 确定性汇总分）。

    鉴权：请求头 ``X-Internal-Token`` 须与服务端配置一致，否则 403 ``FORBIDDEN``。

    输入：``{jobTitle, candidateName?, items:[{index, question, dimension, answer, followupQuestion?,
    followupAnswer?, score:{dimension, score, comment}}]}``（items 至少 1 条）。

    输出：``{overallScore, dimensionScores:[{dimension, score}], strengths, risks, suggestion, summary}``；
    **overallScore（各题得分平均四舍五入）与 dimensionScores（按维度平均四舍五入）由 Python 计算**；
    strengths / risks / suggestion（HIRE / CONSIDER / NO_HIRE）/ summary 由 LLM 生成，枚举校验失败重试。
    提示词版本 ``AI-INT-04:v1``。
    """
    return await interview_service.generate_report(payload)
