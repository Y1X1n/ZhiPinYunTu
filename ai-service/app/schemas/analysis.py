"""招聘分析洞察（AI-ANL-01）与趋势预测（AI-ANL-02）请求 / 响应模型与 LLM 结构化输出校验模型。

AI-ANL-01（insight）：
- 请求 ``{scope:"HR"|"PLATFORM", stats: object}``：``scope`` 非法 / 缺失、``stats`` 非对象或为空对象
  → 422 ``VALIDATION_ERROR``（requirement=AI-ANL-01）；
- 响应 ``{summary, highlights:[2-5], suggestions:[2-5]}``：中文、简洁可执行，基于 stats 中的真实数字；
- LLM 结构化输出经 pydantic 校验：条目超限截断至 5 条；不足 2 条校验失败，由 ``llm.chat_json``
  带纠错提示重试一次（仍失败 → 502 ``AI_INVALID_OUTPUT``）。

AI-ANL-02（forecast，M8）：
- 请求 ``{scope:"HR"|"PLATFORM", stats: object(非空), horizonDays?: 7-90 默认 30（越界钳制）}``；
- 响应 ``{summary, demandTrend{level,score,reasons}, recruitmentDifficulty{level,score,reasons},
  timeToHire{estimatedDays,rangeMin,rangeMax,basis}, supplyGap{ratio|null,conclusion}, risks, actions}``；
- 服务端规范化：score 钳制 0-100 取整；``rangeMin ≥ 1``、``rangeMax ≥ rangeMin``、
  ``estimatedDays ∈ [rangeMin, rangeMax]``；reasons 2-4 条、risks / actions 2-5 条（超限截断、不足重试）。
"""

from __future__ import annotations

import json
import math
from typing import Any, Literal

from pydantic import BaseModel, ConfigDict, Field, field_validator, model_validator

from app.schemas.common import ApiRequest, NonEmptyStr, Score0To100

# 分析视角（HR 企业招聘数据 / PLATFORM 平台运营数据）
AnalysisScope = Literal["HR", "PLATFORM"]

# highlights / suggestions 条数约束（M3_CONTRACTS §5 AI-ANL-01）
MIN_ANALYSIS_POINTS = 2
MAX_ANALYSIS_POINTS = 5

# 送入模型的 stats JSON 体积上限（超长时裁剪长文本 / 长列表，保留数值指标）
MAX_STATS_JSON_CHARS = 12000


# ---------------------------------------------------------------------------
# 文本 / 对象清洗工具
# ---------------------------------------------------------------------------
def _clean_text(value: Any) -> str:
    """必填文本：None → 空串，数字转字符串，去首尾空白。"""
    if value is None or isinstance(value, bool):
        return ""
    if isinstance(value, str):
        return value.strip()
    if isinstance(value, (int, float)):
        return str(value).strip()
    return ""


def normalize_analysis_points(value: Any, *, limit: int = MAX_ANALYSIS_POINTS) -> list[str]:
    """把 LLM 输出的 highlights / suggestions 归一为去重、非空、最多 limit 条的字符串列表。

    注意：这里只做去空 / 去重 / 截断上限，**不补造条目**；条数不足 2 条由模型校验判定失败并触发重试。
    """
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
            # 容错：模型把条目写成 {"text": "..."} / {"content": "..."} 等对象
            text = ""
            for key in ("text", "point", "content", "description", "value", "desc", "title", "suggestion"):
                candidate = raw.get(key)
                if isinstance(candidate, str) and candidate.strip():
                    text = candidate.strip()
                    break
        else:
            text = _clean_text(raw)
        if text and text not in seen:
            seen.add(text)
            result.append(text)
        if len(result) >= limit:
            break
    return result


def _shrink_json_value(value: Any, *, depth: int = 0) -> Any:
    """递归截断超长字符串与过长列表（保留数值 / 键结构，不补造内容）。"""
    if isinstance(value, str):
        limit = 300 if depth >= 2 else 1200
        return value if len(value) <= limit else value[:limit] + "…"
    if isinstance(value, list):
        return [_shrink_json_value(item, depth=depth + 1) for item in value[:40]]
    if isinstance(value, dict):
        return {str(key): _shrink_json_value(item, depth=depth + 1) for key, item in list(value.items())[:60]}
    return value


