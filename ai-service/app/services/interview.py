"""AI 面试助手（AI-INT-01~04）能力编排（M2 真实调用 DeepSeek，沿用 ``app/services/llm.py`` 封装）。

- AI-INT-01 ``generate_questions``：岗位信息 + 简历快照 + 考察重点 → 恰好 N 道题（题量取 env
  ``INTERVIEW_QUESTION_COUNT``，3-8 默认 5），覆盖 4 个固定考察维度；index 由服务端按顺序重排（0..N-1）；
- AI-INT-02 ``decide_followup``：题目 + 回答（+ 历史） → FOLLOW_UP（追问文本必填）/ NEXT；
- AI-INT-03 ``score_answer``：题目 + 回答（+ 追问） → 0-100 整数分 + 要点覆盖 + 评语（dimension 默认回填 question.dimension）；
- AI-INT-04 ``generate_report``：逐题问答与评分 → **Python 确定性计算** overallScore（各题得分平均四舍五入）
  与 dimensionScores（按维度平均四舍五入）；strengths / risks / suggestion / summary 由 LLM 生成，
  suggestion 枚举校验失败自动重试。

约束（PRD 7.5 / NFR-10）：送入模型的简历先剔除性别、年龄、婚育、民族、宗教、健康、联系方式等敏感字段
（复用匹配评估的清洗逻辑），所有提示词均禁止询问或评价与岗位无关的敏感个人信息；
异常统一映射为 :class:`app.core.errors.AIError`（LLM 异常 → 504 / 502 / 503）。
"""

from __future__ import annotations

import logging
from decimal import ROUND_HALF_UP, Decimal
from typing import Any

from app.core.config import get_settings
from app.core.errors import LLMError, to_ai_error
from app.prompts import interview as interview_prompts
from app.schemas.common import clamp_score_0_100
from app.schemas.interview import (
    DEFAULT_DIMENSION,
    INTERVIEW_DIMENSIONS,
    InterviewDimensionScore,
    InterviewFollowupLLMOutput,
    InterviewFollowupRequest,
    InterviewFollowupResponse,
    InterviewQuestion,
    InterviewQuestionsRequest,
    InterviewQuestionsResponse,
    InterviewReportItem,
    InterviewReportLLMOutput,
    InterviewReportRequest,
    InterviewReportResponse,
    InterviewScoreLLMOutput,
    InterviewScoreRequest,
    InterviewScoreResponse,
    _truncate_resume_payload,
    build_questions_llm_model,
)
from app.services.capabilities import _sanitize_resume_for_matching
from app.services.llm import get_llm_client

logger = logging.getLogger("ai_service.interview")

# 送入模型的历史 / 问答文本上限（控制 token 成本；超长截断）
MAX_HISTORY_ITEMS = 4
MAX_HISTORY_QUESTION_CHARS = 300
MAX_HISTORY_ANSWER_CHARS = 600
MAX_QUESTION_CHARS = 2000
MAX_ANSWER_CHARS = 6000

# 报告维度兜底（score.dimension 与 item.dimension 均为空时）
FALLBACK_REPORT_DIMENSION = "综合能力"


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
# AI-INT-01 面试出题
# ---------------------------------------------------------------------------
async def generate_questions(payload: InterviewQuestionsRequest) -> InterviewQuestionsResponse:
    """根据岗位信息、简历快照与考察重点生成 N 道结构化面试题（真实调用 DeepSeek）。"""
    question_count = get_settings().interview_question_count
    job_view = payload.job.model_dump(exclude_none=True)
    # NFR-10：简历先剔除性别、年龄、婚育、民族、宗教、联系方式等敏感 / 无关字段
    resume_view = _truncate_resume_payload(_sanitize_resume_for_matching(payload.resume))
    data: dict[str, Any] = {"job": job_view, "resume": resume_view}
    if payload.focus:
        data["focus"] = payload.focus

    messages = interview_prompts.build_questions_messages(data, question_count=question_count)
    schema = build_questions_llm_model(question_count)
    raw = await _call_structured(
        messages=messages,
        response_schema=schema,
        requirement=interview_prompts.QUESTIONS_PROMPT_ID,
        prompt_version=interview_prompts.QUESTIONS_PROMPT_FULL_VERSION,
        trace_id=payload.traceId,
        temperature=0.5,
        max_tokens=2400,
    )
    llm_output = schema.model_validate(raw)
    # index 由服务端按顺序连续重排（0..N-1），不信任模型给出的 index
    questions = [
        InterviewQuestion(
            index=index,
            text=item.text,
            dimension=item.dimension,
            difficulty=item.difficulty,
        )
        for index, item in enumerate(llm_output.questions)
    ]
    logger.info(
        "interview_questions_generated requirement=%s traceId=%s count=%d dimensions=%s",
        interview_prompts.QUESTIONS_PROMPT_ID,
        payload.traceId or "-",
        len(questions),
        [question.dimension for question in questions],
    )
    return InterviewQuestionsResponse(questions=questions)


