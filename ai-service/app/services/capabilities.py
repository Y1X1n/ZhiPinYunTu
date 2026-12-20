"""M1 六个 AI 能力的编排：版本化提示词 → DeepSeek 结构化调用 → 确定性后处理。

- AI-JOB-01 ``generate_job``：职位基础字段 → 职位描述 + 岗位画像；
- AI-CRC-01 ``check_compliance``：职位内容 → 风险等级 + 命中项 + 摘要；
- AI-MTC-02 ``evaluate_matching``：职位 + 简历 → 5 维度分 + 服务端加权总分 + 理由；
- AI-PRS-02 ``diagnose_resume``：在线简历 → 完整度评分 + 问题 + 建议 + 匹配建议 + 摘要；
- AI-PRS-01 ``parse_resume_text``：附件纯文本 → 结构化简历字段（非简历 → 422 RESUME_PARSE_FAILED）。

约束（PRD 7.5 / NFR-10）：
- 匹配评估剔除性别、年龄、生日、婚育、民族、照片、联系方式等敏感字段，不参与评分；
- 匹配总分由服务端按契约权重（技能 40%、经验 25%、学历 10%、薪资 15%、城市 10%）加权四舍五入，
  缺信息维度统一取中性 60 并在 reason 中说明；
- 异常统一映射为 :class:`app.core.errors.AIError`（LLM 异常 → 504 / 502 / 503）。
"""

from __future__ import annotations

import logging
from decimal import ROUND_HALF_UP, Decimal
from typing import Any

from app.core.errors import AIError, LLMError, to_ai_error
from app.prompts import compliance as compliance_prompts
from app.prompts import job as job_prompts
from app.prompts import matching as matching_prompts
from app.prompts import resume as resume_prompts
from app.schemas.compliance import ComplianceCheckRequest, ComplianceCheckResponse, ComplianceHitItem
from app.schemas.job import JobGenerateRequest, JobGenerateResponse
from app.schemas.matching import (
    MatchingDimensions,
    MatchingEvaluateRequest,
    MatchingEvaluateResponse,
    MatchingJobBrief,
    MatchingLLMOutput,
)
from app.schemas.resume import (
    ResumeDiagnoseRequest,
    ResumeDiagnoseResponse,
    ResumeParseLLMOutput,
    ResumeParseResponse,
)
from app.services.llm import get_llm_client

logger = logging.getLogger("ai_service.capabilities")

# 匹配评估维度权重（M1_CONTRACTS §8）：技能 40%、经验 25%、学历 10%、薪资 15%、城市 10%
MATCHING_WEIGHTS: dict[str, Decimal] = {
    "skill": Decimal("0.40"),
    "experience": Decimal("0.25"),
    "education": Decimal("0.10"),
    "salary": Decimal("0.15"),
    "city": Decimal("0.10"),
}
# 缺信息维度的中性分
NEUTRAL_DIMENSION_SCORE = 60
# 送入解析 LLM 的简历文本上限（控制 token 成本；超长截断）
MAX_RESUME_TEXT_CHARS = 15000

# 匹配评估剔除的敏感 / 无关字段（小写比较，递归移除，NFR-10）
_MATCHING_DROP_KEYS: frozenset[str] = frozenset(
    {
        # 歧视性 / 敏感个人属性
        "gender",
        "sex",
        "birthday",
        "birth",
        "birthdate",
        "age",
        "maritalstatus",
        "marital_status",
        "marital",
        "marriage",
        "ethnicity",
        "ethnic",
        "nation",
        "nationality",
        "religion",
        "photo",
        "photourl",
        "avatar",
        "avatarurl",
        "idcard",
        "idnumber",
        "id_card",
        "id_number",
        "hukou",
        "nativeplace",
        "native_place",
        "health",
        "height",
        "weight",
        # 联系方式与无关元数据
        "phone",
        "mobile",
        "tel",
        "telephone",
        "email",
        "wechat",
        "qq",
        "address",
        "attachment",
        "lastdiagnosis",
        "diagnosedat",
        "userid",
        "isdefault",
        "createdat",
        "updatedat",
        "_id",
        "id",
        "traceid",
        "timeline",
        "resumesnapshot",
    }
)