def truncate_stats(stats: dict[str, Any]) -> dict[str, Any]:
    """stats 超长时按 JSON 长度上限裁剪（数值指标保持原值；仍超长退化为预览片段）。"""
    serialized = json.dumps(stats, ensure_ascii=False, default=str)
    if len(serialized) <= MAX_STATS_JSON_CHARS:
        return stats
    shrunk = _shrink_json_value(stats)
    if isinstance(shrunk, dict):
        shrunk_serialized = json.dumps(shrunk, ensure_ascii=False, default=str)
        if len(shrunk_serialized) <= MAX_STATS_JSON_CHARS:
            return shrunk
        return {"truncated": True, "preview": shrunk_serialized[:MAX_STATS_JSON_CHARS]}
    return {"truncated": True, "preview": serialized[:MAX_STATS_JSON_CHARS]}


# ---------------------------------------------------------------------------
# 请求模型
# ---------------------------------------------------------------------------
class AnalysisInsightRequest(ApiRequest):
    """AI-ANL-01 分析洞察输入：``{scope:"HR"|"PLATFORM", stats: object}``。"""

    scope: AnalysisScope = Field(description="分析视角：HR（企业招聘数据）/ PLATFORM（平台运营数据）")
    stats: dict[str, Any] = Field(description="平台 / 企业统计数据（对象，不能为空）")

    @field_validator("scope", mode="before")
    @classmethod
    def _strip_scope(cls, value: Any) -> Any:
        return value.strip() if isinstance(value, str) else value

    @field_validator("stats", mode="before")
    @classmethod
    def _check_stats(cls, value: Any) -> Any:
        if not isinstance(value, dict):
            raise ValueError("stats 必须为 JSON 对象")
        if not value:
            raise ValueError("stats 不能为空对象")
        return value


# ---------------------------------------------------------------------------
# LLM 结构化输出校验与响应模型
# ---------------------------------------------------------------------------
class AnalysisInsightLLMOutput(BaseModel):
    """LLM 结构化输出校验：summary 必填非空；highlights / suggestions 各 2-5 条（超限截断、不足重试）。"""

    model_config = ConfigDict(extra="ignore")

    summary: NonEmptyStr = Field(description="总体分析（中文，2-4 句，引用 stats 中的真实数字）")
    highlights: list[NonEmptyStr] = Field(default_factory=list, description="关键发现（2-5 条）")
    suggestions: list[NonEmptyStr] = Field(default_factory=list, description="可执行建议（2-5 条）")

    @field_validator("summary", mode="before")
    @classmethod
    def _strip_summary(cls, value: Any) -> Any:
        return value.strip() if isinstance(value, str) else value

    @field_validator("highlights", "suggestions", mode="before")
    @classmethod
    def _normalize_points(cls, value: Any) -> list[str]:
        return normalize_analysis_points(value, limit=MAX_ANALYSIS_POINTS)

    @model_validator(mode="after")
    def _check_point_counts(self) -> "AnalysisInsightLLMOutput":
        if len(self.highlights) < MIN_ANALYSIS_POINTS:
            raise ValueError(f"highlights 至少需要 {MIN_ANALYSIS_POINTS} 条（当前 {len(self.highlights)} 条）")
        if len(self.suggestions) < MIN_ANALYSIS_POINTS:
            raise ValueError(f"suggestions 至少需要 {MIN_ANALYSIS_POINTS} 条（当前 {len(self.suggestions)} 条）")
        return self


class AnalysisInsightResponse(BaseModel):
    """AI-ANL-01 响应：``{summary, highlights:[2-5], suggestions:[2-5]}``。"""

    summary: NonEmptyStr = Field(description="总体分析（中文）")
    highlights: list[NonEmptyStr] = Field(
        min_length=MIN_ANALYSIS_POINTS,
        max_length=MAX_ANALYSIS_POINTS,
        description="关键发现（2-5 条）",
    )
    suggestions: list[NonEmptyStr] = Field(
        min_length=MIN_ANALYSIS_POINTS,
        max_length=MAX_ANALYSIS_POINTS,
        description="可执行建议（2-5 条）",
    )