# ---------------------------------------------------------------------------
# AI-INT-02 面试追问
# ---------------------------------------------------------------------------
def _sanitize_history(payload: InterviewFollowupRequest) -> list[dict[str, Any]]:
    """整理前序问答历史（取最近若干条并截断长文本；保留追问 / 维度等上下文）。"""
    history_view: list[dict[str, Any]] = []
    for item in (payload.history or [])[-MAX_HISTORY_ITEMS:]:
        dumped = item.model_dump(exclude_none=True)
        question_text = str(dumped.pop("question", "") or "").strip()[:MAX_HISTORY_QUESTION_CHARS]
        answer_text = str(dumped.pop("answer", "") or "").strip()[:MAX_HISTORY_ANSWER_CHARS]
        if not question_text and not answer_text:
            continue
        entry: dict[str, Any] = {"question": question_text, "answer": answer_text}
        for key in ("followupQuestion", "followupAnswer", "dimension", "index"):
            if key in dumped and dumped[key] not in (None, ""):
                value = dumped[key]
                entry[key] = str(value)[:MAX_HISTORY_ANSWER_CHARS] if isinstance(value, str) else value
        history_view.append(entry)
    return history_view


async def decide_followup(payload: InterviewFollowupRequest) -> InterviewFollowupResponse:
    """判断是否需要针对候选人回答提 1 个追问（FOLLOW_UP）或进入下一题（NEXT）。"""
    history_view = _sanitize_history(payload)
    data: dict[str, Any] = {
        "question": payload.question[:MAX_QUESTION_CHARS],
        "answer": payload.answer[:MAX_ANSWER_CHARS],
    }
    if payload.jobTitle:
        data["jobTitle"] = payload.jobTitle
    if history_view:
        data["history"] = history_view

    messages = interview_prompts.build_followup_messages(data)
    raw = await _call_structured(
        messages=messages,
        response_schema=InterviewFollowupLLMOutput,
        requirement=interview_prompts.FOLLOWUP_PROMPT_ID,
        prompt_version=interview_prompts.FOLLOWUP_PROMPT_FULL_VERSION,
        trace_id=payload.traceId,
        temperature=0.1,
        max_tokens=500,
    )
    llm_output = InterviewFollowupLLMOutput.model_validate(raw)
    logger.info(
        "interview_followup_decided requirement=%s traceId=%s action=%s hasFollowup=%s",
        interview_prompts.FOLLOWUP_PROMPT_ID,
        payload.traceId or "-",
        llm_output.action,
        bool(llm_output.followupQuestion),
    )
    return InterviewFollowupResponse(
        action=llm_output.action,
        followupQuestion=llm_output.followupQuestion,
        reason=llm_output.reason,
    )


# ---------------------------------------------------------------------------
# AI-INT-03 作答评分
# ---------------------------------------------------------------------------
async def score_answer(payload: InterviewScoreRequest) -> InterviewScoreResponse:
    """对单道题的作答（含可选追问回答）评分：0-100 整数分 + 已覆盖要点 + 中文评语。"""
    question = payload.question
    # dimension 默认回填 question.dimension；缺失时兜底为「专业能力」
    dimension = (question.dimension or "").strip() or DEFAULT_DIMENSION
    answer = payload.answer.strip()
    followup_question = (payload.followupQuestion or "").strip() or None
    followup_answer = (payload.followupAnswer or "").strip() or None

    if not answer and not followup_answer:
        # 未作答：确定性给 0 分（不调用 LLM，避免编造评语）
        logger.info(
            "interview_answer_scored requirement=%s traceId=%s index=%s dimension=%s score=0 empty=true",
            interview_prompts.SCORE_PROMPT_ID,
            payload.traceId or "-",
            question.index,
            dimension,
        )
        return InterviewScoreResponse(
            dimension=dimension,
            score=0,
            coveredPoints=[],
            comment="候选人未作答，无法评估该题掌握情况。",
        )

    data: dict[str, Any] = {
        "question": {"index": question.index, "text": question.text[:MAX_QUESTION_CHARS], "dimension": dimension},
        "answer": answer[:MAX_ANSWER_CHARS],
    }
    if followup_question:
        data["followupQuestion"] = followup_question[:MAX_QUESTION_CHARS]
    if followup_answer:
        data["followupAnswer"] = followup_answer[:MAX_ANSWER_CHARS]

    messages = interview_prompts.build_score_messages(data)
    raw = await _call_structured(
        messages=messages,
        response_schema=InterviewScoreLLMOutput,
        requirement=interview_prompts.SCORE_PROMPT_ID,
        prompt_version=interview_prompts.SCORE_PROMPT_FULL_VERSION,
        trace_id=payload.traceId,
        temperature=0.1,
        max_tokens=700,
    )
    llm_output = InterviewScoreLLMOutput.model_validate(raw)
    score = clamp_score_0_100(llm_output.score)
    logger.info(
        "interview_answer_scored requirement=%s traceId=%s index=%s dimension=%s score=%d covered=%d",
        interview_prompts.SCORE_PROMPT_ID,
        payload.traceId or "-",
        question.index,
        dimension,
        score,
        len(llm_output.coveredPoints),
    )
    return InterviewScoreResponse(
        dimension=dimension,
        score=score,
        coveredPoints=llm_output.coveredPoints,
        comment=llm_output.comment,
    )


