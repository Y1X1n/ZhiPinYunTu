"""职位匹配（AI-MTC）请求 / 响应模型：向量化入库 / 删除（AI-MTC-01）、匹配评估（AI-MTC-02）、推荐（AI-MTC-03）。"""

from __future__ import annotations

from typing import Annotated, Any, Literal

from pydantic import BaseModel, ConfigDict, Field, StringConstraints, field_validator, model_validator

from app.schemas.common import ApiRequest, NonEmptyStr, Score0To100

# 向量条目 id：去空白 1-64（与 Milvus VARCHAR(64) 主键一致）
EmbedId = Annotated[str, StringConstraints(strip_whitespace=True, min_length=1, max_length=64)]
# 待向量化正文：去空白非空 ≤4000（超长截断 2000 字符再送模型）
EmbedText = Annotated[str, StringConstraints(strip_whitespace=True, min_length=1, max_length=4000)]
# 标量字段（city / category）：去空白 ≤100（与 Milvus VARCHAR(100) 一致；空串归一为 None）
ShortField = Annotated[str, StringConstraints(strip_whitespace=True, max_length=100)]
# 状态 / 可见性：去空白 ≤30（与 Milvus VARCHAR(30) 一致；空串归一为 None）
StatusField = Annotated[str, StringConstraints(strip_whitespace=True, max_length=30)]

# Milvus 过滤表达式字符串字面量禁止字符（引号 / 反斜杠 / 控制字符，防表达式注入）
_FILTER_FORBIDDEN_CHARS = ('"', "\\", "\n", "\r", "\x00")

EntityType = Literal["JOB", "RESUME"]


def _blank_to_none(value: Any) -> Any:
    """可选文本字段：去首尾空白，空串归一为 None。"""
    if isinstance(value, str):
        stripped = value.strip()
        return stripped or None
    return value


class MatchingEmbedItem(BaseModel):
    """单条待向量化条目（职位 / 简历）。"""

    id: EmbedId = Field(description="业务 id（职位 id / 简历 id），长度 1-64")
    type: EntityType = Field(description="业务类型：JOB（职位）/ RESUME（简历）")
    text: EmbedText = Field(description="待向量化文本（去空白非空 ≤4000；超长截断 2000 字符再送模型）")
    city: ShortField | None = Field(default=None, description="城市（标量过滤字段，可选，≤100）")
    category: ShortField | None = Field(default=None, description="职位类别（标量过滤字段，可选，≤100）")
    status: StatusField | None = Field(
        default=None,
        description="JOB 状态（可选，默认 PUBLISHED，≤30；仅 JOB 生效）",
    )
    visibility: StatusField | None = Field(
        default=None,
        description="RESUME 可见性（可选，默认 PRIVATE，≤30；仅 RESUME 生效）",
    )

    @field_validator("city", "category", "status", "visibility", mode="before")
    @classmethod
    def _normalize_optional(cls, value: Any) -> Any:
        return _blank_to_none(value)

    @field_validator("city", "category")
    @classmethod
    def _reject_filter_chars(cls, value: str | None) -> str | None:
        if value is not None and any(ch in value for ch in _FILTER_FORBIDDEN_CHARS):
            raise ValueError("不能包含引号、反斜杠或控制字符")
        return value


class MatchingEmbedRequest(ApiRequest):
    """AI-MTC-01 向量化入库输入（M8_CONTRACTS §11.2）。

    请求体：``{items:[{id, type, text, city?, category?, status?, visibility?}], traceId?}``（1-100 条）。
    """

    items: list[MatchingEmbedItem] = Field(min_length=1, max_length=100, description="待向量化条目（1-100 条）")


class MatchingEmbedResponse(BaseModel):
    """AI-MTC-01 向量化入库响应：``{provider, model, dimension, count, ids}``。"""

    provider: Literal["local"] = Field(default="local", description="向量化提供方（本地 ONNX 模型）")
    model: str = Field(default="bge-small-zh-v1.5", description="向量模型名称")
    dimension: int = Field(default=512, description="向量维度")
    count: int = Field(description="本次写入条数")
    ids: list[str] = Field(description="本次写入的业务 id 列表（与请求顺序一致）")