# ---------------------------------------------------------------------------
# 公共：结构化 LLM 调用（异常统一映射为 AIError）
# ---------------------------------------------------------------------------
async def _call_structured(
    *,
    messages: list[dict[str, str]],
    response_schema: type[Any],
    requirement: str,
    prompt_version: str,
    trace_id: str | None,
    temperature: float,
    max_tokens: int,
) -> dict[str, Any]:
    """调用 DeepSeek 结构化输出；LLM 异常统一映射为带 HTTP 状态的 AIError。"""
    client = get_llm_client()
    try:
        return await client.chat_json(
            messages,
            response_schema=response_schema,
            trace_id=trace_id,
            requirement=requirement,
            prompt_version=prompt_version,
            temperature=temperature,
            max_tokens=max_tokens,
        )
    except LLMError as exc:
        raise to_ai_error(exc, requirement=requirement, trace_id=trace_id) from exc


# ---------------------------------------------------------------------------
# AI-JOB-01 职位描述与画像生成
# ---------------------------------------------------------------------------
async def generate_job(payload: JobGenerateRequest) -> JobGenerateResponse:
    """根据职位基础字段生成完整 JD 与结构化岗位画像（真实调用 DeepSeek）。"""
    data = payload.model_dump(exclude_none=True, exclude={"traceId"})
    messages = job_prompts.build_messages(data)
    raw = await _call_structured(
        messages=messages,
        response_schema=JobGenerateResponse,
        requirement=job_prompts.PROMPT_ID,
        prompt_version=job_prompts.PROMPT_FULL_VERSION,
        trace_id=payload.traceId,
        temperature=0.5,
        max_tokens=2000,
    )
    return JobGenerateResponse.model_validate(raw)


# ---------------------------------------------------------------------------
# AI-CRC-01 内容合规识别
# ---------------------------------------------------------------------------
async def check_compliance(payload: ComplianceCheckRequest) -> ComplianceCheckResponse:
    """识别职位内容违规风险（违禁词 / 虚假高薪 / 歧视性表述 / 传销刷单等），返回风险等级与命中项。"""
    data = payload.model_dump(exclude_none=True, exclude={"traceId"})
    messages = compliance_prompts.build_messages(data)
    raw = await _call_structured(
        messages=messages,
        response_schema=ComplianceCheckResponse,
        requirement=compliance_prompts.PROMPT_ID,
        prompt_version=compliance_prompts.PROMPT_FULL_VERSION,
        trace_id=payload.traceId,
        temperature=0.0,
        max_tokens=800,
    )
    result = ComplianceCheckResponse.model_validate(raw)

    # 归一命中项（去空白、丢弃全空条目）
    hits: list[ComplianceHitItem] = []
    for item in result.hitItems:
        cleaned = ComplianceHitItem(category=item.category, keyword=item.keyword, reason=item.reason)
        if cleaned.category or cleaned.keyword or cleaned.reason:
            hits.append(cleaned)
    result.hitItems = hits

    # 一致性校准：无命中项必为 LOW；有命中项但等级为 LOW 时至少为 MEDIUM（取最高风险原则）
    if not result.hitItems:
        result.riskLevel = "LOW"
    elif result.riskLevel == "LOW":
        result.riskLevel = "MEDIUM"
    return result


# ---------------------------------------------------------------------------
# AI-MTC-02 匹配评估
# ---------------------------------------------------------------------------
def compute_match_score(dimensions: MatchingDimensions) -> int:
    """按契约权重加权计算匹配总分（Decimal 精确计算 + 四舍五入 + 0-100 钳制）。

    权重：技能 40%、经验 25%、学历 10%、薪资 15%、城市 10%。
    """
    weighted = (
        MATCHING_WEIGHTS["skill"] * dimensions.skill
        + MATCHING_WEIGHTS["experience"] * dimensions.experience
        + MATCHING_WEIGHTS["education"] * dimensions.education
        + MATCHING_WEIGHTS["salary"] * dimensions.salary
        + MATCHING_WEIGHTS["city"] * dimensions.city
    )
    rounded = int(weighted.quantize(Decimal("1"), rounding=ROUND_HALF_UP))
    return max(0, min(100, rounded))


def _is_blank(value: Any) -> bool:
    return value is None or (isinstance(value, str) and not value.strip())


