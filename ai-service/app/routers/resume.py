"""简历解析（AI-PRS-01）与简历诊断（AI-PRS-02）路由。"""

from fastapi import APIRouter, File, Form, UploadFile

from app.core.errors import AIError
from app.core.uploads import UploadTooLargeError, read_upload_limited
from app.schemas.common import DEFAULT_ERROR_RESPONSES
from app.schemas.resume import (
    ResumeDiagnoseRequest,
    ResumeDiagnoseResponse,
    ResumeParseResponse,
)
from app.services import capabilities
from app.services.resume_parser import (
    MAX_UPLOAD_BYTES,
    ResumeTextExtractionError,
    extract_resume_text,
)

router = APIRouter(prefix="/api/ai/resume", tags=["简历解析 AI-PRS"])


@router.post(
    "/parse",
    response_model=ResumeParseResponse,
    responses=DEFAULT_ERROR_RESPONSES,
    summary="附件简历解析（AI-PRS-01）",
)
async def parse_resume(
    file: UploadFile = File(description="简历附件（multipart 字段名 file；支持 PDF / DOCX，≤10MB）"),
    traceId: str | None = Form(default=None, description="链路追踪 ID（可选）"),
) -> ResumeParseResponse:
    """AI-PRS-01 附件简历解析（pypdf / python-docx 抽文本 → DeepSeek 结构化抽取）。

    输入：multipart ``file``（PDF / DOCX；旧版 ``.doc`` 不支持 → 422 ``RESUME_PARSE_FAILED``）。

    处理：① 校验大小（≤10MB）与扩展名；② 抽取纯文本（空文本 / 扫描件 / 损坏文件 → 422
    ``RESUME_PARSE_FAILED``）；③ LLM 抽取结构化字段（非简历内容 → 422 ``RESUME_PARSE_FAILED``）。

    输出：``{parsed: {basic:{name,phone,email,gender,birthday}, intent:{expectedCity,expectedCategory,
    expectedSalaryMin,expectedSalaryMax,workType}, educations[], experiences[], projects[],
    skills[], selfEvaluation}}``；LLM 未提供的字段置 null / 空数组，不编造个人事实。
    提示词版本 ``AI-PRS-01:v1``。
    """
    # 先按声明大小拦截，再分块读取并在超限时立即中止（避免超大附件一次性读入内存）
    try:
        data = await read_upload_limited(file, MAX_UPLOAD_BYTES)
    except UploadTooLargeError as exc:
        raise AIError(
            code="RESUME_PARSE_FAILED",
            message="简历附件大小超出限制（最大 10MB）",
            requirement="AI-PRS-01",
            status_code=422,
            trace_id=traceId,
        ) from exc
    try:
        text = extract_resume_text(file.filename, data)
    except ResumeTextExtractionError as exc:
        raise AIError(
            code="RESUME_PARSE_FAILED",
            message=str(exc),
            requirement="AI-PRS-01",
            status_code=422,
            trace_id=traceId,
        ) from exc
    return await capabilities.parse_resume_text(text, trace_id=traceId)


@router.post(
    "/diagnose",
    response_model=ResumeDiagnoseResponse,
    responses=DEFAULT_ERROR_RESPONSES,
    summary="简历诊断（AI-PRS-02）",
)
async def diagnose_resume(payload: ResumeDiagnoseRequest) -> ResumeDiagnoseResponse:
    """AI-PRS-02 简历诊断（真实调用 DeepSeek）。

    输入（见 ResumeDiagnoseRequest）：``{resume: <在线简历 JSON>}``（结构见 docs/M1_CONTRACTS.md §5）。

    输出：``{completenessScore, issues:[{severity,field,message}], suggestions:[{field,suggestion}],
    matchAdvice, summary}``；不给出添加性别、年龄、婚育、照片等敏感信息的建议（NFR-10）。
    提示词版本 ``AI-PRS-02:v1``。
    """
    return await capabilities.diagnose_resume(payload)
