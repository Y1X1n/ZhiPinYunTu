"""简历解析（AI-PRS-01）与简历诊断（AI-PRS-02）请求 / 响应模型。

解析字段结构对齐 docs/M1_CONTRACTS.md §5 简历文档与 §8 AI-PRS-01 响应：
``{parsed: {basic, intent, educations, experiences, projects, skills, selfEvaluation}}``；
LLM 未提供的字段一律置 null / 空数组，绝不编造个人事实。
"""

from __future__ import annotations

import re
from typing import Annotated, Any, Literal

from pydantic import BaseModel, BeforeValidator, Field, field_validator, model_validator

from app.schemas.common import ApiRequest, NonEmptyStr, Score0To100

# ---------------------------------------------------------------------------
# 字段清洗工具（容错解析 LLM 抽取结果：统一去空白、各种「无意义占位」归 null）
# ---------------------------------------------------------------------------
_NULL_TOKENS = {
    "",
    "null",
    "none",
    "n/a",
    "na",
    "nil",
    "unknown",
    "-",
    "--",
    "—",
    "/",
    "未知",
    "无",
    "暂无",
    "未提供",
    "未填写",
    "不详",
}


def _clean_optional_text(value: Any) -> str | None:
    """清洗可选文本：去首尾空白，占位词 / 空串归 None，数字转字符串。"""
    if value is None or isinstance(value, bool):
        return None
    if isinstance(value, str):
        text = value.strip()
    elif isinstance(value, (int, float)):
        text = str(value).strip()
    else:
        return None
    if text.lower() in _NULL_TOKENS or text in _NULL_TOKENS:
        return None
    return text


_MONEY_NUMBER_RE = re.compile(r"(\d+(?:\.\d+)?)")


def _parse_salary_amount(value: Any) -> int | None:
    """解析期望月薪为整数（元/月）：支持 15000 / "15K" / "1.5万" / "15,000元/月" 等写法。"""
    if value is None or isinstance(value, bool):
        return None
    if isinstance(value, (int, float)):
        return int(round(value)) if value > 0 else None
    if not isinstance(value, str):
        return None
    text = value.strip().lower().replace(",", "").replace("，", "").replace(" ", "")
    if not text or text in _NULL_TOKENS:
        return None
    multiplier = 1.0
    if "万" in text or "w" in text:
        multiplier = 10000.0
    elif "k" in text or "千" in text:
        multiplier = 1000.0
    text = (
        text.replace("万", "")
        .replace("w", "")
        .replace("k", "")
        .replace("千", "")
        .replace("元", "")
        .replace("/月", "")
        .replace("月", "")
    )
    match = _MONEY_NUMBER_RE.search(text)
    if not match:
        return None
    amount = int(round(float(match.group(1)) * multiplier))
    return amount if amount > 0 else None


_DATE_YM_RE = re.compile(r"^(\d{4})-(\d{1,2})$")
_DATE_YMD_RE = re.compile(r"^(\d{4})-(\d{1,2})-(\d{1,2})$")
_PRESENT_TOKENS = {"至今", "现在", "目前", "present", "now", "current", "today"}


def _normalize_date(value: Any) -> str | None:
    """规范化日期为 ``YYYY-MM`` / ``YYYY-MM-DD``；「至今/现在」统一为「至今」；无法识别时保留原文。"""
    text = _clean_optional_text(value)
    if text is None:
        return None
    lowered = text.lower()
    if lowered in _PRESENT_TOKENS or text in _PRESENT_TOKENS:
        return "至今"
    normalized = (
        text.replace("年", "-")
        .replace("月", "")
        .replace(".", "-")
        .replace("/", "-")
        .replace("日", "")
        .strip(" -")
    )
    ymd = _DATE_YMD_RE.match(normalized)
    if ymd:
        return f"{ymd.group(1)}-{int(ymd.group(2)):02d}-{int(ymd.group(3)):02d}"
    ym = _DATE_YM_RE.match(normalized)
    if ym:
        return f"{ym.group(1)}-{int(ym.group(2)):02d}"
    if re.fullmatch(r"\d{4}", normalized):
        return normalized
    return text


_WORK_TYPE_MAP: dict[str, str] = {
    "FULL_TIME": "FULL_TIME",
    "FULL-TIME": "FULL_TIME",
    "FULLTIME": "FULL_TIME",
    "全职": "FULL_TIME",
    "PART_TIME": "PART_TIME",
    "PART-TIME": "PART_TIME",
    "PARTTIME": "PART_TIME",
    "兼职": "PART_TIME",
    "INTERN": "INTERN",
    "INTERNSHIP": "INTERN",
    "实习": "INTERN",
    "实习生": "INTERN",
}