# ===========================================================================
# AI-ANL-02 预测分析（forecast）
# ===========================================================================
# 预测周期约束（horizonDays：7-90，默认 30，越界钳制）
DEFAULT_FORECAST_HORIZON_DAYS = 30
MIN_FORECAST_HORIZON_DAYS = 7
MAX_FORECAST_HORIZON_DAYS = 90

# 预测条目约束：reasons 2-4 条；risks / actions 2-5 条（超限截断、不足校验失败重试）
MIN_FORECAST_REASONS = 2
MAX_FORECAST_REASONS = 4

DemandTrendLevel = Literal["RISING", "STABLE", "FALLING"]
RecruitmentDifficultyLevel = Literal["LOW", "MEDIUM", "HIGH"]


def _coerce_int_days(value: Any, *, field_label: str) -> int:
    """把天数字段（整数 / 浮点数 / 数字字符串）归一为整数（四舍五入）；非法值抛 ValueError。"""
    if isinstance(value, bool):
        raise ValueError(f"{field_label} 不能为布尔值")
    if isinstance(value, (int, float)):
        num = float(value)
    elif isinstance(value, str):
        raw = value.strip().rstrip("天").strip()
        try:
            num = float(raw)
        except ValueError as exc:
            raise ValueError(f"{field_label} 必须为数字") from exc
    else:
        raise ValueError(f"{field_label} 必须为数字")
    if math.isnan(num) or math.isinf(num):
        raise ValueError(f"{field_label} 必须为有限数字")
    return int(math.floor(num + 0.5))


def _coerce_optional_ratio(value: Any) -> float | None:
    """供需比容错：None / 空串 / 占位词 → None；数字或数字字符串 → 保留 2 位小数的有限浮点数。"""
    if value is None or isinstance(value, bool):
        return None
    if isinstance(value, (int, float)):
        num = float(value)
    elif isinstance(value, str):
        raw = value.strip()
        if not raw or raw.lower() in {"null", "none", "n/a", "na", "-", "—", "未知"}:
            return None
        try:
            num = float(raw)
        except ValueError:
            return None
    else:
        return None
    if math.isnan(num) or math.isinf(num):
        return None
    return round(num, 2)


def _normalize_level(value: Any) -> Any:
    """等级容错：去空白并转大写（如 "rising " → "RISING"）；非字符串原样交给 Literal 校验。"""
    return value.strip().upper() if isinstance(value, str) else value


class AnalysisForecastRequest(ApiRequest):
    """AI-ANL-02 趋势预测输入：``{scope:"HR"|"PLATFORM", stats: object, horizonDays?: 7-90（默认 30，越界钳制）}``。

    ``scope`` 非法 / 缺失 或 ``stats`` 非对象 / 空对象 → 422 ``VALIDATION_ERROR``；
    ``horizonDays`` 越界自动钳制到 7-90（非整数 → 422）。
    """

    scope: AnalysisScope = Field(description="预测视角：HR（企业招聘数据）/ PLATFORM（平台运营数据）")
    stats: dict[str, Any] = Field(description="平台 / 企业统计数据（对象，不能为空）")
    horizonDays: int = Field(
        default=DEFAULT_FORECAST_HORIZON_DAYS,
        ge=MIN_FORECAST_HORIZON_DAYS,
        le=MAX_FORECAST_HORIZON_DAYS,
        description="预测周期（天，7-90，默认 30，越界自动钳制）",
    )

    @field_validator("scope", mode="before")
    @classmethod
    def _strip_scope(cls, value: Any) -> Any:
        return value.strip() if isinstance(value, str) else value

    @field_validator("stats", mode="before")
    @classmethod
    def _check_stats(cls, value: Any) -> Any:
        if not isinstance(value, dict):
            raise ValueError("stats 必须为 JSON 对象")
        if not value:
            raise ValueError("stats 不能为空对象")
        return value

    @field_validator("horizonDays", mode="before")
    @classmethod
    def _clamp_horizon_days(cls, value: Any) -> int:
        if value is None:
            return DEFAULT_FORECAST_HORIZON_DAYS
        days = _coerce_int_days(value, field_label="horizonDays")
        return max(MIN_FORECAST_HORIZON_DAYS, min(MAX_FORECAST_HORIZON_DAYS, days))


