"""盘点洞察（AI-INV-01）与员工发展建议（AI-DVP-01）请求 / 响应 / LLM 输出校验模型。

契约依据：docs/TALENT_CONTRACTS.md §6.4、§6.5、§7.1。

说明：
- 请求中的 ``factsSnapshot`` 以及证据、候选措施等子对象保留为 dict（不丢字段），
  以便盘点数字守卫能从 ``factsSnapshot`` **完整 JSON** 提取白名单数字字面量，
  也能让 ``missingEvidence`` 原样回传 Java ``missingItems``；
- LLM 输出模型字段尽量给默认值并做类型归一，让 LLM 的个别瑕疵交由确定性代码守卫剔除，
  而不是在 ``chat_json`` 的 Pydantic 校验阶段直接整体报错。
"""

from __future__ import annotations

from typing import Any, Literal

from pydantic import BaseModel, ConfigDict, Field, field_validator

# ---------------------------------------------------------------------------
# 请求模型
# ---------------------------------------------------------------------------


class InventoryInsightRequest(BaseModel):
    model_config = ConfigDict(extra="ignore")

    traceId: str | None = None
    batchId: int | None = None
    dataHash: str | None = None
    ruleConfigVersion: int | None = None
    factsSnapshot: dict[str, Any] = Field(default_factory=dict)
    baselinePendingItems: list[dict[str, Any]] = Field(default_factory=list)


class EvidenceAssessmentModel(BaseModel):
    """Java ``DevEvidenceGate`` 预算的证据完备度结论（AI 无权放宽 level）。"""

    model_config = ConfigDict(extra="allow")

    level: Literal["SUFFICIENT", "PARTIAL", "INSUFFICIENT"]
    checks: dict[str, Any] = Field(default_factory=dict)
    missingItems: list[dict[str, Any]] = Field(default_factory=list)


class DevelopmentInsightRequest(BaseModel):
    model_config = ConfigDict(extra="ignore")

    traceId: str | None = None
    planId: int | None = None
    employeeRef: str | None = None
    currentJob: dict[str, Any] | None = None
    targetPosition: dict[str, Any] | None = None
    officialEvaluations: list[dict[str, Any]] = Field(default_factory=list)
    projects: list[dict[str, Any]] = Field(default_factory=list)
    wish: dict[str, Any] | None = None
    competencyRequirements: list[dict[str, Any]] = Field(default_factory=list)
    candidateMeasures: list[dict[str, Any]] = Field(default_factory=list)
    evidenceAssessment: EvidenceAssessmentModel
    ruleConfigSnapshot: dict[str, Any] = Field(default_factory=dict)


# ---------------------------------------------------------------------------
# LLM 结构化输出模型（宽松字段 + 类型归一，严格语义交给代码守卫）
# ---------------------------------------------------------------------------


def _coerce_str(value: Any) -> str:
    if value is None or isinstance(value, bool):
        return "" if value is None else str(value).lower()
    if isinstance(value, str):
        return value
    if isinstance(value, (int, float)):
        return str(value)
    return ""


def _coerce_str_list(value: Any) -> list[str]:
    if not isinstance(value, list):
        return []
    result: list[str] = []
    for item in value:
        if item is None or isinstance(item, bool):
            continue
        if isinstance(item, (str, int, float)):
            text = str(item).strip()
            if text:
                result.append(text)
    return result


class InventoryClueLLM(BaseModel):
    model_config = ConfigDict(extra="ignore")

    title: str = ""
    detail: str = ""
    inferenceBasis: str = ""
    factRefs: list[Any] = Field(default_factory=list)

    @field_validator("title", "detail", "inferenceBasis", mode="before")
    @classmethod
    def _to_str(cls, v: Any) -> str:
        return _coerce_str(v)

    @field_validator("factRefs", mode="before")
    @classmethod
    def _to_list(cls, v: Any) -> list[Any]:
        if v is None:
            return []
        return v if isinstance(v, list) else [v]


class InventoryPendingQuestionLLM(BaseModel):
    model_config = ConfigDict(extra="ignore")

    pendingItemId: Any = None
    questionToVerify: str = ""

    @field_validator("questionToVerify", mode="before")
    @classmethod
    def _to_str(cls, v: Any) -> str:
        return _coerce_str(v)


class InventoryLLMOutput(BaseModel):
    model_config = ConfigDict(extra="ignore")

    factsSummary: str = ""
    analysisClues: list[InventoryClueLLM] = Field(default_factory=list)
    pendingQuestions: list[InventoryPendingQuestionLLM] = Field(default_factory=list)

    @field_validator("factsSummary", mode="before")
    @classmethod
    def _summary_str(cls, v: Any) -> str:
        return _coerce_str(v)

    @field_validator("analysisClues", "pendingQuestions", mode="before")
    @classmethod
    def _ensure_list(cls, v: Any) -> list[Any]:
        return v if isinstance(v, list) else []


class DevActionLLM(BaseModel):
    model_config = ConfigDict(extra="ignore")

    actionKey: str | None = None
    stage: str = ""
    actionType: str = ""
    measureId: str | None = None
    title: str = ""
    rationale: str = ""
    evidenceRefs: list[Any] = Field(default_factory=list)
    actionDetail: str = ""
    expectedOutcome: str = ""
    prerequisites: list[Any] = Field(default_factory=list)
    durationHint: str = ""
    reviewMilestone: str = ""
    evidenceLevel: str | None = None
    riskNote: str = ""
    isCustom: bool = False

    @field_validator(
        "actionKey",
        "stage",
        "actionType",
        "measureId",
        "title",
        "rationale",
        "actionDetail",
        "expectedOutcome",
        "durationHint",
        "reviewMilestone",
        "evidenceLevel",
        "riskNote",
        mode="before",
    )
    @classmethod
    def _opt_str(cls, v: Any) -> Any:
        if v is None:
            return "" if v is None else None
        if isinstance(v, (str, int, float)) and not isinstance(v, bool):
            return str(v)
        return ""

    @field_validator("evidenceRefs", "prerequisites", mode="before")
    @classmethod
    def _list_or_empty(cls, v: Any) -> list[Any]:
        if v is None:
            return []
        return v if isinstance(v, list) else [v]


class DevDiscussionGuideLLM(BaseModel):
    model_config = ConfigDict(extra="ignore")

    question: str = ""
    purpose: str = ""

    @field_validator("question", "purpose", mode="before")
    @classmethod
    def _to_str(cls, v: Any) -> str:
        return _coerce_str(v)


class DevPlanLLMOutput(BaseModel):
    model_config = ConfigDict(extra="ignore")

    actions: list[DevActionLLM] = Field(default_factory=list)
    discussionGuide: list[DevDiscussionGuideLLM] = Field(default_factory=list)
    stages: list[dict[str, Any]] = Field(default_factory=list)

    @field_validator("actions", "discussionGuide", "stages", mode="before")
    @classmethod
    def _ensure_list(cls, v: Any) -> list[Any]:
        return v if isinstance(v, list) else []