# ---------------------------------------------------------------------------
# AI-INT-04 评估报告
# ---------------------------------------------------------------------------
def _round_average(scores: list[int]) -> int:
    """平均值四舍五入（Decimal ROUND_HALF_UP）并钳制到 0-100。"""
    if not scores:
        return 0
    average = Decimal(sum(scores)) / Decimal(len(scores))
    rounded = int(average.quantize(Decimal("1"), rounding=ROUND_HALF_UP))
    return max(0, min(100, rounded))


def _item_dimension(item: InterviewReportItem) -> str:
    """逐题维度：优先 score.dimension，其次 item.dimension，最后兜底「综合能力」。"""
    return item.score.dimension.strip() or item.dimension.strip() or FALLBACK_REPORT_DIMENSION


def compute_report_scores(items: list[InterviewReportItem]) -> tuple[int, list[InterviewDimensionScore]]:
    """确定性计算综合评分与维度平均分（不依赖 LLM）。

    - overallScore = 各 item.score.score 的算术平均四舍五入（ROUND_HALF_UP）；
    - dimensionScores = 按维度（score.dimension 优先）分组求平均四舍五入；
      已知维度按固定顺序（专业能力 / 经验匹配 / 沟通表达 / 逻辑思维）排列，其余维度按出现顺序追加。
    """
    overall_score = _round_average([item.score.score for item in items])
    grouped: dict[str, list[int]] = {}
    for item in items:
        grouped.setdefault(_item_dimension(item), []).append(item.score.score)
    ordered = [dim for dim in INTERVIEW_DIMENSIONS if dim in grouped] + [
        dim for dim in grouped if dim not in INTERVIEW_DIMENSIONS
    ]
    dimension_scores = [
        InterviewDimensionScore(dimension=dim, score=_round_average(grouped[dim])) for dim in ordered
    ]
    return overall_score, dimension_scores


async def generate_report(payload: InterviewReportRequest) -> InterviewReportResponse:
    """生成面试评估报告：综合分 / 维度分由 Python 计算，优势 / 风险 / 建议 / 评语由 LLM 生成。"""
    overall_score, dimension_scores = compute_report_scores(payload.items)

    items_view: list[dict[str, Any]] = []
    for item in payload.items:
        score_dimension = _item_dimension(item)
        entry: dict[str, Any] = {
            "index": item.index,
            "question": item.question[:MAX_QUESTION_CHARS],
            "dimension": item.dimension or score_dimension,
            "answer": item.answer[:MAX_ANSWER_CHARS],
            "score": item.score.score,
            "scoreDimension": score_dimension,
            "comment": item.score.comment,
        }
        if item.followupQuestion:
            entry["followupQuestion"] = item.followupQuestion[:MAX_QUESTION_CHARS]
        if item.followupAnswer:
            entry["followupAnswer"] = item.followupAnswer[:MAX_ANSWER_CHARS]
        items_view.append(entry)

    data: dict[str, Any] = {
        "jobTitle": payload.jobTitle,
        "overallScore": overall_score,
        "dimensionScores": [ds.model_dump() for ds in dimension_scores],
        "items": items_view,
    }
    if payload.candidateName:
        data["candidateName"] = payload.candidateName

    messages = interview_prompts.build_report_messages(data)
    raw = await _call_structured(
        messages=messages,
        response_schema=InterviewReportLLMOutput,
        requirement=interview_prompts.REPORT_PROMPT_ID,
        prompt_version=interview_prompts.REPORT_PROMPT_FULL_VERSION,
        trace_id=payload.traceId,
        temperature=0.2,
        max_tokens=1600,
    )
    llm_output = InterviewReportLLMOutput.model_validate(raw)
    logger.info(
        "interview_report_generated requirement=%s traceId=%s overallScore=%d dimensions=%d suggestion=%s",
        interview_prompts.REPORT_PROMPT_ID,
        payload.traceId or "-",
        overall_score,
        len(dimension_scores),
        llm_output.suggestion,
    )
    return InterviewReportResponse(
        overallScore=overall_score,
        dimensionScores=dimension_scores,
        strengths=llm_output.strengths,
        risks=llm_output.risks,
        suggestion=llm_output.suggestion,
        summary=llm_output.summary,
    )