class ForecastDemandTrend(BaseModel):
    """招聘需求趋势：level（RISING / STABLE / FALLING）+ score（0-100 取整）+ reasons（2-4 条，超限截断、不足重试）。"""

    model_config = ConfigDict(extra="ignore")

    level: DemandTrendLevel = Field(description="需求趋势等级：RISING / STABLE / FALLING")
    score: Score0To100 = Field(description="需求趋势得分 0-100 整数（越高表示需求增长动能越强）")
    reasons: list[NonEmptyStr] = Field(default_factory=list, description="判断依据（2-4 条，引用 stats 中的真实数字）")

    @field_validator("level", mode="before")
    @classmethod
    def _normalize_level(cls, value: Any) -> Any:
        return _normalize_level(value)

    @field_validator("reasons", mode="before")
    @classmethod
    def _normalize_reasons(cls, value: Any) -> list[str]:
        return normalize_analysis_points(value, limit=MAX_FORECAST_REASONS)

    @model_validator(mode="after")
    def _check_reason_count(self) -> "ForecastDemandTrend":
        if len(self.reasons) < MIN_FORECAST_REASONS:
            raise ValueError(
                f"demandTrend.reasons 至少需要 {MIN_FORECAST_REASONS} 条（当前 {len(self.reasons)} 条）"
            )
        return self


class ForecastRecruitmentDifficulty(BaseModel):
    """招聘难度：level（LOW / MEDIUM / HIGH）+ score（0-100 取整）+ reasons（2-4 条，超限截断、不足重试）。"""

    model_config = ConfigDict(extra="ignore")

    level: RecruitmentDifficultyLevel = Field(description="招聘难度等级：LOW / MEDIUM / HIGH")
    score: Score0To100 = Field(description="招聘难度得分 0-100 整数（越高表示招聘难度越大）")
    reasons: list[NonEmptyStr] = Field(default_factory=list, description="判断依据（2-4 条，引用 stats 中的真实数字）")

    @field_validator("level", mode="before")
    @classmethod
    def _normalize_level(cls, value: Any) -> Any:
        return _normalize_level(value)

    @field_validator("reasons", mode="before")
    @classmethod
    def _normalize_reasons(cls, value: Any) -> list[str]:
        return normalize_analysis_points(value, limit=MAX_FORECAST_REASONS)

    @model_validator(mode="after")
    def _check_reason_count(self) -> "ForecastRecruitmentDifficulty":
        if len(self.reasons) < MIN_FORECAST_REASONS:
            raise ValueError(
                f"recruitmentDifficulty.reasons 至少需要 {MIN_FORECAST_REASONS} 条（当前 {len(self.reasons)} 条）"
            )
        return self


class ForecastTimeToHire(BaseModel):
    """预计到岗周期：服务端规范化 ``rangeMin ≥ 1``、``rangeMax ≥ rangeMin``、``estimatedDays ∈ [rangeMin, rangeMax]``。"""

    model_config = ConfigDict(extra="ignore")

    estimatedDays: int = Field(ge=1, description="预计到岗天数（正整数，位于 [rangeMin, rangeMax] 内）")
    rangeMin: int = Field(ge=1, description="区间下限（天，≥1）")
    rangeMax: int = Field(ge=1, description="区间上限（天，≥rangeMin）")
    basis: NonEmptyStr = Field(description="预测依据（引用 stats 中的真实数字或由真实数字直接推算）")

    @model_validator(mode="before")
    @classmethod
    def _normalize_days(cls, data: Any) -> Any:
        if not isinstance(data, dict):
            raise ValueError("timeToHire 必须为对象")
        normalized = dict(data)
        range_min = max(1, _coerce_int_days(normalized.get("rangeMin"), field_label="timeToHire.rangeMin"))
        range_max = max(range_min, _coerce_int_days(normalized.get("rangeMax"), field_label="timeToHire.rangeMax"))
        estimated = _coerce_int_days(normalized.get("estimatedDays"), field_label="timeToHire.estimatedDays")
        normalized["rangeMin"] = range_min
        normalized["rangeMax"] = range_max
        normalized["estimatedDays"] = min(max(estimated, range_min), range_max)
        return normalized


