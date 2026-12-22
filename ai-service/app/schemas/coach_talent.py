"""识人模拟对练 AI 请求 / 响应 / LLM 结构化输出模型（AI-CCH-01 / AI-CCH-02，契约 §6.1 / §6.2）。

约定：
- 请求模型字段名直接使用 camelCase，``ConfigDict(extra="ignore")``（未声明字段一律忽略，绝不透传进 prompt）；
- LLM 输出模型保持宽容默认值（字段缺失 / 类型轻微偏差在代码守卫层修正或判守卫失败），
  让事实守卫与证据守卫真正决定重试 / 降级 / 拒绝，而不是在 schema 阶段直接 502。
"""

from __future__ import annotations

import json
from typing import Any

from pydantic import BaseModel, ConfigDict, Field, field_validator, model_validator

# 候选人回答意图标签（PRD GJ-CCH：BRIEF / DETAIL / STAR_PARTIAL / CLARIFY / ASK_BACK）
INTENT_TAGS: tuple[str, ...] = ("BRIEF", "DETAIL", "STAR_PARTIAL", "CLARIFY", "ASK_BACK")
# 考察点覆盖状态枚举
COVERAGE_STATUSES: tuple[str, ...] = ("MISSING", "MENTIONED", "PROBED", "EVIDENCED")


def _as_clean_str(value: Any) -> str:
    """宽容转字符串：None / bool → ''，字符串去首尾空白，数字转字符串。"""
    if value is None or isinstance(value, bool):
        return ""
    if isinstance(value, str):
        return value.strip()
    if isinstance(value, (int, float)):
        return str(value)
    return ""


def _as_str_list(value: Any) -> list[str]:
    """宽容转字符串列表：字符串→单元素列表；列表内非字符串项过滤或转字符串；去空去重保序。"""
    if value is None:
        return []
    if isinstance(value, str):
        text = value.strip()
        return [text] if text else []
    if not isinstance(value, list):
        return []
    result: list[str] = []
    seen: set[str] = set()
    for item in value:
        text = _as_clean_str(item)
        if text and text not in seen:
            seen.add(text)
            result.append(text)
    return result


# ---------------------------------------------------------------------------
# AI-CCH-01 coach/turn 请求
# ---------------------------------------------------------------------------
class CoachPublicFact(BaseModel):
    model_config = ConfigDict(extra="ignore")

    factKey: str = Field(min_length=1)
    text: str = ""

    @field_validator("factKey", mode="before")
    @classmethod
    def _strip_key(cls, value: Any) -> Any:
        return value.strip() if isinstance(value, str) else value


class CoachUnlockedLayer(BaseModel):
    model_config = ConfigDict(extra="ignore")

    factKey: str = Field(min_length=1)
    triggerTags: list[str] = Field(default_factory=list)
    layerText: str = ""

    @field_validator("factKey", mode="before")
    @classmethod
    def _strip_key(cls, value: Any) -> Any:
        return value.strip() if isinstance(value, str) else value


class CoachHistoryItem(BaseModel):
    model_config = ConfigDict(extra="ignore")

    role: str = ""
    text: str = ""


class CoachCandidateConcern(BaseModel):
    model_config = ConfigDict(extra="ignore")

    concernCode: str = ""
    questionHint: str = ""


class CoachKnowledgeSnippet(BaseModel):
    model_config = ConfigDict(extra="ignore")

    itemCode: str = ""
    kbType: str = ""
    title: str = ""
    content: str = ""


