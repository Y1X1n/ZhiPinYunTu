"""内容合规识别路由（AI-CRC）：职位 / 企业内容违规风险识别。"""

from fastapi import APIRouter, status
from fastapi.responses import JSONResponse

from app.core.errors import not_implemented
from app.schemas.common import NotImplementedResponse
from app.schemas.compliance import ComplianceCheckRequest

router = APIRouter(prefix="/api/ai/compliance", tags=["内容合规识别 AI-CRC"])


@router.post(
    "/check",
    status_code=status.HTTP_501_NOT_IMPLEMENTED,
    response_model=NotImplementedResponse,
    summary="内容合规识别（AI-CRC-01）",
    response_description="M0 骨架占位：能力待实现（HTTP 501）",
)
async def check_compliance(payload: ComplianceCheckRequest | None = None) -> JSONResponse:
    """AI-CRC-01 内容合规识别。

    输入（见 ComplianceCheckRequest）：内容类型（职位 / 企业）+ 待检测文本。
    输出（M1 实现）：违规风险等级与命中项（违禁词、虚假高薪、歧视性表述等），
    支撑管理端内容风控（ADM-CRC-04）。
    当前 M0 骨架未实现，固定返回 HTTP 501（不返回编造的风险等级）。
    """
    return not_implemented(requirement="AI-CRC-01", message="M1 待实现")
