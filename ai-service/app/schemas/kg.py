"""知识图谱（AI-KG-01 技能图谱构建 / AI-KG-02 图谱关系召回）请求 / 响应与 LLM 结构化输出模型（M4_CONTRACTS §4）。

- 构建请求 ``{type:"JOB"|"RESUME", sourceId, text?, skills?}``：
  ``type`` 非 JOB / RESUME、``sourceId`` 为空（或缺失）、``skills`` 与 ``text`` 同时为空
  → 422 ``VALIDATION_ERROR``（requirement=AI-KG-01）；
- 召回请求 ``{targetType:"RESUME"|"JOB", skills:[...], limit?}``：
  ``targetType`` 非法、``skills`` 为空（或全为空白）→ 422 ``VALIDATION_ERROR``（requirement=AI-KG-02）；
  ``limit`` 默认 10，超界自动钳制到 1-50；
- 响应：构建 ``{type, sourceId, skills:[规范名去重], relationships}``；
  召回 ``{expandedSkills:[...], matches:[{sourceType, sourceId, score, sharedSkills}]}``；
- LLM 结构化输出（pydantic 校验，失败由 ``llm.chat_json`` 带纠错提示重试一次）：
  · 技能归一 ``{"normalized":[{"raw","canonical"}]}``（``KgNormalizeLLMOutput``）；
  · 文本技能抽取 ``{"skills":[...]}``（``KgExtractLLMOutput``，≤ 15 个）。
"""

from __future__ import annotations

import re
from typing import Any, Literal

from pydantic import BaseModel, ConfigDict, Field, field_validator, model_validator

from app.schemas.common import ApiRequest

# 来源 / 目标节点类型：JOB（Job 节点，REQUIRES_SKILL）/ RESUME（Candidate 节点，HAS_SKILL）
KgSourceType = Literal["JOB", "RESUME"]

# 输入约束（控制送入模型的 token 体积与图写入规模）
MAX_KG_INPUT_SKILLS = 50
MAX_KG_SKILL_NAME_CHARS = 60
MAX_KG_BUILD_TEXT_CHARS = 8000
MAX_KG_SOURCE_ID_CHARS = 256
MAX_KG_EXTRACTED_SKILLS = 15
DEFAULT_KG_RECALL_LIMIT = 10
MAX_KG_RECALL_LIMIT = 50

# 抽取结果容错：模型偶尔把技能列表写成逗号 / 顿号 / 分号分隔的字符串
_SKILL_SPLIT_PATTERN = re.compile(r"[,，、;；\n]+")


# ---------------------------------------------------------------------------
# 清洗工具
# ---------------------------------------------------------------------------
def _clean_scalar(value: Any) -> str:
    """把标量转为去首尾空白的字符串（None / bool / 容器 → 空串）。"""
    if value is None or isinstance(value, bool):
        return ""
    if isinstance(value, str):
        return value.strip()
    if isinstance(value, (int, float)):
        return str(value).strip()
    return ""


def _clean_skill_item(value: Any) -> str:
    """单个技能项清洗：字符串 / 数字直接转换；dict 容错取常见键；其余忽略；超长截断。"""
    if isinstance(value, dict):
        for key in ("name", "skill", "canonical", "text", "value", "raw"):
            candidate = _clean_scalar(value.get(key))
            if candidate:
                return candidate[:MAX_KG_SKILL_NAME_CHARS].strip()
        return ""
    return _clean_scalar(value)[:MAX_KG_SKILL_NAME_CHARS].strip()


def normalize_skill_items(value: Any, *, limit: int) -> list[str]:
    """把技能列表归一为去空白、去重（忽略大小写，保留首次出现的大小写）、最多 limit 条的字符串列表。

    仅接受列表 / 元组（或 None → 空列表）；非列表输入返回空列表，由调用方决定是否报错。
    """
    if value is None or not isinstance(value, (list, tuple)):
        return []
    result: list[str] = []
    seen: set[str] = set()
    for item in value:
        text = _clean_skill_item(item)
        if not text:
            continue
        key = text.casefold()
        if key in seen:
            continue
        seen.add(key)
        result.append(text)
        if len(result) >= limit:
            break
    return result


def _split_skill_string(value: str) -> list[str]:
    """把「Java, MySQL、Redis」形态的字符串拆成技能项列表。"""
    return [part.strip() for part in _SKILL_SPLIT_PATTERN.split(value) if part.strip()]


def normalize_extracted_skills(value: Any, *, limit: int = MAX_KG_EXTRACTED_SKILLS) -> list[str]:
    """LLM 文本抽取输出容错归一：列表 / 字符串 / 对象 → 去重技能列表（≤ 15 个）。"""
    if value is None:
        return []
    if isinstance(value, str):
        value = _split_skill_string(value)
    elif isinstance(value, dict):
        value = [value]
    elif not isinstance(value, (list, tuple)):
        return []
    items: list[Any] = []
    for item in value:
        if isinstance(item, str):
            items.extend(_split_skill_string(item))
        else:
            items.append(item)
    return normalize_skill_items(items, limit=limit)


