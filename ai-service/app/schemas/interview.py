"""AI 面试助手（AI-INT-01~04）请求 / 响应模型与 LLM 结构化输出校验模型（M2_CONTRACTS §3）。

- AI-INT-01 面试出题：岗位信息 + 简历快照 + 考察重点 → 固定 4 维度的 N 道题（index 连续从 0）；
- AI-INT-02 面试追问：题目 + 回答（+ 历史） → FOLLOW_UP（必填追问）/ NEXT 决策；
- AI-INT-03 作答评分：题目 + 回答（+ 追问） → 维度分 / 要点覆盖 / 评语（score 钳制 0-100）；
- AI-INT-04 评估报告：逐题问答与评分 → 综合评分 + 维度评分（**均由 Python 确定性计算**）
  + 优势 / 风险 / 录用建议 / 综合评语（LLM 生成，suggestion 枚举校验失败重试）。
"""

from __future__ import annotations

import json
from typing import Any, Literal

from pydantic import BaseModel, ConfigDict, Field, create_model, field_validator, model_validator

from app.schemas.common import ApiRequest, NonEmptyStr, Score0To100

# 面试考察的 4 个固定维度（每维度至少 1 题；题量 >= 4 时全覆盖）
INTERVIEW_DIMENSIONS: tuple[str, ...] = ("专业能力", "经验匹配", "沟通表达", "逻辑思维")
InterviewDimension = Literal["专业能力", "经验匹配", "沟通表达", "逻辑思维"]
InterviewDifficulty = Literal["EASY", "MEDIUM", "HARD"]
InterviewFollowupAction = Literal["FOLLOW_UP", "NEXT"]
InterviewSuggestion = Literal["HIRE", "CONSIDER", "NO_HIRE"]

# 未提供维度时的默认维度（AI-INT-03 回填兜底）
DEFAULT_DIMENSION = INTERVIEW_DIMENSIONS[0]

_DIFFICULTY_ALIASES: dict[str, str] = {
    "EASY": "EASY",
    "简单": "EASY",
    "容易": "EASY",
    "基础": "EASY",
    "MEDIUM": "MEDIUM",
    "中等": "MEDIUM",
    "一般": "MEDIUM",
    "中等难度": "MEDIUM",
    "HARD": "HARD",
    "困难": "HARD",
    "较难": "HARD",
    "高难度": "HARD",
    "挑战": "HARD",
}

_ACTION_ALIASES: dict[str, str] = {
    "FOLLOW_UP": "FOLLOW_UP",
    "FOLLOWUP": "FOLLOW_UP",
    "FOLLOW": "FOLLOW_UP",
    "追问": "FOLLOW_UP",
    "继续追问": "FOLLOW_UP",
    "NEXT": "NEXT",
    "NEXT_QUESTION": "NEXT",
    "NEXTQUESTION": "NEXT",
    "下一题": "NEXT",
    "继续": "NEXT",
    "结束": "NEXT",
}

_SUGGESTION_ALIASES: dict[str, str] = {
    "HIRE": "HIRE",
    "STRONG_HIRE": "HIRE",
    "RECOMMEND_HIRE": "HIRE",
    "建议录用": "HIRE",
    "推荐录用": "HIRE",
    "录用": "HIRE",
    "通过": "HIRE",
    "CONSIDER": "CONSIDER",
    "MAYBE": "CONSIDER",
    "PENDING": "CONSIDER",
    "待定": "CONSIDER",
    "待考虑": "CONSIDER",
    "可以考虑": "CONSIDER",
    "不确定": "CONSIDER",
    "NO_HIRE": "NO_HIRE",
    "NOHIRE": "NO_HIRE",
    "REJECT": "NO_HIRE",
    "NOT_HIRE": "NO_HIRE",
    "不建议录用": "NO_HIRE",
    "不录用": "NO_HIRE",
    "淘汰": "NO_HIRE",
    "不通过": "NO_HIRE",
}

# 送入模型的简历字段上限（避免超长简历耗尽 token；控制成本）
MAX_RESUME_JSON_CHARS = 16000


# ---------------------------------------------------------------------------
# 文本清洗工具
# ---------------------------------------------------------------------------
def _clean_optional_text(value: Any) -> str | None:
    """可选文本：去首尾空白，空串 / None → None，数字转字符串。"""
    if value is None or isinstance(value, bool):
        return None
    if isinstance(value, str):
        return value.strip() or None
    if isinstance(value, (int, float)):
        return str(value).strip() or None
    return None