def _prune_for_matching(value: Any) -> Any:
    """递归剔除匹配评估不应使用的敏感 / 无关字段与空值。"""
    if isinstance(value, dict):
        result: dict[str, Any] = {}
        for key, item in value.items():
            if str(key).strip().lower() in _MATCHING_DROP_KEYS:
                continue
            pruned = _prune_for_matching(item)
            if pruned is None or pruned == "" or pruned == [] or pruned == {}:
                continue
            result[key] = pruned
        return result
    if isinstance(value, list):
        return [
            pruned
            for pruned in (_prune_for_matching(item) for item in value)
            if pruned is not None and pruned != "" and pruned != [] and pruned != {}
        ]
    return value


def _sanitize_resume_for_matching(resume: dict[str, Any]) -> dict[str, Any]:
    """构造供匹配评估使用的简历视图（剔除性别、年龄、婚育、民族、照片、联系方式等，NFR-10）。"""
    cleaned = _prune_for_matching(resume) if isinstance(resume, dict) else {}
    return cleaned if isinstance(cleaned, dict) else {}


def _resume_intent_value(resume: dict[str, Any], intent: dict[str, Any], key: str) -> Any:
    """读取简历意向字段（优先 intent.*，兼容平铺在顶层的写法）。"""
    value = intent.get(key)
    if value is None:
        value = resume.get(key)
    return value


def _apply_missing_dimension_overrides(
    job: MatchingJobBrief,
    resume: dict[str, Any],
    dimensions: MatchingDimensions,
) -> list[str]:
    """确定性校准：缺信息维度强制取中性 60，并返回需附加到 reason 的说明列表。"""
    notes: list[str] = []
    resume_dict = resume if isinstance(resume, dict) else {}
    raw_intent = resume_dict.get("intent")
    intent: dict[str, Any] = raw_intent if isinstance(raw_intent, dict) else {}

    # 薪资：职位无薪资区间 或 简历无期望薪资
    job_has_salary = job.salaryMin is not None or job.salaryMax is not None
    resume_has_salary = (
        _resume_intent_value(resume_dict, intent, "expectedSalaryMin") is not None
        or _resume_intent_value(resume_dict, intent, "expectedSalaryMax") is not None
    )
    if not job_has_salary or not resume_has_salary:
        missing: list[str] = []
        if not job_has_salary:
            missing.append("职位未提供薪资区间")
        if not resume_has_salary:
            missing.append("简历未填写期望薪资")
        dimensions.salary = NEUTRAL_DIMENSION_SCORE
        notes.append(f"薪资信息缺失（{'、'.join(missing)}），按中性分 {NEUTRAL_DIMENSION_SCORE} 计")

    # 城市：职位无城市 或 简历无期望城市
    job_city = job.city
    resume_city = _resume_intent_value(resume_dict, intent, "expectedCity")
    if _is_blank(job_city) or _is_blank(resume_city):
        missing = []
        if _is_blank(job_city):
            missing.append("职位未提供城市")
        if _is_blank(resume_city):
            missing.append("简历未填写期望城市")
        dimensions.city = NEUTRAL_DIMENSION_SCORE
        notes.append(f"城市信息缺失（{'、'.join(missing)}），按中性分 {NEUTRAL_DIMENSION_SCORE} 计")

    # 学历：职位无学历要求 或 简历无教育经历
    educations = resume_dict.get("educations")
    resume_has_education = isinstance(educations, list) and len(educations) > 0
    if _is_blank(job.education) or not resume_has_education:
        missing = []
        if _is_blank(job.education):
            missing.append("职位未要求学历")
        if not resume_has_education:
            missing.append("简历未填写教育经历")
        dimensions.education = NEUTRAL_DIMENSION_SCORE
        notes.append(f"学历信息缺失（{'、'.join(missing)}），按中性分 {NEUTRAL_DIMENSION_SCORE} 计")

    # 经验：职位无经验要求 或 简历无工作经历
    experiences = resume_dict.get("experiences")
    resume_has_experience = isinstance(experiences, list) and len(experiences) > 0
    if _is_blank(job.experience) or not resume_has_experience:
        missing = []
        if _is_blank(job.experience):
            missing.append("职位未提供经验要求")
        if not resume_has_experience:
            missing.append("简历未填写工作经历")
        dimensions.experience = NEUTRAL_DIMENSION_SCORE
        notes.append(f"经验信息缺失（{'、'.join(missing)}），按中性分 {NEUTRAL_DIMENSION_SCORE} 计")

    return notes