class MatchingEmbedRemoveRequest(ApiRequest):
    """AI-MTC-01 向量删除输入：``{type, ids:[...], traceId?}``（ids 1-200 条）。"""

    type: EntityType = Field(description="业务类型：JOB / RESUME")
    ids: list[EmbedId] = Field(min_length=1, max_length=200, description="待删除的业务 id 列表（1-200 条）")


class MatchingEmbedRemoveResponse(BaseModel):
    """AI-MTC-01 向量删除响应：``{deleted}``。"""

    deleted: int = Field(description="实际删除条数（集合或记录不存在视为 0）")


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
    """AI-MTC-03 推荐输入（M8_CONTRACTS §11.2）。

    请求体：``{sourceType, queryId?, queryText?, targetType, topK?, city?, category?, traceId?}``；
    校验：``sourceType != targetType``、``queryId``（去空白 1-64，与 embed 的 ``EmbedId`` 一致）或
    ``queryText`` 至少提供一个（否则 422）。
    """

    sourceType: EntityType = Field(description="查询主体类型（queryId 所属集合）：JOB / RESUME")
    queryId: EmbedId | None = Field(
        default=None,
        description=(
            "查询主体 id（去空白 1-64，与 Milvus 主键一致）：优先从 sourceType 集合取已入库向量"
            "（取不到且给了 queryText 时回退文本向量化）"
        ),
    )
    queryText: str | None = Field(default=None, description="查询文本：queryId 缺失 / 未命中时用于实时向量化")
    targetType: EntityType = Field(description="召回目标类型（检索集合，不能与 sourceType 相同）：JOB / RESUME")
    topK: int = Field(default=10, ge=1, le=50, description="召回数量 Top-K（1-50，默认 10）")
    city: ShortField | None = Field(default=None, description="可选过滤：城市（≤100）")
    category: ShortField | None = Field(default=None, description="可选过滤：职位类别（≤100）")

    @field_validator("queryId", "queryText", "city", "category", mode="before")
    @classmethod
    def _normalize_optional(cls, value: Any) -> Any:
        return _blank_to_none(value)

    @field_validator("city", "category")
    @classmethod
    def _reject_filter_chars(cls, value: str | None) -> str | None:
        if value is not None and any(ch in value for ch in _FILTER_FORBIDDEN_CHARS):
            raise ValueError("筛选条件不能包含引号、反斜杠或控制字符")
        return value

    @model_validator(mode="after")
    def _validate_combination(self) -> "MatchingRecommendRequest":
        if self.sourceType == self.targetType:
            raise ValueError("sourceType 与 targetType 不能相同")
        if self.queryId is None and self.queryText is None:
            raise ValueError("queryId 与 queryText 至少需要提供一个")
        return self


class MatchingRecommendItem(BaseModel):
    """推荐命中条目：``{id, score, city, category}``（按 score 降序）。"""

    id: str = Field(description="命中记录 id（目标类型：职位 id / 简历 id）")
    score: float = Field(description="相似度得分（Milvus COSINE distance，保留 4 位小数）")
    city: str | None = Field(default=None, description="命中记录城市（未存储时为 null）")
    category: str | None = Field(default=None, description="命中记录职位类别（未存储时为 null）")


class MatchingRecommendResponse(BaseModel):
    """AI-MTC-03 推荐响应：``{targetType, queryMode, items}``。"""

    targetType: EntityType = Field(description="召回目标类型：JOB / RESUME")
    queryMode: Literal["ID", "TEXT", "NONE"] = Field(
        description="查询模式：ID（按 queryId 取到向量）/ TEXT（按 queryText 实时向量化）/ NONE（无可用查询向量，items 为空）",
    )
    items: list[MatchingRecommendItem] = Field(default_factory=list, description="按相似度降序的命中列表")