def _clean_text(value: Any) -> str:
    """必填文本：None → 空串，其余转字符串并去首尾空白。"""
    if value is None or isinstance(value, bool):
        return ""
    if isinstance(value, str):
        return value.strip()
    if isinstance(value, (int, float)):
        return str(value).strip()
    return ""


def _coerce_index(value: Any) -> Any:
    """题号容错：None / 不可解析 → 0，数字字符串转 int。"""
    if value is None or isinstance(value, bool):
        return 0
    if isinstance(value, int):
        return value
    try:
        return int(str(value).strip())
    except (TypeError, ValueError):
        return 0


def _normalize_text_list(value: Any, *, limit: int = 6) -> list[str]:
    """把 LLM 输出的要点 / 优势 / 风险列表归一为去重、非空的字符串列表（最多 limit 条）。"""
    if value is None:
        return []
    if isinstance(value, str):
        value = [value]
    if not isinstance(value, list):
        return []
    result: list[str] = []
    seen: set[str] = set()
    for raw in value:
        if isinstance(raw, dict):
            # 容错：模型把条目写成 {"point": "..."} / {"text": "..."} 等对象
            text = ""
            for key in ("text", "point", "content", "description", "value", "desc", "title"):
                candidate = raw.get(key)
                if isinstance(candidate, str) and candidate.strip():
                    text = candidate.strip()
                    break
        else:
            text = _clean_text(raw)
        if text and text not in seen:
            seen.add(text)
            result.append(text)
    return result[:limit]


# ---------------------------------------------------------------------------
# AI-INT-01 面试出题
# ---------------------------------------------------------------------------
class InterviewJobBrief(BaseModel):
    """面试出题用岗位信息（职位快照子集，M2_CONTRACTS §3）。"""

    model_config = ConfigDict(extra="allow")

    title: NonEmptyStr = Field(description="职位名称（必填）")
    description: str | None = Field(default=None, description="职位描述正文（JD）")
    profile: dict[str, Any] | None = Field(default=None, description="岗位画像：{skills, dimensions, summary}")
    city: str | None = Field(default=None, description="工作城市")
    category: str | None = Field(default=None, description="职位类别")
    experience: str | None = Field(default=None, description="经验要求")
    education: str | None = Field(default=None, description="学历要求")

    @field_validator("title", mode="before")
    @classmethod
    def _clean_title(cls, value: Any) -> Any:
        if isinstance(value, (int, float)) and not isinstance(value, bool):
            return str(value)
        return value

    @field_validator("description", "city", "category", "experience", "education", mode="before")
    @classmethod
    def _coerce_text(cls, value: Any) -> str | None:
        return _clean_optional_text(value)

    @field_validator("profile", mode="before")
    @classmethod
    def _coerce_profile(cls, value: Any) -> dict[str, Any] | None:
        """岗位画像容错：兼容 JSON 字符串形式；非对象内容忽略。"""
        if value is None:
            return None
        if isinstance(value, dict):
            return value
        if isinstance(value, str):
            text = value.strip()
            if not text:
                return None
            try:
                parsed = json.loads(text)
            except ValueError:
                return None
            return parsed if isinstance(parsed, dict) else None
        return None


class InterviewQuestionsRequest(ApiRequest):
    """AI-INT-01 面试出题输入：``{job:{title, description?, profile?, city?, category?, experience?, education?},
    resume: object, focus?: string}``。
    """

    job: InterviewJobBrief = Field(description="岗位信息（title 必填；description / profile 等可选）")
    resume: dict[str, Any] = Field(default_factory=dict, description="候选人简历快照（结构化 JSON）")
    focus: str | None = Field(default=None, description="HR 指定的考察重点（可选）")

    @field_validator("resume", mode="before")
    @classmethod
    def _coerce_resume(cls, value: Any) -> dict[str, Any]:
        """简历容错：缺省 / null → {}；JSON 字符串自动解析；其余按文本包装。"""
        if value is None:
            return {}
        if isinstance(value, dict):
            return value
        if isinstance(value, str):
            text = value.strip()
            if not text:
                return {}
            try:
                parsed = json.loads(text)
            except ValueError:
                return {"selfEvaluation": text}
            return parsed if isinstance(parsed, dict) else {"raw": parsed}
        return {"raw": value}

    @field_validator("focus", mode="before")
    @classmethod
    def _coerce_focus(cls, value: Any) -> str | None:
        """考察重点容错：字符串去空白；若传入字符串列表则用顿号拼接。"""
        if value is None:
            return None
        if isinstance(value, list):
            parts = [_clean_text(item) for item in value]
            joined = "；".join(part for part in parts if part)
            return joined or None
        return _clean_optional_text(value)