def _clean_source_id(value: Any, *, field_name: str = "sourceId") -> str:
    """来源业务 id：字符串（数字容错转字符串）去空白后必须非空、不过长。"""
    if isinstance(value, bool):
        raise ValueError(f"{field_name} 不能为空")
    if isinstance(value, (int, float)):
        value = str(value)
    if not isinstance(value, str):
        raise ValueError(f"{field_name} 不能为空")
    text = value.strip()
    if not text:
        raise ValueError(f"{field_name} 不能为空")
    if len(text) > MAX_KG_SOURCE_ID_CHARS:
        raise ValueError(f"{field_name} 长度不能超过 {MAX_KG_SOURCE_ID_CHARS} 个字符")
    return text


# ---------------------------------------------------------------------------
# 请求模型
# ---------------------------------------------------------------------------
class KgBuildRequest(ApiRequest):
    """AI-KG-01 技能图谱构建输入：``{type:"JOB"|"RESUME", sourceId, text?, skills?}``。

    - ``type`` 非法 / ``sourceId`` 为空 → 422；``skills`` 与 ``text`` 至少提供一个非空（均为空 → 422）；
    - ``skills`` 非空时对技能做 LLM 归一（不做文本抽取）；``skills`` 为空 / 未提供时从 ``text`` 抽取关键技能；
    - ``skills`` 服务端清洗：去空白、去重（忽略大小写）、最多 50 个；``text`` 超长截断到 8000 字符。
    """

    type: KgSourceType = Field(description="来源类型：JOB（职位，Job 节点）/ RESUME（简历，Candidate 节点）")
    sourceId: str = Field(description="来源业务 id（非空字符串；与 type 共同唯一标识图中实体节点）")
    text: str | None = Field(
        default=None,
        description="职位描述 / 简历文本（skills 未提供时由 LLM 从中抽取 ≤15 个关键技能；超长截断到 8000 字符）",
    )
    skills: list[str] | None = Field(
        default=None,
        description="技能列表（提供时由 LLM 归一为规范技能名；去重后最多 50 个）",
    )

    @field_validator("type", mode="before")
    @classmethod
    def _strip_type(cls, value: Any) -> Any:
        return value.strip() if isinstance(value, str) else value

    @field_validator("sourceId", mode="before")
    @classmethod
    def _clean_source_id(cls, value: Any) -> str:
        return _clean_source_id(value, field_name="sourceId")

    @field_validator("text", mode="before")
    @classmethod
    def _clean_text(cls, value: Any) -> str | None:
        if isinstance(value, bool):
            return None
        if isinstance(value, (int, float)):
            value = str(value)
        if not isinstance(value, str):
            return None
        text = value.strip()
        if not text:
            return None
        return text[:MAX_KG_BUILD_TEXT_CHARS]

    @field_validator("skills", mode="before")
    @classmethod
    def _clean_skills(cls, value: Any) -> list[str] | None:
        if value is None:
            return None
        if not isinstance(value, (list, tuple)):
            raise ValueError("skills 必须为字符串数组")
        cleaned = normalize_skill_items(value, limit=MAX_KG_INPUT_SKILLS)
        return cleaned or None

    @model_validator(mode="after")
    def _require_skills_or_text(self) -> "KgBuildRequest":
        if not self.skills and not self.text:
            raise ValueError("skills 与 text 至少提供一个非空")
        return self


class KgRecallRequest(ApiRequest):
    """AI-KG-02 图谱关系召回输入：``{targetType:"RESUME"|"JOB", skills:[...], limit?}``。

    - ``targetType`` 非法、``skills`` 为空（或全为空白项）→ 422；
    - ``limit`` 默认 10，钳制到 1-50；``skills`` 服务端去重（忽略大小写）、最多 50 个。
    """

    targetType: KgSourceType = Field(description="召回目标节点类型：RESUME（Candidate 节点）/ JOB（Job 节点）")
    skills: list[str] = Field(description="待召回 / 扩展的技能列表（非空；最多 50 个）")
    limit: int = Field(default=DEFAULT_KG_RECALL_LIMIT, description="返回的匹配数量上限（默认 10，最大 50）")

    @field_validator("targetType", mode="before")
    @classmethod
    def _strip_target_type(cls, value: Any) -> Any:
        return value.strip() if isinstance(value, str) else value

    @field_validator("skills", mode="before")
    @classmethod
    def _clean_skills(cls, value: Any) -> list[str]:
        if value is None:
            raise ValueError("skills 不能为空")
        if not isinstance(value, (list, tuple)):
            raise ValueError("skills 必须为字符串数组")
        cleaned = normalize_skill_items(value, limit=MAX_KG_INPUT_SKILLS)
        if not cleaned:
            raise ValueError("skills 不能为空")
        return cleaned

    @field_validator("limit", mode="before")
    @classmethod
    def _coerce_limit(cls, value: Any) -> int:
        if value is None:
            return DEFAULT_KG_RECALL_LIMIT
        if isinstance(value, bool):
            raise ValueError("limit 必须为整数")
        try:
            number = int(value)
        except (TypeError, ValueError) as exc:
            raise ValueError("limit 必须为整数") from exc
        return max(1, min(MAX_KG_RECALL_LIMIT, number))


