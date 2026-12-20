"""内容合规识别（AI-CRC-01）请求 / 响应模型。"""

from __future__ import annotations

from typing import Any, Literal

from pydantic import BaseModel, Field, field_validator

from app.schemas.common import ApiRequest, NonEmptyStr

_RISK_LEVEL_ALIASES: dict[str, str] = {
    "LOW": "LOW",
    "低": "LOW",
    "低风险": "LOW",
    "SAFE": "LOW",
    "MEDIUM": "MEDIUM",
    "MID": "MEDIUM",
    "中": "MEDIUM",
    "中风险": "MEDIUM",
    "HIGH": "HIGH",
    "高": "HIGH",
    "高风险": "HIGH",
    "CRITICAL": "HIGH",
}


class ComplianceCheckRequest(ApiRequest):
    """AI-CRC-01 内容合规识别输入（M1_CONTRACTS §8）：``{title, description, companyName?}``。"""

    title: NonEmptyStr = Field(description="职位名称")
    description: NonEmptyStr = Field(description="职位描述正文")
    companyName: str | None = Field(default=None, description="企业名称（可选，用于上下文判断）")

    @field_validator("companyName", mode="before")
    @classmethod
    def _clean_company(cls, value: Any) -> str | None:
        if value is None:
            return None
        return str(value).strip() or None


class ComplianceHitItem(BaseModel):
    """违规命中项：类别 + 原文关键词 + 命中原因。"""

    category: str = Field(default="", description="命中类别：违禁词/虚假高薪/歧视性表述/传销刷单/违规收费/夸大承诺/其他")
    keyword: str = Field(default="", description="原文中出现的违规词或短语（原文摘录）")
    reason: str = Field(default="", description="命中原因")

    @field_validator("category", "keyword", "reason", mode="before")
    @classmethod
    def _clean_text(cls, value: Any) -> str:
        if value is None:
            return ""
        return str(value).strip()


class ComplianceCheckResponse(BaseModel):
    """AI-CRC-01 响应（同时用作 LLM 结构化输出校验模型）。

    ``riskLevel``：HIGH 存在明确违法违规内容 / MEDIUM 存在夸大或轻微不当表述 / LOW 正常合规（hitItems 为空）。
    """

    riskLevel: Literal["LOW", "MEDIUM", "HIGH"] = Field(description="风险等级：LOW / MEDIUM / HIGH")
    hitItems: list[ComplianceHitItem] = Field(default_factory=list, description="命中项列表；LOW 时为空数组")
    summary: str = Field(default="", description="审核摘要与处置建议")

    @field_validator("riskLevel", mode="before")
    @classmethod
    def _normalize_risk_level(cls, value: Any) -> Any:
        if isinstance(value, str):
            raw = value.strip()
            mapped = _RISK_LEVEL_ALIASES.get(raw.upper()) or _RISK_LEVEL_ALIASES.get(raw)
            if mapped:
                return mapped
        return value

    @field_validator("hitItems", mode="before")
    @classmethod
    def _none_to_empty_list(cls, value: Any) -> Any:
        return [] if value is None else value

    @field_validator("summary", mode="before")
    @classmethod
    def _summary_to_str(cls, value: Any) -> str:
        if value is None:
            return ""
        return str(value).strip()