def _trim_json_value(value: Any, *, depth: int = 0) -> Any:
    """递归截断过长字符串与过长列表（用于超长简历保护，保留结构不编造内容）。"""
    if isinstance(value, str):
        limit = 400 if depth >= 2 else 2000
        return value if len(value) <= limit else value[:limit] + "…"
    if isinstance(value, list):
        return [_trim_json_value(item, depth=depth + 1) for item in value[:20]]
    if isinstance(value, dict):
        return {str(key): _trim_json_value(item, depth=depth + 1) for key, item in value.items()}
    return value


def _truncate_resume_payload(resume: dict[str, Any]) -> dict[str, Any]:
    """超长简历按 JSON 长度上限裁剪保护（优先截断长文本 / 长列表，仍超长则退化为摘要文本）。"""
    serialized = json.dumps(resume, ensure_ascii=False, default=str)
    if len(serialized) <= MAX_RESUME_JSON_CHARS:
        return resume
    trimmed = _trim_json_value(resume)
    trimmed_serialized = json.dumps(trimmed, ensure_ascii=False, default=str)
    if len(trimmed_serialized) <= MAX_RESUME_JSON_CHARS:
        return trimmed if isinstance(trimmed, dict) else {"raw": trimmed}
    return {"summary": trimmed_serialized[:MAX_RESUME_JSON_CHARS], "truncated": True}


class InterviewQuestion(BaseModel):
    """单道面试题（响应 question 项）。"""

    index: int = Field(ge=0, description="题号，从 0 开始连续")
    text: NonEmptyStr = Field(description="题干")
    dimension: InterviewDimension = Field(description="考察维度：专业能力 / 经验匹配 / 沟通表达 / 逻辑思维")
    difficulty: InterviewDifficulty | None = Field(default=None, description="难度：EASY / MEDIUM / HARD（可选）")


class InterviewQuestionsResponse(BaseModel):
    """AI-INT-01 响应：``{questions:[{index, text, dimension, difficulty?}]}``。"""

    questions: list[InterviewQuestion] = Field(min_length=1, description="面试题列表（index 从 0 连续）")


class InterviewQuestionLLMItem(BaseModel):
    """LLM 输出的单道面试题（index 由服务端按顺序重排，模型给出的 index 忽略）。"""

    model_config = ConfigDict(extra="ignore")

    text: NonEmptyStr = Field(description="题干")
    dimension: InterviewDimension = Field(description="考察维度（必须为四个固定维度之一）")
    difficulty: InterviewDifficulty | None = Field(default=None, description="难度（可选）")

    @field_validator("text", "dimension", mode="before")
    @classmethod
    def _strip_text(cls, value: Any) -> Any:
        return value.strip() if isinstance(value, str) else value

    @field_validator("difficulty", mode="before")
    @classmethod
    def _normalize_difficulty(cls, value: Any) -> str | None:
        """难度容错：映射常见别名，无法识别时置 None（可选字段不阻断）。"""
        text = _clean_text(value).upper()
        if not text:
            return None
        if text in ("EASY", "MEDIUM", "HARD"):
            return text
        return _DIFFICULTY_ALIASES.get(text) or _DIFFICULTY_ALIASES.get(_clean_text(value)) or None


class InterviewQuestionsLLMOutput(BaseModel):
    """LLM 结构化输出校验：维度必须合法且覆盖齐全（题量由 build_questions_llm_model 动态校验）。"""

    questions: list[InterviewQuestionLLMItem] = Field(min_length=1, description="面试题列表")

    @model_validator(mode="after")
    def _check_dimension_coverage(self) -> "InterviewQuestionsLLMOutput":
        count = len(self.questions)
        dims = {item.dimension for item in self.questions}
        if count >= len(INTERVIEW_DIMENSIONS):
            missing = [dim for dim in INTERVIEW_DIMENSIONS if dim not in dims]
            if missing:
                raise ValueError(f"每个考察维度至少 1 题，缺少维度：{'、'.join(missing)}")
        elif len(dims) < count:
            raise ValueError(
                f"题目数量为 {count} 时需覆盖 {count} 个不同维度（当前仅覆盖 {len(dims)} 个）"
            )
        return self