# ---------------------------------------------------------------------------
# 响应模型
# ---------------------------------------------------------------------------
class KgBuildResponse(BaseModel):
    """AI-KG-01 响应：``{type, sourceId, skills:[规范名去重], relationships}``。"""

    type: KgSourceType = Field(description="来源类型：JOB / RESUME")
    sourceId: str = Field(description="来源业务 id")
    skills: list[str] = Field(default_factory=list, description="规范化后的技能名（去重，保持输入 / 抽取顺序）")
    relationships: int = Field(
        ge=0,
        description="本次写入 / 合并的关系数：来源-技能关系数（len(skills)）+ 同来源技能两两共现关系数",
    )


class KgRecallMatch(BaseModel):
    """AI-KG-02 单条召回结果。"""

    sourceType: KgSourceType = Field(description="命中节点类型：RESUME（Candidate）/ JOB（Job）")
    sourceId: str = Field(description="命中节点业务 id")
    score: float = Field(description="得分 = 直接共享技能数 × 1.0 + RELATED_TO 扩展共享技能数 × 0.5（保留两位小数）")
    sharedSkills: list[str] = Field(default_factory=list, description="直接共享的规范技能名（图内 Skill.name）")


class KgRecallResponse(BaseModel):
    """AI-KG-02 响应：``{expandedSkills, matches}``（matches 按 score DESC，仅 score > 0，最多 limit 条）。"""

    expandedSkills: list[str] = Field(
        default_factory=list,
        description="经 RELATED_TO 一跳扩展出的技能名（不含直接传入 / 归一对齐后的技能本身）",
    )
    matches: list[KgRecallMatch] = Field(default_factory=list, description="按 score DESC 排序的召回结果（仅 score > 0）")


# ---------------------------------------------------------------------------
# LLM 结构化输出校验模型
# ---------------------------------------------------------------------------
class KgNormalizeItem(BaseModel):
    """LLM 技能归一输出的单条映射：``{raw, canonical}``。"""

    model_config = ConfigDict(extra="ignore")

    raw: str = Field(default="", description="输入原文")
    canonical: str = Field(default="", description="规范技能名")

    @field_validator("raw", "canonical", mode="before")
    @classmethod
    def _clean(cls, value: Any) -> str:
        return _clean_scalar(value)


class KgNormalizeLLMOutput(BaseModel):
    """LLM 技能归一输出：``{"normalized":[{"raw","canonical"}]}``（缺 normalized 键视为不合法并重试）。"""

    model_config = ConfigDict(extra="ignore")

    normalized: list[KgNormalizeItem] = Field(description="逐项归一映射（raw → canonical）")

    @field_validator("normalized", mode="before")
    @classmethod
    def _coerce_items(cls, value: Any) -> list[dict[str, str]]:
        """容错：list[dict] 按常见键名取 raw / canonical；list[str] 原样映射；dict 视为 {原词: 规范名} 映射。"""
        if isinstance(value, dict):
            items: list[dict[str, str]] = []
            for raw_key, mapped in value.items():
                if isinstance(mapped, str):
                    items.append({"raw": str(raw_key), "canonical": mapped})
                elif isinstance(mapped, dict):
                    items.append({"raw": str(raw_key), **{str(k): v for k, v in mapped.items() if isinstance(v, str)}})
            return items
        if not isinstance(value, (list, tuple)):
            return []
        result: list[dict[str, str]] = []
        for item in value:
            if isinstance(item, dict):
                raw = ""
                for key in ("raw", "original", "input", "source", "from", "name"):
                    raw = _clean_scalar(item.get(key))
                    if raw:
                        break
                canonical = ""
                for key in ("canonical", "normalized", "standard", "target", "to", "result", "name"):
                    canonical = _clean_scalar(item.get(key))
                    if canonical:
                        break
                result.append({"raw": raw, "canonical": canonical})
            else:
                text = _clean_scalar(item)
                if text:
                    result.append({"raw": text, "canonical": text})
        return result


class KgExtractLLMOutput(BaseModel):
    """LLM 文本技能抽取输出：``{"skills":[...]}``（去重、去空白、最多 15 个；缺 skills 键视为不合法并重试）。"""

    model_config = ConfigDict(extra="ignore")

    skills: list[str] = Field(description="抽取出的关键技能（≤ 15 个，规范写法）")

    @field_validator("skills", mode="before")
    @classmethod
    def _normalize(cls, value: Any) -> list[str]:
        return normalize_extracted_skills(value, limit=MAX_KG_EXTRACTED_SKILLS)