async def evaluate_matching(payload: MatchingEvaluateRequest) -> MatchingEvaluateResponse:
    """评估职位与简历匹配度：LLM 只输出各维度分与理由，总分由服务端按契约权重计算。"""
    job_view = payload.job.model_dump(exclude_none=True)
    resume_view = _sanitize_resume_for_matching(payload.resume)
    messages = matching_prompts.build_messages({"job": job_view, "resume": resume_view})
    raw = await _call_structured(
        messages=messages,
        response_schema=MatchingLLMOutput,
        requirement=matching_prompts.PROMPT_ID,
        prompt_version=matching_prompts.PROMPT_FULL_VERSION,
        trace_id=payload.traceId,
        temperature=0.1,
        max_tokens=1000,
    )
    llm_output = MatchingLLMOutput.model_validate(raw)
    dimensions = llm_output.dimensions.model_copy(deep=True)

    notes = _apply_missing_dimension_overrides(payload.job, payload.resume, dimensions)
    score = compute_match_score(dimensions)

    reason = llm_output.reason.strip()
    if notes:
        reason = f"{reason}\n【系统校准】{'；'.join(notes)}。".strip()

    logger.info(
        "matching_evaluated requirement=%s traceId=%s applicationId=%s score=%d dimensions=%s neutralOverrides=%d",
        matching_prompts.PROMPT_ID,
        payload.traceId or "-",
        payload.applicationId if payload.applicationId is not None else "-",
        score,
        dimensions.model_dump(),
        len(notes),
    )
    return MatchingEvaluateResponse(score=score, dimensions=dimensions, reason=reason)


# ---------------------------------------------------------------------------
# AI-PRS-02 简历诊断
# ---------------------------------------------------------------------------
def _strip_trace_keys(value: Any) -> Any:
    """递归移除 traceId 噪声键（不改变简历其余内容）。"""
    if isinstance(value, dict):
        return {k: _strip_trace_keys(v) for k, v in value.items() if str(k).lower() != "traceid"}
    if isinstance(value, list):
        return [_strip_trace_keys(item) for item in value]
    return value


async def diagnose_resume(payload: ResumeDiagnoseRequest) -> ResumeDiagnoseResponse:
    """诊断在线简历：完整度评分、问题清单、优化建议、求职匹配建议与总体评价。"""
    resume_view = _strip_trace_keys(payload.resume)
    messages = resume_prompts.build_diagnose_messages({"resume": resume_view})
    raw = await _call_structured(
        messages=messages,
        response_schema=ResumeDiagnoseResponse,
        requirement=resume_prompts.DIAGNOSE_PROMPT_ID,
        prompt_version=resume_prompts.DIAGNOSE_PROMPT_FULL_VERSION,
        trace_id=payload.traceId,
        temperature=0.3,
        max_tokens=1800,
    )
    return ResumeDiagnoseResponse.model_validate(raw)


# ---------------------------------------------------------------------------
# AI-PRS-01 附件简历解析（文本 → 结构化字段）
# ---------------------------------------------------------------------------
async def parse_resume_text(text: str, *, trace_id: str | None = None) -> ResumeParseResponse:
    """由抽取出的简历纯文本调用 LLM 抽取结构化字段；非简历内容抛 422 RESUME_PARSE_FAILED。"""
    cleaned = (text or "").strip()
    if len(cleaned) > MAX_RESUME_TEXT_CHARS:
        cleaned = cleaned[:MAX_RESUME_TEXT_CHARS]
    messages = resume_prompts.build_parse_messages(cleaned)
    raw = await _call_structured(
        messages=messages,
        response_schema=ResumeParseLLMOutput,
        requirement=resume_prompts.PARSE_PROMPT_ID,
        prompt_version=resume_prompts.PARSE_PROMPT_FULL_VERSION,
        trace_id=trace_id,
        temperature=0.0,
        max_tokens=2500,
    )
    output = ResumeParseLLMOutput.model_validate(raw)
    if not output.isResume:
        raise AIError(
            code="RESUME_PARSE_FAILED",
            message="文件内容不像是简历，请上传包含个人求职信息的简历附件",
            requirement=resume_prompts.PARSE_PROMPT_ID,
            status_code=422,
            trace_id=trace_id,
        )
    return ResumeParseResponse(parsed=output.parsed)