def build_questions_llm_model(question_count: int) -> type[InterviewQuestionsLLMOutput]:
    """按本次题量动态构造 LLM 输出校验模型：题目数量必须恰好为 question_count，否则校验失败触发重试。"""

    def _check_count(self: InterviewQuestionsLLMOutput) -> InterviewQuestionsLLMOutput:
        actual = len(self.questions)
        if actual != question_count:
            raise ValueError(f"questions 数量必须恰好为 {question_count} 道，实际为 {actual} 道")
        return self

    return create_model(
        f"InterviewQuestionsLLMOutputN{question_count}",
        __base__=InterviewQuestionsLLMOutput,
        __validators__={"check_count": model_validator(mode="after")(_check_count)},
    )


# ---------------------------------------------------------------------------
# AI-INT-02 面试追问
# ---------------------------------------------------------------------------
class InterviewHistoryItem(BaseModel):
    """前序题目问答记录（容错：允许附带 index / dimension 等额外字段）。"""

    model_config = ConfigDict(extra="allow")

    question: str = Field(default="", description="历史题目")
    answer: str = Field(default="", description="历史回答")

    @field_validator("question", "answer", mode="before")
    @classmethod
    def _clean_fields(cls, value: Any) -> str:
        return _clean_text(value)


class InterviewFollowupRequest(ApiRequest):
    """AI-INT-02 追问决策输入：``{question, answer, jobTitle?, history?:[{question, answer}]}``。"""

    question: NonEmptyStr = Field(description="当前题目文本")
    answer: NonEmptyStr = Field(description="候选人本次作答文本")
    jobTitle: str | None = Field(default=None, description="职位名称（可选上下文）")
    history: list[InterviewHistoryItem] | None = Field(default=None, description="前序题目问答（可选）")

    @field_validator("question", "answer", mode="before")
    @classmethod
    def _coerce_text(cls, value: Any) -> Any:
        if isinstance(value, (int, float)) and not isinstance(value, bool):
            return str(value)
        return value

    @field_validator("jobTitle", mode="before")
    @classmethod
    def _coerce_job_title(cls, value: Any) -> str | None:
        return _clean_optional_text(value)

    @field_validator("history", mode="before")
    @classmethod
    def _coerce_history(cls, value: Any) -> Any:
        if value is None:
            return None
        if isinstance(value, dict):
            return [value]
        if not isinstance(value, list):
            return None
        return [item for item in value if isinstance(item, dict)]


class InterviewFollowupLLMOutput(BaseModel):
    """LLM 结构化输出校验：action ∈ {FOLLOW_UP, NEXT}；FOLLOW_UP 时 followupQuestion 必填非空。"""

    action: InterviewFollowupAction = Field(description="FOLLOW_UP 追问 / NEXT 下一题")
    followupQuestion: str | None = Field(default=None, description="追问文本（FOLLOW_UP 时必填）")
    reason: str | None = Field(default=None, description="判定依据（简短中文说明）")

    @field_validator("action", mode="before")
    @classmethod
    def _normalize_action(cls, value: Any) -> Any:
        text = _clean_text(value)
        if not text:
            return value
        key = text.upper().replace(" ", "_").replace("-", "_")
        return _ACTION_ALIASES.get(key) or _ACTION_ALIASES.get(text) or value

    @field_validator("followupQuestion", "reason", mode="before")
    @classmethod
    def _clean_optional(cls, value: Any) -> str | None:
        return _clean_optional_text(value)

    @model_validator(mode="after")
    def _check_followup_question(self) -> "InterviewFollowupLLMOutput":
        if self.action == "FOLLOW_UP":
            if not self.followupQuestion:
                raise ValueError("action 为 FOLLOW_UP 时 followupQuestion 不能为空")
        else:
            # NEXT 时不返回追问文本
            self.followupQuestion = None
        return self


