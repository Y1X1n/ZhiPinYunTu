"""职位描述与画像生成（AI-JOB-01）请求 / 响应模型。"""

from __future__ import annotations

from typing import Any

from pydantic import BaseModel, Field, field_validator, model_validator

from app.schemas.common import ApiRequest, NonEmptyStr


class JobGenerateRequest(ApiRequest):
    """AI-JOB-01 职位描述与画像生成输入（M1_CONTRACTS §8）。

    请求体：``{title, category?, city?, workType?, salaryMin?, salaryMax?, experience?,
    education?, headcount?, companyName?, companyIndustry?}``；``title`` 必填，其余可选。
    """

    title: NonEmptyStr = Field(description="职位名称（必填）")
    category: str | None = Field(default=None, description="职位类别")
    city: str | None = Field(default=None, description="工作城市")
    workType: str | None = Field(default=None, description="工作类型：FULL_TIME / PART_TIME / INTERN")
    salaryMin: int | None = Field(default=None, description="月薪下限（元/月）")
    salaryMax: int | None = Field(default=None, description="月薪上限（元/月）")
    experience: str | None = Field(default=None, description="经验要求（如「3-5年」）")
    education: str | None = Field(default=None, description="学历要求（如「本科」）")
    headcount: int | None = Field(default=None, description="招聘人数")
    companyName: str | None = Field(default=None, description="企业名称")
    companyIndustry: str | None = Field(default=None, description="企业所属行业")

    @field_validator(
        "category",
        "city",
        "workType",
        "experience",
        "education",
        "companyName",
        "companyIndustry",
        mode="before",
    )
    @classmethod
    def _coerce_text(cls, value: Any) -> str | None:
        """把数字 / 空白等输入统一清洗为去空白字符串（空串视为未提供）。"""
        if value is None:
            return None
        text = value.strip() if isinstance(value, str) else str(value).strip()
        return text or None


class JobDimension(BaseModel):
    """岗位画像能力维度（weight 为 0-1 的权重）。"""

    name: NonEmptyStr = Field(description="能力维度名称")
    weight: float = Field(description="权重（0-1，所有维度之和约等于 1）")
    requirement: NonEmptyStr = Field(description="该维度的具体要求")

    @field_validator("name", "requirement", mode="before")
    @classmethod
    def _coerce_str(cls, value: Any) -> Any:
        if isinstance(value, (int, float)) and not isinstance(value, bool):
            return str(value)
        return value


class JobProfile(BaseModel):
    """结构化岗位画像：技能标签 + 能力维度与权重 + 摘要。"""

    skills: list[str] = Field(default_factory=list, description="专业技能标签")
    dimensions: list[JobDimension] = Field(min_length=1, description="能力维度与权重（weight 归一化到 0-1）")
    summary: str = Field(default="", description="岗位画像摘要")

    @field_validator("skills", mode="before")
    @classmethod
    def _normalize_skills(cls, value: Any) -> list[str]:
        """去重、去空白并限制数量（最多 20 个技能标签）。"""
        if value is None:
            return []
        if isinstance(value, str):
            value = [value]
        if not isinstance(value, list):
            return []
        result: list[str] = []
        seen: set[str] = set()
        for item in value:
            if isinstance(item, (int, float)) and not isinstance(item, bool):
                item = str(item)
            if not isinstance(item, str):
                continue
            text = item.strip()
            if text and text.lower() not in seen:
                seen.add(text.lower())
                result.append(text)
        return result[:20]

    @field_validator("summary", mode="before")
    @classmethod
    def _clean_summary(cls, value: Any) -> str:
        if value is None:
            return ""
        return str(value).strip()

    @model_validator(mode="after")
    def _normalize_weights(self) -> "JobProfile":
        """校验权重非负，并容错归一化（模型若按百分数或未归一的数值给出权重，自动折算到 0-1）。"""
        weights = [dim.weight for dim in self.dimensions]
        for weight in weights:
            if weight != weight or weight in (float("inf"), float("-inf")) or weight < 0:
                raise ValueError("维度权重必须为 0-1 的有限非负数")
        total = sum(weights)
        if total <= 0:
            raise ValueError("维度权重之和必须大于 0")
        divisor = 1.0
        if total > 1.25:
            # 60~150 之间视为百分数（如 25 表示 25%），否则按总和折算
            divisor = 100.0 if 60.0 <= total <= 150.0 else total
        for dim in self.dimensions:
            dim.weight = round(min(dim.weight / divisor, 1.0), 4)
        return self


class JobGenerateResponse(BaseModel):
    """AI-JOB-01 响应（同时用作 LLM 结构化输出校验模型）。"""

    description: NonEmptyStr = Field(description="完整职位描述（JD）正文")
    profile: JobProfile = Field(description="结构化岗位画像")

    @model_validator(mode="before")
    @classmethod
    def _wrap_flat_profile(cls, data: Any) -> Any:
        """容错：若模型把 profile 字段平铺在顶层（缺少 ``profile`` 键），自动收拢到 ``profile`` 下。"""
        if isinstance(data, dict) and "profile" not in data:
            nested_keys = ("skills", "dimensions", "summary")
            nested = {key: data[key] for key in nested_keys if key in data}
            if nested:
                rest = {key: value for key, value in data.items() if key not in nested_keys}
                rest["profile"] = nested
                return rest
        return data
