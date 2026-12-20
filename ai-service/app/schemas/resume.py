"""简历解析（AI-PRS-01）请求模型占位。"""

from pydantic import Field

from app.schemas.common import ApiRequest


class ResumeParseRequest(ApiRequest):
    """AI-PRS-01 简历解析输入占位（M1 定稿）。

    输入（预期）：附件简历（PDF / DOCX）的对象存储引用（fileKey / fileUrl / fileType）与业务简历 id。
    输出（M1 实现）：结构化简历字段（基本信息 / 教育 / 工作 / 项目 / 技能）+ 每字段置信度与原文定位；
    低置信度字段标注「待确认」。
    """

    resumeId: str | None = Field(default=None, description="业务简历 id")
    fileKey: str | None = Field(default=None, description="对象存储中的附件 key（PDF / DOCX）")
    fileUrl: str | None = Field(default=None, description="附件访问地址（签名 URL）")
    fileType: str | None = Field(default=None, description="附件类型：PDF / DOCX")
