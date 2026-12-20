"""内容合规识别路由（AI-CRC）：职位 / 企业内容违规风险识别。"""

from fastapi import APIRouter

from app.schemas.common import DEFAULT_ERROR_RESPONSES
from app.schemas.compliance import ComplianceCheckRequest, ComplianceCheckResponse
from app.services import capabilities

router = APIRouter(prefix="/api/ai/compliance", tags=["内容合规识别 AI-CRC"])


@router.post(
    "/check",
    response_model=ComplianceCheckResponse,
    responses=DEFAULT_ERROR_RESPONSES,
    summary="内容合规识别（AI-CRC-01）",
)
async def check_compliance(payload: ComplianceCheckRequest) -> ComplianceCheckResponse:
    """AI-CRC-01 内容合规识别（真实调用 DeepSeek）。

    输入（见 ComplianceCheckRequest）：``{title, description, companyName?}``。

    输出：``{riskLevel: "LOW"|"MEDIUM"|"HIGH", hitItems: [{category, keyword, reason}], summary}``；
    识别违禁词、虚假高薪、歧视性表述、传销 / 刷单、违规收费等风险，无命中时 ``riskLevel=LOW`` 且
    ``hitItems=[]``。提示词版本 ``AI-CRC-01:v1``。
    """
    return await capabilities.check_compliance(payload)
