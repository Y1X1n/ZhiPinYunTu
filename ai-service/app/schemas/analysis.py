"""招聘分析洞察（AI-ANL-01）请求 / 响应模型与 LLM 结构化输出校验模型（M3_CONTRACTS §5）。

- 请求 ``{scope:"HR"|"PLATFORM", stats: object}``：``scope`` 非法 / 缺失、``stats`` 非对象或为空对象
  → 422 ``VALIDATION_ERROR``（requirement=AI-ANL-01）；
- 响应 ``{summary, highlights:[2-5], suggestions:[2-5]}``：中文、简洁可执行，基于 stats 中的真实数字；
- LLM 结构化输出经 pydantic 校验：条目超限截断至 5 条；不足 2 条校验失败，由 ``llm.chat_json``
  带纠错提示重试一次（仍失败 → 502 ``AI_INVALID_OUTPUT``）。
"""

from __future__ import annotations

import json
from typing import Any, Literal

from pydantic import BaseModel, ConfigDict, Field, field_validator, model_validator

from app.schemas.common import ApiRequest, NonEmptyStr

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