class ForecastSupplyGap(BaseModel):
    """供需缺口：``ratio`` 可空（数据不足时为 null）；``conclusion`` 结论必填。"""

    model_config = ConfigDict(extra="ignore")

    ratio: float | None = Field(default=None, description="供需比（人才供给 ÷ 职位需求；数据不足时为 null）")
    conclusion: NonEmptyStr = Field(description="供需缺口结论（引用 stats 中的真实数字）")

    @field_validator("ratio", mode="before")
    @classmethod
    def _coerce_ratio(cls, value: Any) -> float | None:
        return _coerce_optional_ratio(value)


class AnalysisForecastLLMOutput(BaseModel):
    """LLM 结构化输出校验：各字段规范化后校验；条数不足 / 等级非法等校验失败由 chat_json 纠错重试一次。"""

    model_config = ConfigDict(extra="ignore")

    summary: NonEmptyStr = Field(description="总体预测结论（中文，2-4 句，引用 stats 中的真实数字）")
    demandTrend: ForecastDemandTrend = Field(description="招聘需求趋势预测")
    recruitmentDifficulty: ForecastRecruitmentDifficulty = Field(description="招聘难度预测")
    timeToHire: ForecastTimeToHire = Field(description="预计到岗周期")
    supplyGap: ForecastSupplyGap = Field(description="供需缺口")
    risks: list[NonEmptyStr] = Field(default_factory=list, description="风险提示（2-5 条）")
    actions: list[NonEmptyStr] = Field(default_factory=list, description="可执行建议（2-5 条）")

    @field_validator("summary", mode="before")
    @classmethod
    def _strip_summary(cls, value: Any) -> Any:
        return value.strip() if isinstance(value, str) else value

    @field_validator("risks", "actions", mode="before")
    @classmethod
    def _normalize_lists(cls, value: Any) -> list[str]:
        return normalize_analysis_points(value, limit=MAX_ANALYSIS_POINTS)

    @model_validator(mode="after")
    def _check_list_counts(self) -> "AnalysisForecastLLMOutput":
        if len(self.risks) < MIN_ANALYSIS_POINTS:
            raise ValueError(f"risks 至少需要 {MIN_ANALYSIS_POINTS} 条（当前 {len(self.risks)} 条）")
        if len(self.actions) < MIN_ANALYSIS_POINTS:
            raise ValueError(f"actions 至少需要 {MIN_ANALYSIS_POINTS} 条（当前 {len(self.actions)} 条）")
        return self


class AnalysisForecastResponse(BaseModel):
    """AI-ANL-02 响应：``{summary, demandTrend, recruitmentDifficulty, timeToHire, supplyGap, risks, actions}``。

    注意：``supplyGap.ratio`` 允许为 null，路由不使用 ``response_model_exclude_none`` 以保留该字段。
    """

    summary: NonEmptyStr = Field(description="总体预测结论（中文）")
    demandTrend: ForecastDemandTrend = Field(description="招聘需求趋势预测")
    recruitmentDifficulty: ForecastRecruitmentDifficulty = Field(description="招聘难度预测")
    timeToHire: ForecastTimeToHire = Field(description="预计到岗周期")
    supplyGap: ForecastSupplyGap = Field(description="供需缺口")
    risks: list[NonEmptyStr] = Field(
        min_length=MIN_ANALYSIS_POINTS,
        max_length=MAX_ANALYSIS_POINTS,
        description="风险提示（2-5 条）",
    )
    actions: list[NonEmptyStr] = Field(
        min_length=MIN_ANALYSIS_POINTS,
        max_length=MAX_ANALYSIS_POINTS,
        description="可执行建议（2-5 条）",
    )
