"""简历解析路由（AI-PRS-01）。"""

from fastapi import APIRouter, status
from fastapi.responses import JSONResponse

from app.core.errors import not_implemented
from app.schemas.common import NotImplementedResponse
from app.schemas.resume import ResumeParseRequest

router = APIRouter(prefix="/api/ai/resume", tags=["简历解析 AI-PRS"])


@router.post(
    "/parse",
    status_code=status.HTTP_501_NOT_IMPLEMENTED,
    response_model=NotImplementedResponse,
    summary="附件简历解析（AI-PRS-01）",
    response_description="M0 骨架占位：能力待实现（HTTP 501）",
)
async def parse_resume(payload: ResumeParseRequest | None = None) -> JSONResponse:
    """AI-PRS-01 简历解析（NLP · 信息抽取）：附件（PDF / DOCX）→ 结构化简历字段。

    输入（见 ResumeParseRequest）：附件简历的对象存储引用（fileKey / fileUrl / fileType）与业务简历 id。
    输出（M1 实现）：基本信息 / 教育 / 工作 / 项目 / 技能等结构化字段 + 每字段置信度与原文定位；
    低置信度字段标注「待确认」。
    当前 M0 骨架未实现，固定返回 HTTP 501（不返回编造结果）。
    """
    return not_implemented(requirement="AI-PRS-01", message="M1 待实现")
