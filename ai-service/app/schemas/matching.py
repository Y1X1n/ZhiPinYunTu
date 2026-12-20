"""职位匹配（AI-MTC）请求 / 响应模型：向量化入库占位、匹配评估、推荐占位。"""

from __future__ import annotations

from typing import Any

from pydantic import BaseModel, ConfigDict, Field, field_validator

from app.schemas.common import ApiRequest, NonEmptyStr, Score0To100


class MatchingEmbedRequest(ApiRequest):
    """AI-MTC-01 向量化写入输入占位（M1 不实现，返回 501）。

    输入（预期）：业务类型（简历 / 岗位画像）、业务 id、待向量化内容、标量过滤字段
    （状态、城市、职位类别等）。DeepSeek 无 embedding 接口（PRD D19），待引入 embedding 能力后启用。
    """

    bizType: str | None = Field(default=None, description="业务类型：RESUME（简历）/ JOB_PROFILE（岗位画像）")
    bizId: str | None = Field(default=None, description="业务 id（简历 id / 职位 id）")
    content: dict[str, Any] | None = Field(default=None, description="待向量化的结构化内容（简历或岗位画像）")
    status: str | None = Field(default=None, description="标量过滤字段：业务状态")
    city: str | None = Field(default=None, description="标量过滤字段：城市")
    category: str | None = Field(default=None, description="标量过滤字段：职位类别")


class MatchingJobBrief(BaseModel):
    """评估用职位信息（JD + 岗位画像，字段均来自 job-service 职位快照）。"""

    model_config = ConfigDict(extra="allow")

    title: NonEmptyStr = Field(description="职位名称（必填）")
    description: str | None = Field(default=None, description="职位描述正文（JD）")
    profile: dict[str, Any] | None = Field(default=None, description="岗位画像：{skills, dimensions, summary}")
    city: str | None = Field(default=None, description="工作城市")
    category: str | None = Field(default=None, description="职位类别")
    workType: str | None = Field(default=None, description="工作类型：FULL_TIME / PART_TIME / INTERN")
    experience: str | None = Field(default=None, description="经验要求")
    education: str | None = Field(default=None, description="学历要求")
    salaryMin: int | None = Field(default=None, description="月薪下限（元/月）")
    salaryMax: int | None = Field(default=None, description="月薪上限（元/月）")

    @field_validator("experience", "education", mode="before")
    @classmethod
    def _coerce_text(cls, value: Any) -> str | None:
        if value is None:
            return None
        text = value.strip() if isinstance(value, str) else str(value).strip()
        return text or None


class MatchingEvaluateRequest(ApiRequest):
    """AI-MTC-02 匹配评估输入（M1_CONTRACTS §8）。

    请求体：``{applicationId?, job:{title, description?, profile?, city?, category?, workType?,
    experience?, education?, salaryMin?, salaryMax?}, resume: object}``。
    """

    applicationId: int | str | None = Field(default=None, description="投递记录 id（仅用于日志追踪）")
    job: MatchingJobBrief = Field(description="职位信息（JD 文本 + 岗位画像）")
    resume: dict[str, Any] = Field(description="简历快照 / 结构化简历内容")


class MatchingDimensions(BaseModel):
    """匹配评估 5 个维度分（各 0-100 整数）：技能、经验、学历、薪资、城市（PRD D7）。"""

    skill: Score0To100 = Field(description="技能匹配分（权重 40%）")
    experience: Score0To100 = Field(description="经验匹配分（权重 25%）")
    education: Score0To100 = Field(description="学历匹配分（权重 10%）")
    salary: Score0To100 = Field(description="薪资匹配分（权重 15%）")
    city: Score0To100 = Field(description="城市匹配分（权重 10%）")


class MatchingLLMOutput(BaseModel):
    """LLM 结构化输出校验模型：只要求各维度分与理由，**总分由服务端按契约权重计算**。"""

    dimensions: MatchingDimensions = Field(description="分维度分")
    reason: NonEmptyStr = Field(description="推荐理由（引用简历证据，说明各维度依据与缺失维度）")


class MatchingEvaluateResponse(BaseModel):
    """AI-MTC-02 响应：``{score, dimensions:{skill,experience,education,salary,city}, reason}``。"""

    score: Score0To100 = Field(
        description="匹配总分 0-100：技能 40% + 经验 25% + 学历 10% + 薪资 15% + 城市 10%，加权四舍五入",
    )
    dimensions: MatchingDimensions = Field(description="分维度分：skill / experience / education / salary / city")
    reason: str = Field(description="推荐理由（引用简历证据）")


class MatchingRecommendRequest(ApiRequest):
    """AI-MTC-03 推荐输入占位（M1 不实现，返回 501）。

    M1 求职者侧职位推荐由 job-service 采用 ES 检索 + 简历意向/技能规则实现（PRD D19）；
    Milvus 向量召回与重排待 embedding 能力后启用。
    """

    side: str | None = Field(default=None, description="推荐侧：CANDIDATE（求职者侧职位推荐）/ HR（HR 侧候选人推荐，P1）")
    bizId: str | None = Field(default=None, description="主体业务 id（求职者 id 或职位 id）")
    topK: int | None = Field(default=None, description="召回数量 Top-K")