class CoachTurnRequest(BaseModel):
    model_config = ConfigDict(extra="ignore")

    traceId: str | None = None
    sessionId: int | None = None
    jobFamily: str = ""
    positionTitle: str = ""
    kbPackageId: int | None = None
    sanitizedResume: dict[str, Any] = Field(default_factory=dict)
    persona: str = ""
    publicFacts: list[CoachPublicFact] = Field(default_factory=list)
    unlockedLayers: list[CoachUnlockedLayer] = Field(default_factory=list)
    unlockedFactKeys: list[str] = Field(default_factory=list)
    revealedFactKeys: list[str] = Field(default_factory=list)
    history: list[CoachHistoryItem] = Field(default_factory=list)
    currentQuestion: str = Field(min_length=1, description="面试官本轮提问（必填非空）")
    candidateConcerns: list[CoachCandidateConcern] = Field(default_factory=list)
    knowledgeSnippets: list[CoachKnowledgeSnippet] = Field(default_factory=list)
    retrievalModeHint: str | None = None

    @field_validator("sanitizedResume", mode="before")
    @classmethod
    def _coerce_resume(cls, value: Any) -> dict[str, Any]:
        if value is None:
            return {}
        if isinstance(value, dict):
            return value
        if isinstance(value, str) and value.strip():
            try:
                parsed = json.loads(value)
            except ValueError:
                return {}
            return parsed if isinstance(parsed, dict) else {}
        return {}

    @field_validator(
        "publicFacts",
        "unlockedLayers",
        "unlockedFactKeys",
        "revealedFactKeys",
        "history",
        "candidateConcerns",
        "knowledgeSnippets",
        mode="before",
    )
    @classmethod
    def _none_to_list(cls, value: Any) -> Any:
        return [] if value is None else value

    @field_validator("currentQuestion")
    @classmethod
    def _non_empty_question(cls, value: str) -> str:
        cleaned = value.strip()
        if not cleaned:
            raise ValueError("currentQuestion 不能为空")
        return cleaned


# ---------------------------------------------------------------------------
# AI-CCH-01 LLM 结构化输出与响应模型
# ---------------------------------------------------------------------------
class CoachTurnLLMOutput(BaseModel):
    model_config = ConfigDict(extra="ignore")

    answerText: str = ""
    candidateQuestion: str | None = None
    usedFactKeys: list[str] = Field(default_factory=list)
    intentTags: list[str] = Field(default_factory=list)

    @field_validator("answerText", mode="before")
    @classmethod
    def _coerce_answer(cls, value: Any) -> str:
        if value is None or isinstance(value, bool):
            return ""
        return value if isinstance(value, str) else str(value)

    @field_validator("candidateQuestion", mode="before")
    @classmethod
    def _coerce_question(cls, value: Any) -> str | None:
        if value is None or isinstance(value, bool):
            return None
        text = value if isinstance(value, str) else str(value)
        text = text.strip()
        if text.lower() in ("", "null", "none", "无", "无。"):
            return None
        return text[:200]

    @field_validator("usedFactKeys", "intentTags", mode="before")
    @classmethod
    def _coerce_lists(cls, value: Any) -> list[str]:
        return _as_str_list(value)


class CoachTurnGuardReport(BaseModel):
    model_config = ConfigDict(extra="ignore")

    totalItems: int = 0
    droppedItems: int = 0
    retryCount: int = 0
    warnings: list[str] = Field(default_factory=list)
    visitedNodes: list[str] = Field(default_factory=list)


class CoachTokenUsage(BaseModel):
    model_config = ConfigDict(extra="ignore")

    promptTokens: int = 0
    completionTokens: int = 0
    totalTokens: int = 0


class CoachTurnResponse(BaseModel):
    model_config = ConfigDict(extra="ignore")

    answerText: str
    candidateQuestion: str | None = None
    usedFactKeys: list[str] = Field(default_factory=list)
    intentTags: list[str] = Field(default_factory=list)
    retrievalMode: str = "VECTOR"
    guardReport: CoachTurnGuardReport = Field(default_factory=CoachTurnGuardReport)
    model: str = ""
    promptVersion: str = "AI-CCH-01:v1"
    tokenUsage: CoachTokenUsage = Field(default_factory=CoachTokenUsage)


# ---------------------------------------------------------------------------
# AI-CCH-02 coach/evaluate 请求
# ---------------------------------------------------------------------------
class CoachEvalTurn(BaseModel):
    model_config = ConfigDict(extra="ignore")

    turnNo: int
    interviewerText: str = ""
    candidateText: str = ""
    candidateQuestion: str | None = None
    ruleTags: list[str] = Field(default_factory=list)


