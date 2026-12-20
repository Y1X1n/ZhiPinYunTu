"""职位描述与画像生成路由（AI-JOB-01）。"""

from fastapi import APIRouter

from app.schemas.common import DEFAULT_ERROR_RESPONSES
from app.schemas.job import JobGenerateRequest, JobGenerateResponse
from app.services import capabilities

router = APIRouter(prefix="/api/ai/job", tags=["职位生成 AI-JOB"])


@router.post(
    "/generate",
    response_model=JobGenerateResponse,
    responses=DEFAULT_ERROR_RESPONSES,
    summary="职位描述与画像生成（AI-JOB-01）",
)
async def generate_job(payload: JobGenerateRequest) -> JobGenerateResponse:
    """AI-JOB-01 职位描述与画像生成（真实调用 DeepSeek）。

    输入（见 JobGenerateRequest）：``{title, category?, city?, workType?, salaryMin?, salaryMax?,
    experience?, education?, headcount?, companyName?, companyIndustry?}``。

    输出：``{description, profile:{skills[], dimensions[{name,weight,requirement}], summary}}``；
    ``profile.dimensions[].weight`` 为 0-1 权重（自动归一化）。提示词版本 ``AI-JOB-01:v1``。
    失败：超时 504 ``AI_TIMEOUT``、上游失败 502 ``AI_UPSTREAM_ERROR``、输出校验失败 502
    ``AI_INVALID_OUTPUT``、参数校验失败 422 ``VALIDATION_ERROR``。
    """
    return await capabilities.generate_job(payload)