def _normalize_work_type(value: Any) -> str | None:
    text = _clean_optional_text(value)
    if text is None:
        return None
    return _WORK_TYPE_MAP.get(text.upper()) or _WORK_TYPE_MAP.get(text)


_GENDER_MAP: dict[str, str] = {
    "男": "男",
    "男性": "男",
    "MALE": "男",
    "M": "男",
    "女": "女",
    "女性": "女",
    "FEMALE": "女",
    "F": "女",
}


def _normalize_gender(value: Any) -> str | None:
    text = _clean_optional_text(value)
    if text is None:
        return None
    return _GENDER_MAP.get(text.upper()) or _GENDER_MAP.get(text)


def _ensure_dict_list(value: Any) -> list[dict[str, Any]]:
    """把 LLM 输出的数组字段容错为「字典列表」（None → []，单个 dict → [dict]，忽略非字典项）。"""
    if value is None:
        return []
    if isinstance(value, dict):
        return [value]
    if not isinstance(value, list):
        return []
    return [item for item in value if isinstance(item, dict)]


# ---------------------------------------------------------------------------
# AI-PRS-01 简历解析模型
# ---------------------------------------------------------------------------
class ResumeBasicInfo(BaseModel):
    """基本信息（仅原文明确出现时填写，否则 null）。"""

    name: str | None = Field(default=None, description="姓名")
    phone: str | None = Field(default=None, description="手机号")
    email: str | None = Field(default=None, description="邮箱")
    gender: str | None = Field(default=None, description="性别：男 / 女（仅原文明确写出时）")
    birthday: str | None = Field(default=None, description="出生日期（YYYY-MM-DD，仅原文明确写出时）")

    @field_validator("name", mode="before")
    @classmethod
    def _clean_name(cls, value: Any) -> str | None:
        return _clean_optional_text(value)

    @field_validator("phone", mode="before")
    @classmethod
    def _clean_phone(cls, value: Any) -> str | None:
        text = _clean_optional_text(value)
        if text is None:
            return None
        digits = re.sub(r"[^\d+]", "", text)
        return digits or text

    @field_validator("email", mode="before")
    @classmethod
    def _clean_email(cls, value: Any) -> str | None:
        text = _clean_optional_text(value)
        return text.lower() if text else None

    @field_validator("gender", mode="before")
    @classmethod
    def _clean_gender(cls, value: Any) -> str | None:
        return _normalize_gender(value)

    @field_validator("birthday", mode="before")
    @classmethod
    def _clean_birthday(cls, value: Any) -> str | None:
        return _normalize_date(value)


class ResumeIntent(BaseModel):
    """求职意向。"""

    expectedCity: str | None = Field(default=None, description="期望城市")
    expectedCategory: str | None = Field(default=None, description="期望职位 / 岗位方向")
    expectedSalaryMin: int | None = Field(default=None, description="期望月薪下限（元/月）")
    expectedSalaryMax: int | None = Field(default=None, description="期望月薪上限（元/月）")
    workType: str | None = Field(default=None, description="工作类型：FULL_TIME / PART_TIME / INTERN")

    @field_validator("expectedCity", "expectedCategory", mode="before")
    @classmethod
    def _clean_text(cls, value: Any) -> str | None:
        return _clean_optional_text(value)

    @field_validator("expectedSalaryMin", "expectedSalaryMax", mode="before")
    @classmethod
    def _clean_salary(cls, value: Any) -> int | None:
        return _parse_salary_amount(value)

    @field_validator("workType", mode="before")
    @classmethod
    def _clean_work_type(cls, value: Any) -> str | None:
        return _normalize_work_type(value)


class ResumeEducation(BaseModel):
    """教育经历。"""

    school: str | None = Field(default=None, description="学校")
    major: str | None = Field(default=None, description="专业")
    degree: str | None = Field(default=None, description="学历 / 学位（如「本科」「硕士」）")
    startDate: str | None = Field(default=None, description="开始时间（YYYY-MM 或 YYYY-MM-DD）")
    endDate: str | None = Field(default=None, description="结束时间（YYYY-MM 或 YYYY-MM-DD，在读为「至今」）")

    @field_validator("school", "major", "degree", mode="before")
    @classmethod
    def _clean_text(cls, value: Any) -> str | None:
        return _clean_optional_text(value)

    @field_validator("startDate", "endDate", mode="before")
    @classmethod
    def _clean_date(cls, value: Any) -> str | None:
        return _normalize_date(value)