class CoachRubricItem(BaseModel):
    model_config = ConfigDict(extra="ignore")

    checkpointCode: str = Field(min_length=1)
    dimensionCode: str = ""
    label: str = ""
    itemCode: str = ""
    content: str = ""
    anchorLevels: dict[str, str] = Field(default_factory=dict)
    weight: float | int | None = None

    @field_validator("checkpointCode", mode="before")
    @classmethod
    def _strip_code(cls, value: Any) -> Any:
        return value.strip() if isinstance(value, str) else value

    @field_validator("anchorLevels", mode="before")
    @classmethod
    def _coerce_anchor_levels(cls, value: Any) -> dict[str, str]:
        if not isinstance(value, dict):
            return {}
        return {str(k): _as_clean_str(v) for k, v in value.items()}


class CoachRuleConfigSnapshot(BaseModel):
    model_config = ConfigDict(extra="ignore")

    weights: dict[str, float | int] = Field(default_factory=dict)
    dimensionNames: dict[str, str] = Field(default_factory=dict)
    anchorLevelScores: dict[str, float | int] = Field(default_factory=dict)
    dimensionDeductions: dict[str, float | int] = Field(default_factory=dict)
    forbiddenLabelPhrases: list[str] = Field(default_factory=list)


class CoachEvalRequest(BaseModel):
    model_config = ConfigDict(extra="ignore")

    traceId: str | None = None
    sessionId: int | None = None
    kbPackageId: int | None = None
    turns: list[CoachEvalTurn] = Field(default_factory=list)
    scenarioSnapshot: dict[str, Any] = Field(default_factory=dict)
    rubricItems: list[CoachRubricItem] = Field(default_factory=list)
    ruleConfigSnapshot: CoachRuleConfigSnapshot = Field(default_factory=CoachRuleConfigSnapshot)

    @field_validator("turns", "rubricItems", mode="before")
    @classmethod
    def _none_to_list(cls, value: Any) -> Any:
        return [] if value is None else value

    @field_validator("scenarioSnapshot", "ruleConfigSnapshot", mode="before")
    @classmethod
    def _none_to_dict(cls, value: Any) -> Any:
        return {} if value is None else value


# ---------------------------------------------------------------------------
# AI-CCH-02 LLM 结构化输出模型（宽容解析，严格守卫在 evidence_guard）
# ---------------------------------------------------------------------------
class CoachEvidenceLLM(BaseModel):
    model_config = ConfigDict(extra="ignore")

    turnNo: int | None = None
    quote: str = ""

    @field_validator("turnNo", mode="before")
    @classmethod
    def _coerce_turn_no(cls, value: Any) -> int | None:
        if value is None or isinstance(value, bool):
            return None
        try:
            return int(str(value).strip())
        except (TypeError, ValueError):
            return None

    @field_validator("quote", mode="before")
    @classmethod
    def _coerce_quote(cls, value: Any) -> str:
        if value is None or isinstance(value, bool):
            return ""
        return value if isinstance(value, str) else str(value)


def _coerce_evidence_list(value: Any) -> list[Any]:
    if not isinstance(value, list):
        return []
    normalized: list[Any] = []
    for item in value:
        if isinstance(item, dict):
            normalized.append(item)
        elif isinstance(item, str):
            # 模型只给了 quote 文本而未给 turnNo：交给 evidence_guard 判无效并剔除
            normalized.append({"turnNo": None, "quote": item})
    return normalized


