"""AI 面试助手路由（AI-INT）：出题、追问、作答评分与评估报告。"""

from fastapi import APIRouter, status
from fastapi.responses import JSONResponse

from app.core.errors import not_implemented
from app.schemas.common import NotImplementedResponse
from app.schemas.interview import (
    InterviewFollowupRequest,
    InterviewQuestionsRequest,
    InterviewReportRequest,
    InterviewScoreRequest,
)

router = APIRouter(prefix="/api/ai/interview", tags=["AI 面试助手 AI-INT"])


@router.post(
    "/questions",
    status_code=status.HTTP_501_NOT_IMPLEMENTED,
    response_model=NotImplementedResponse,
    summary="面试出题（AI-INT-01）",
    response_description="M0 骨架占位：能力待实现（HTTP 501）",
)
async def generate_questions(payload: InterviewQuestionsRequest | None = None) -> JSONResponse:
    """AI-INT-01 面试助手（面试出题）。

    输入（见 InterviewQuestionsRequest）：岗位画像 + 简历 + 考察重点；题量默认 5 题、可配置。
    输出（M2 实现）：面试题序列（题干、考察维度、难度分布），结构化 JSON。
    当前 M0 骨架未实现，固定返回 HTTP 501（不返回编造的题目）。
    """
    return not_implemented(requirement="AI-INT-01", message="M2 待实现")


@router.post(
    "/followup",
    status_code=status.HTTP_501_NOT_IMPLEMENTED,
    response_model=NotImplementedResponse,
    summary="面试追问（AI-INT-02）",
    response_description="M0 骨架占位：能力待实现（HTTP 501）",
)
async def decide_followup(payload: InterviewFollowupRequest | None = None) -> JSONResponse:
    """AI-INT-02 面试助手（追问）。

    输入（见 InterviewFollowupRequest）：当前题目 + 候选人作答 + 历史问答；
    每题追问次数上限可配置（默认 1–2 次）。
    输出（M2 实现）：决定追问或进入下一题（含追问内容）。
    当前 M0 骨架未实现，固定返回 HTTP 501（不返回编造的追问）。
    """
    return not_implemented(requirement="AI-INT-02", message="M2 待实现")


@router.post(
    "/score",
    status_code=status.HTTP_501_NOT_IMPLEMENTED,
    response_model=NotImplementedResponse,
    summary="作答评分（AI-INT-03）",
    response_description="M0 骨架占位：能力待实现（HTTP 501）",
)
async def score_answer(payload: InterviewScoreRequest | None = None) -> JSONResponse:
    """AI-INT-03 面试助手（作答评分）。

    输入（见 InterviewScoreRequest）：题目 + 候选人作答。
    输出（M2 实现）：维度分、要点覆盖情况、评语，结构化 JSON。
    当前 M0 骨架未实现，固定返回 HTTP 501（不返回编造的评分）。
    """
    return not_implemented(requirement="AI-INT-03", message="M2 待实现")


@router.post(
    "/report",
    status_code=status.HTTP_501_NOT_IMPLEMENTED,
    response_model=NotImplementedResponse,
    summary="面试评估报告（AI-INT-04）",
    response_description="M0 骨架占位：能力待实现（HTTP 501）",
)
async def generate_report(payload: InterviewReportRequest | None = None) -> JSONResponse:
    """AI-INT-04 面试助手（评估报告）。

    输入（见 InterviewReportRequest）：面试会话 id、逐题评分与完整问答记录。
    输出（M2 实现）：综合评分、维度评分、优势 / 风险、录用建议与完整问答记录。
    当前 M0 骨架未实现，固定返回 HTTP 501（不返回编造的报告）。
    """
    return not_implemented(requirement="AI-INT-04", message="M2 待实现")