class ResumeExperience(BaseModel):
    """工作 / 实习经历。"""

    company: str | None = Field(default=None, description="公司名称")
    title: str | None = Field(default=None, description="职位 / 岗位")
    startDate: str | None = Field(default=None, description="开始时间（YYYY-MM 或 YYYY-MM-DD）")
    endDate: str | None = Field(default=None, description="结束时间（YYYY-MM 或 YYYY-MM-DD，「至今」表示在职）")
    description: str | None = Field(default=None, description="职责与成果描述")

    @field_validator("company", "title", "description", mode="before")
    @classmethod
    def _clean_text(cls, value: Any) -> str | None:
        return _clean_optional_text(value)

    @field_validator("startDate", "endDate", mode="before")
    @classmethod
    def _clean_date(cls, value: Any) -> str | None:
        return _normalize_date(value)


class ResumeProject(BaseModel):
    """项目经历。"""

    name: str | None = Field(default=None, description="项目名称")
    role: str | None = Field(default=None, description="担任角色")
    startDate: str | None = Field(default=None, description="开始时间（YYYY-MM 或 YYYY-MM-DD）")
    endDate: str | None = Field(default=None, description="结束时间（YYYY-MM 或 YYYY-MM-DD）")
    description: str | None = Field(default=None, description="项目描述与个人贡献")

    @field_validator("name", "role", "description", mode="before")
    @classmethod
    def _clean_text(cls, value: Any) -> str | None:
        return _clean_optional_text(value)

    @field_validator("startDate", "endDate", mode="before")
    @classmethod
    def _clean_date(cls, value: Any) -> str | None:
        return _normalize_date(value)


class ParsedResume(BaseModel):
    """结构化简历字段（与简历文档 / AI-PRS-01 响应 ``parsed`` 结构一致）。"""

    basic: ResumeBasicInfo = Field(default_factory=ResumeBasicInfo, description="基本信息")
    intent: ResumeIntent = Field(default_factory=ResumeIntent, description="求职意向")
    educations: list[ResumeEducation] = Field(default_factory=list, description="教育经历列表")
    experiences: list[ResumeExperience] = Field(default_factory=list, description="工作 / 实习经历列表")
    projects: list[ResumeProject] = Field(default_factory=list, description="项目经历列表")
    skills: list[str] = Field(default_factory=list, description="专业技能标签")
    selfEvaluation: str = Field(default="", description="自我评价（原文，没有则为空字符串）")

    @field_validator("basic", "intent", mode="before")
    @classmethod
    def _default_section(cls, value: Any) -> dict[str, Any]:
        return value if isinstance(value, dict) else {}

    @field_validator("educations", "experiences", "projects", mode="before")
    @classmethod
    def _list_to_dicts(cls, value: Any) -> list[dict[str, Any]]:
        return _ensure_dict_list(value)

    @field_validator("skills", mode="before")
    @classmethod
    def _normalize_skills(cls, value: Any) -> list[str]:
        if value is None:
            return []
        if isinstance(value, str):
            value = re.split(r"[,，、;；\n]+", value)
        if not isinstance(value, list):
            return []
        result: list[str] = []
        seen: set[str] = set()
        for item in value:
            text = _clean_optional_text(item)
            if text and text.lower() not in seen:
                seen.add(text.lower())
                result.append(text)
        return result[:30]

    @field_validator("selfEvaluation", mode="before")
    @classmethod
    def _clean_self_evaluation(cls, value: Any) -> str:
        if value is None:
            return ""
        text = value.strip() if isinstance(value, str) else str(value).strip()
        return "" if text.lower() in ("null", "none", "n/a") else text

    @model_validator(mode="after")
    def _drop_empty_entries(self) -> "ParsedResume":
        """丢弃全空条目（LLM 常见噪声，例如所有字段均为 null 的一条教育经历）。"""
        self.educations = [item for item in self.educations if any(v is not None for v in item.model_dump().values())]
        self.experiences = [item for item in self.experiences if any(v is not None for v in item.model_dump().values())]
        self.projects = [item for item in self.projects if any(v is not None for v in item.model_dump().values())]
        return self


class ResumeParseLLMOutput(BaseModel):
    """AI-PRS-01 LLM 输出校验模型：``{isResume, parsed}``；``isResume=false`` 表示文本不是简历。"""

    isResume: bool = Field(default=True, description="文本是否为简历")
    parsed: ParsedResume = Field(default_factory=ParsedResume, description="抽取出的结构化简历字段")

    @field_validator("isResume", mode="before")
    @classmethod
    def _coerce_bool(cls, value: Any) -> bool:
        if isinstance(value, bool):
            return value
        if isinstance(value, (int, float)):
            return bool(value)
        if isinstance(value, str):
            return value.strip().lower() not in ("false", "no", "0", "否", "不是")
        return True

    @model_validator(mode="before")
    @classmethod
    def _wrap_flat_output(cls, data: Any) -> Any:
        """容错：若模型把 parsed 字段平铺在顶层（缺少 ``parsed`` 键），自动收拢到 ``parsed`` 下。"""
        if isinstance(data, dict) and "parsed" not in data:
            nested_keys = ("basic", "intent", "educations", "experiences", "projects", "skills", "selfEvaluation")
            nested = {key: data[key] for key in nested_keys if key in data}
            if nested:
                rest = {key: value for key, value in data.items() if key not in nested_keys}
                rest["parsed"] = nested
                return rest
        return data


