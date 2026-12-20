"""招聘分析路由（AI-ANL）：基于平台 / 企业统计数据的分析洞察。"""

from fastapi import APIRouter, status
from fastapi.responses import JSONResponse

from app.core.errors import not_implemented
from app.schemas.analysis import AnalysisInsightRequest
from app.schemas.common import NotImplementedResponse

router = APIRouter(prefix="/api/ai/analysis", tags=["招聘分析 AI-ANL"])


@router.post(
    "/insight",
    status_code=status.HTTP_501_NOT_IMPLEMENTED,
    response_model=NotImplementedResponse,
    summary="招聘分析洞察（AI-ANL-01）",
    response_description="M0 骨架占位：能力待实现（HTTP 501）",
)
async def analysis_insight(payload: AnalysisInsightRequest | None = None) -> JSONResponse:
    """AI-ANL-01 招聘分析（分析洞察）。

    输入（见 AnalysisInsightRequest）：分析范围（平台 / 企业）+ 平台或企业统计数据
    （指标、趋势、漏斗数据）。
    输出（M3 实现，P1）：趋势解读、漏斗瓶颈与优化建议。
    当前 M0 骨架未实现，固定返回 HTTP 501（不返回编造的洞察结论）。
    """
    return not_implemented(requirement="AI-ANL-01", message="M3 待实现（P1）")