class CoachCheckpointLLM(BaseModel):
    model_config = ConfigDict(extra="ignore")

    checkpointCode: str = ""
    coverageStatus: str = "MISSING"
    anchorLevel: int = 1
    strengths: str | list[str] = ""
    gaps: str | list[str] = ""
    insufficientEvidence: bool = False
    evidence: list[CoachEvidenceLLM] = Field(default_factory=list)
    suggestedFollowUp: str = ""

    @field_validator("checkpointCode", "coverageStatus", mode="before")
    @classmethod
    def _coerce_code_status(cls, value: Any) -> str:
        return _as_clean_str(value)

    @field_validator("anchorLevel", mode="before")
    @classmethod
    def _coerce_anchor_level(cls, value: Any) -> int:
        try:
            level = int(float(str(value).strip()))
        except (TypeError, ValueError):
            return 1
        return max(1, min(5, level))

    @field_validator("strengths", "gaps", mode="before")
    @classmethod
    def _coerce_strengths_gaps(cls, value: Any) -> str:
        if isinstance(value, list):
            return "；".join(part for part in (_as_clean_str(v) for v in value) if part)
        return _as_clean_str(value)

    @field_validator("suggestedFollowUp", mode="before")
    @classmethod
    def _coerce_follow_up(cls, value: Any) -> str:
        return _as_clean_str(value)

    @field_validator("evidence", mode="before")
    @classmethod
    def _coerce_evidence(cls, value: Any) -> list[Any]:
        return _coerce_evidence_list(value)


class CoachImprovementLLM(BaseModel):
    model_config = ConfigDict(extra="ignore")

    title: str = ""
    detail: str = ""
    evidence: list[CoachEvidenceLLM] = Field(default_factory=list)

    @field_validator("title", "detail", mode="before")
    @classmethod
    def _coerce_text(cls, value: Any) -> str:
        return _as_clean_str(value)

    @field_validator("evidence", mode="before")
    @classmethod
    def _coerce_evidence(cls, value: Any) -> list[Any]:
        return _coerce_evidence_list(value)


class CoachAttractionFeedbackLLM(BaseModel):
    model_config = ConfigDict(extra="ignore")

    summary: str = ""
    answeredConcerns: list[str] = Field(default_factory=list)
    unansweredConcerns: list[str] = Field(default_factory=list)

    @field_validator("summary", mode="before")
    @classmethod
    def _coerce_summary(cls, value: Any) -> str:
        return _as_clean_str(value)

    @field_validator("answeredConcerns", "unansweredConcerns", mode="before")
    @classmethod
    def _coerce_lists(cls, value: Any) -> list[str]:
        return _as_str_list(value)


class CoachEvalLLMOutput(BaseModel):
    model_config = ConfigDict(extra="ignore")

    checkpoints: list[CoachCheckpointLLM] = Field(default_factory=list)
    strengths: list[str] = Field(default_factory=list)
    improvementSuggestions: list[CoachImprovementLLM] = Field(default_factory=list)
    attractionFeedback: CoachAttractionFeedbackLLM = Field(default_factory=CoachAttractionFeedbackLLM)
    summary: str = ""

    @model_validator(mode="before")
    @classmethod
    def _tolerate_shape(cls, value: Any) -> Any:
        if not isinstance(value, dict):
            return value
        data = dict(value)
        if "checkpoints" not in data:
            for alt in ("checkpointAssessments", "assessments", "rubricResults", "items"):
                if isinstance(data.get(alt), list):
                    data["checkpoints"] = data[alt]
                    break
        raw_suggestions = data.get("improvementSuggestions")
        if isinstance(raw_suggestions, list):
            data["improvementSuggestions"] = [
                {"title": item[:30], "detail": item, "evidence": []}
                if isinstance(item, str)
                else item
                for item in raw_suggestions
                if isinstance(item, (str, dict))
            ]
        if isinstance(data.get("attractionFeedback"), str):
            data["attractionFeedback"] = {
                "summary": data["attractionFeedback"],
                "answeredConcerns": [],
                "unansweredConcerns": [],
            }
        return data

    @field_validator("strengths", mode="before")
    @classmethod
    def _coerce_strengths(cls, value: Any) -> list[str]:
        return _as_str_list(value)

    @field_validator("summary", mode="before")
    @classmethod
    def _coerce_summary(cls, value: Any) -> str:
        return _as_clean_str(value)