class ResumeParseResponse(BaseModel):
    """AI-PRS-01 响应：``{parsed: {basic, intent, educations, experiences, projects, skills, selfEvaluation}}``。"""

    parsed: ParsedResume = Field(description="结构化简历字段（未提供的字段为 null / 空数组）")


# ---------------------------------------------------------------------------
# AI-PRS-02 简历诊断模型
# ---------------------------------------------------------------------------
def _normalize_severity(value: Any) -> str:
    """把严重程度归一为 HIGH / MEDIUM / LOW（兼容中文与常见别名，未知时按 MEDIUM）。"""
    if isinstance(value, str):
        raw = value.strip()
        mapping = {
            "HIGH": "HIGH",
            "CRITICAL": "HIGH",
            "SEVERE": "HIGH",
            "高": "HIGH",
            "严重": "HIGH",
            "高风险": "HIGH",
            "MEDIUM": "MEDIUM",
            "MID": "MEDIUM",
            "MODERATE": "MEDIUM",
            "中": "MEDIUM",
            "中等": "MEDIUM",
            "中风险": "MEDIUM",
            "LOW": "LOW",
            "MINOR": "LOW",
            "低": "LOW",
            "低风险": "LOW",
        }
        return mapping.get(raw.upper()) or mapping.get(raw) or "MEDIUM"
    return "MEDIUM"


Severity = Annotated[Literal["HIGH", "MEDIUM", "LOW"], BeforeValidator(_normalize_severity)]


class ResumeDiagnoseRequest(ApiRequest):
    """AI-PRS-02 简历诊断输入：``{resume: <在线简历 JSON>}``。"""

    resume: dict[str, Any] = Field(description="在线简历 JSON（结构见 docs/M1_CONTRACTS.md §5）")


def _coerce_field_path(value: Any) -> Any:
    """field 字段容错：缺失 / 空串归为 ``resume``，数组拼接为「a、b」。"""
    if value is None:
        return "resume"
    if isinstance(value, (list, tuple)):
        joined = "、".join(str(item).strip() for item in value if str(item).strip())
        return joined or "resume"
    if isinstance(value, str) and not value.strip():
        return "resume"
    return value


class DiagnoseIssue(BaseModel):
    """简历问题项。"""

    severity: Severity = Field(description="严重程度：HIGH / MEDIUM / LOW")
    field: NonEmptyStr = Field(description="简历字段路径，如 basic.phone / intent.expectedCity / experiences[0].description")
    message: NonEmptyStr = Field(description="问题描述（缺失 / 矛盾 / 冗余 / 表达问题）")

    @field_validator("field", mode="before")
    @classmethod
    def _clean_field(cls, value: Any) -> Any:
        return _coerce_field_path(value)


class DiagnoseSuggestion(BaseModel):
    """简历优化建议项。"""

    field: NonEmptyStr = Field(description="简历字段路径")
    suggestion: NonEmptyStr = Field(description="具体可执行的优化建议")

    @field_validator("field", mode="before")
    @classmethod
    def _clean_field(cls, value: Any) -> Any:
        return _coerce_field_path(value)


class ResumeDiagnoseResponse(BaseModel):
    """AI-PRS-02 响应（同时用作 LLM 结构化输出校验模型）。"""

    completenessScore: Score0To100 = Field(description="简历完整度评分 0-100")
    issues: list[DiagnoseIssue] = Field(default_factory=list, description="问题清单")
    suggestions: list[DiagnoseSuggestion] = Field(default_factory=list, description="优化建议")
    matchAdvice: str = Field(default="", description="求职匹配建议")
    summary: str = Field(default="", description="总体评价")

    @field_validator("issues", "suggestions", mode="before")
    @classmethod
    def _none_to_list(cls, value: Any) -> Any:
        return [] if value is None else value

    @field_validator("matchAdvice", "summary", mode="before")
    @classmethod
    def _none_to_text(cls, value: Any) -> str:
        if value is None:
            return ""
        return str(value).strip()


ResumeDiagnoseLLMOutput = ResumeDiagnoseResponse