class InterviewFollowupResponse(BaseModel):
    """AI-INT-02 响应：``{action:"FOLLOW_UP"|"NEXT", followupQuestion?, reason?}``。"""

    action: InterviewFollowupAction = Field(description="FOLLOW_UP 追问 / NEXT 进入下一题")
    followupQuestion: str | None = Field(default=None, description="追问文本（FOLLOW_UP 时非空）")
    reason: str | None = Field(default=None, description="判定依据（简短中文说明）")


# ---------------------------------------------------------------------------
# AI-INT-03 作答评分
# ---------------------------------------------------------------------------
class InterviewScoreQuestion(BaseModel):
    """待评分题目（容错：允许附带 difficulty 等额外字段）。"""

    model_config = ConfigDict(extra="allow")

    index: int = Field(default=0, description="题号")
    text: NonEmptyStr = Field(description="题目文本")
    dimension: str | None = Field(default=None, description="考察维度（默认回填到响应 dimension）")

    @field_validator("index", mode="before")
    @classmethod
    def _coerce_idx(cls, value: Any) -> Any:
        return _coerce_index(value)

    @field_validator("text", mode="before")
    @classmethod
    def _coerce_question_text(cls, value: Any) -> Any:
        if isinstance(value, (int, float)) and not isinstance(value, bool):
            return str(value)
        return value

    @field_validator("dimension", mode="before")
    @classmethod
    def _coerce_dimension(cls, value: Any) -> str | None:
        return _clean_optional_text(value)


class InterviewScoreRequest(ApiRequest):
    """AI-INT-03 评分输入：``{question:{index, text, dimension}, answer, followupQuestion?, followupAnswer?}``。"""

    question: InterviewScoreQuestion = Field(description="题目（含考察维度）")
    answer: str = Field(description="候选人主回答文本")
    followupQuestion: str | None = Field(default=None, description="追问题目（可选）")
    followupAnswer: str | None = Field(default=None, description="追问回答（可选）")

    @field_validator("answer", mode="before")
    @classmethod
    def _coerce_answer(cls, value: Any) -> str:
        return _clean_text(value)

    @field_validator("followupQuestion", "followupAnswer", mode="before")
    @classmethod
    def _coerce_optional(cls, value: Any) -> str | None:
        return _clean_optional_text(value)


class InterviewScoreLLMOutput(BaseModel):
    """LLM 结构化输出校验：score 四舍五入并钳制 0-100；comment 必填非空。"""

    score: Score0To100 = Field(description="该题得分 0-100 整数")
    coveredPoints: list[str] = Field(default_factory=list, description="已覆盖的关键要点（最多 8 条）")
    comment: NonEmptyStr = Field(description="中文评语（2-3 句）")

    @field_validator("coveredPoints", mode="before")
    @classmethod
    def _normalize_points(cls, value: Any) -> list[str]:
        return _normalize_text_list(value, limit=8)

    @field_validator("comment", mode="before")
    @classmethod
    def _coerce_comment(cls, value: Any) -> Any:
        if value is None:
            return value
        return _clean_text(value)


class InterviewScoreResponse(BaseModel):
    """AI-INT-03 响应：``{dimension, score, coveredPoints, comment}``。"""

    dimension: str = Field(description="考察维度（默认回填 question.dimension）")
    score: Score0To100 = Field(description="该题得分 0-100 整数")
    coveredPoints: list[str] = Field(default_factory=list, description="已覆盖的关键要点")
    comment: str = Field(description="中文评语")


# ---------------------------------------------------------------------------
# AI-INT-04 评估报告
# ---------------------------------------------------------------------------
class InterviewReportItemScore(BaseModel):
    """逐题评分（来自 AI-INT-03 响应）：``{dimension, score, comment}``。"""

    dimension: str = Field(default="", description="该题考察维度")
    score: Score0To100 = Field(description="该题得分 0-100 整数")
    comment: str = Field(default="", description="该题评语")

    @field_validator("dimension", "comment", mode="before")
    @classmethod
    def _clean_fields(cls, value: Any) -> str:
        return _clean_text(value)


