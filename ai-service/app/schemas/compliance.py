"""内容合规识别（AI-CRC）请求模型占位。"""

from pydantic import Field

from app.schemas.common import ApiRequest


class ComplianceCheckRequest(ApiRequest):
    """AI-CRC-01 内容合规识别输入占位（M1 定稿）。

    输入（预期）：内容类型（职位 / 企业）+ 待检测文本（职位描述、企业介绍等）。
    输出（M1 实现）：风险等级、命中项（违禁词、虚假高薪、歧视性表述等）与处置建议，
    支撑管理端内容风控（ADM-CRC-04）。
    """

    contentType: str | None = Field(default=None, description="内容类型：JOB（职位）/ COMPANY（企业）")
    content: str | None = Field(default=None, description="待检测文本（职位描述 / 企业介绍等）")
    targetId: str | None = Field(default=None, description="关联业务 id（职位 id / 企业 id）")