class InterviewReportItem(BaseModel):
    """逐题问答与评分记录（容错：允许附带 coveredPoints 等额外字段）。"""

    model_config = ConfigDict(extra="allow")

    index: int = Field(default=0, description="题号")
    question: NonEmptyStr = Field(description="题目文本")
    dimension: str = Field(default="", description="考察维度")
    answer: str = Field(default="", description="候选人主回答")
    followupQuestion: str | None = Field(default=None, description="追问题目（可选）")
    followupAnswer: str | None = Field(default=None, description="追问回答（可选）")
    score: InterviewReportItemScore = Field(description="该题评分：{dimension, score, comment}")

    @field_validator("index", mode="before")
    @classmethod
    def _coerce_idx(cls, value: Any) -> Any:
        return _coerce_index(value)

    @field_validator("question", mode="before")
    @classmethod
    def _coerce_question(cls, value: Any) -> Any:
        if isinstance(value, (int, float)) and not isinstance(value, bool):
            return str(value)
        return value

    @field_validator("dimension", "answer", mode="before")
    @classmethod
    def _clean_fields(cls, value: Any) -> str:
        return _clean_text(value)

    @field_validator("followupQuestion", "followupAnswer", mode="before")
    @classmethod
    def _clean_optional(cls, value: Any) -> str | None:
        return _clean_optional_text(value)


class InterviewReportRequest(ApiRequest):
    """AI-INT-04 报告输入：``{jobTitle, candidateName?, items:[{index, question, dimension, answer,
    followupQuestion?, followupAnswer?, score:{dimension, score, comment}}]}``。
    """

    jobTitle: NonEmptyStr = Field(description="职位名称")
    candidateName: str | None = Field(default=None, description="候选人姓名（可选）")
    items: list[InterviewReportItem] = Field(min_length=1, description="逐题问答与评分")

    @field_validator("jobTitle", mode="before")
    @classmethod
    def _coerce_job_title(cls, value: Any) -> Any:
        if isinstance(value, (int, float)) and not isinstance(value, bool):
            return str(value)
        return value

    @field_validator("candidateName", mode="before")
    @classmethod
    def _coerce_candidate_name(cls, value: Any) -> str | None:
        return _clean_optional_text(value)


class InterviewDimensionScore(BaseModel):
    """维度平均分（Python 由逐题得分按维度平均四舍五入计算）。"""

    dimension: NonEmptyStr = Field(description="考察维度")
    score: Score0To100 = Field(description="该维度平均分 0-100 整数")


class InterviewReportLLMOutput(BaseModel):
    """LLM 结构化输出校验：strengths / risks / suggestion / summary（综合分与维度分由 Python 计算）。"""

    strengths: list[str] = Field(default_factory=list, description="候选人优势（3-5 条）")
    risks: list[str] = Field(default_factory=list, description="风险与不足（0-4 条）")
    suggestion: InterviewSuggestion = Field(description="录用建议：HIRE / CONSIDER / NO_HIRE")
    summary: NonEmptyStr = Field(description="综合评语（3-5 句）")

    @field_validator("strengths", "risks", mode="before")
    @classmethod
    def _normalize_lists(cls, value: Any) -> list[str]:
        return _normalize_text_list(value, limit=6)

    @field_validator("suggestion", mode="before")
    @classmethod
    def _normalize_suggestion(cls, value: Any) -> Any:
        text = _clean_text(value)
        if not text:
            return value
        key = text.upper().replace(" ", "_").replace("-", "_")
        return _SUGGESTION_ALIASES.get(key) or _SUGGESTION_ALIASES.get(text) or value

    @field_validator("summary", mode="before")
    @classmethod
    def _coerce_summary(cls, value: Any) -> Any:
        if value is None:
            return value
        return _clean_text(value)


class InterviewReportResponse(BaseModel):
    """AI-INT-04 响应：``{overallScore, dimensionScores:[{dimension, score}], strengths, risks,
    suggestion, summary}``。
    """

    overallScore: Score0To100 = Field(description="综合评分 0-100（各题得分平均四舍五入，Python 计算）")
    dimensionScores: list[InterviewDimensionScore] = Field(description="各维度平均分（Python 计算）")
    strengths: list[str] = Field(default_factory=list, description="候选人优势")
    risks: list[str] = Field(default_factory=list, description="风险与不足")
    suggestion: InterviewSuggestion = Field(description="录用建议：HIRE / CONSIDER / NO_HIRE")
    summary: NonEmptyStr = Field(description="综合评语")
