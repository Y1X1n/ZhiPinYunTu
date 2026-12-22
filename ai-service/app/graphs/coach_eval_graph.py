"""识人模拟对练「对练报告评估」LangGraph（AI-CCH-02，`coach_eval_graph`）。

图结构（真实 ``StateGraph`` 编译 + ``add_conditional_edges``）：

    START → prepare_rubrics → assess_dimensions(LLM, temperature=0.1) → evidence_guard
        ├─ repair（有剔除/无效证据且 retryCount==0）→ repair_assessment(LLM 修复 1 次) → evidence_guard
        └─ compute（无新增无效或 retryCount>=1）→ compute_scores（Decimal 确定性算分）→ END

证据守卫与算分规则严格遵循 ``docs/TALENT_CONTRACTS.md`` §6.2：
- 非 MISSING 的 ``quote`` 去首尾空白长度 ≥4 且为 ``turns[turnNo].interviewerText`` 连续子串；
  过滤后无证据则强制降级 ``MISSING`` + ``insufficientEvidence=true``（``anchorLevel`` 保持，得分按 MISSING=0）；
  ``MISSING`` 项 ``evidence`` 强制 ``[]``；漏返 ``checkpointCode`` 由代码补齐默认 ``MISSING``；
- 算分用 ``Decimal`` + ``ROUND_HALF_UP`` 保留 1 位小数，``overallScore`` 用四舍五入后的 ``adjustedScore``
  按 ``Σ(adjustedScore*weight)/Σ(weight)`` 计算，保证 Java 用返回值复算完全一致。
"""

from __future__ import annotations

import operator
from collections import defaultdict
from decimal import Decimal, InvalidOperation, ROUND_HALF_UP
from functools import lru_cache
from typing import Annotated, Any, TypedDict

from langgraph.graph import END, START, StateGraph

from app.prompts.coach_talent import EVAL_PROMPT_FULL_VERSION, EVAL_PROMPT_ID, build_eval_messages
from app.schemas.coach_talent import COVERAGE_STATUSES, CoachEvalLLMOutput

REQUIREMENT = "AI-CCH-02"
PROMPT_VERSION = EVAL_PROMPT_FULL_VERSION

DEFAULT_ANCHOR_LEVEL_SCORES: dict[str, int] = {"1": 20, "2": 40, "3": 60, "4": 80, "5": 100}
DEFAULT_DIMENSION_NAMES: dict[str, str] = {
    "COVERAGE": "岗位考察覆盖与规划",
    "STAR_PROBE": "STAR 追问与证据深挖",
    "QUESTION_QUALITY": "提问质量与节奏把控",
    "ANCHOR_FEEDBACK": "基于锚点的归纳与校准意识",
    "ATTRACTION_COMPLIANCE": "人才吸引沟通与职业合规",
}

_ONE_DECIMAL = Decimal("0.1")


class CoachEvalState(TypedDict, total=False):
    payload: dict[str, Any]
    rubricList: list[dict[str, Any]]
    contextData: dict[str, Any]
    llmOutput: dict[str, Any]
    checkpoints: list[dict[str, Any]]
    strengths: list[str]
    improvementSuggestions: list[dict[str, Any]]
    attractionFeedback: dict[str, Any]
    summary: str
    llmReturnedCodes: list[str]
    overallScore: float
    dimensionScores: list[dict[str, Any]]
    missedCheckpoints: list[dict[str, Any]]
    totalItems: int
    droppedItems: int
    guardInvalid: bool
    guardErrors: list[str]
    warnings: list[str]
    retryCount: int
    visitedNodes: Annotated[list[str], operator.add]


# ---------------------------------------------------------------------------
# 纯工具函数
# ---------------------------------------------------------------------------
def _clean_str(value: Any) -> str:
    if value is None or isinstance(value, bool):
        return ""
    if isinstance(value, str):
        return value.strip()
    if isinstance(value, list):
        parts = [_clean_str(v) for v in value]
        return "；".join(p for p in parts if p)
    if isinstance(value, (int, float)):
        return str(value)
    return ""


def _clean_str_list(value: Any) -> list[str]:
    if isinstance(value, str):
        text = value.strip()
        return [text] if text else []
    if not isinstance(value, list):
        return []
    result: list[str] = []
    seen: set[str] = set()
    for item in value:
        text = _clean_str(item)
        if text and text not in seen:
            seen.add(text)
            result.append(text)
    return result


def _clamp_level(value: Any) -> int:
    try:
        level = int(float(str(value).strip()))
    except (TypeError, ValueError):
        return 1
    return max(1, min(5, level))


def _dedup_rubrics(payload: dict[str, Any]) -> list[dict[str, Any]]:
    seen: set[str] = set()
    result: list[dict[str, Any]] = []
    for item in payload.get("rubricItems") or []:
        if not isinstance(item, dict):
            continue
        code = _clean_str(item.get("checkpointCode"))
        if not code or code in seen:
            continue
        seen.add(code)
        result.append(
            {
                "checkpointCode": code,
                "dimensionCode": _clean_str(item.get("dimensionCode")),
                "label": _clean_str(item.get("label")) or code,
                "itemCode": _clean_str(item.get("itemCode")),
                "content": _clean_str(item.get("content")),
                "anchorLevels": item.get("anchorLevels") if isinstance(item.get("anchorLevels"), dict) else {},
                "weight": item.get("weight"),
            }
        )
    return result


def _to_decimal(value: Any, default: Decimal) -> Decimal:
    try:
        result = Decimal(str(value))
    except (InvalidOperation, ValueError, TypeError):
        return default
    return result if result.is_finite() else default


def _anchor_decimal_map(rule_cfg: dict[str, Any]) -> dict[str, Decimal]:
    merged: dict[str, Decimal] = {k: Decimal(str(v)) for k, v in DEFAULT_ANCHOR_LEVEL_SCORES.items()}
    for key, value in (rule_cfg.get("anchorLevelScores") or {}).items():
        merged[str(key)] = _to_decimal(value, merged.get(str(key), Decimal("0")))
    return merged


def _check_quote(quote: Any, turn_no: Any, turn_map: dict[int, dict[str, Any]]) -> tuple[bool, str, int | None]:
    """quote 去首尾空白长度 ≥4 且为 ``turnMap[turnNo].interviewerText`` 连续子串。"""
    q = _clean_str(quote)
    tn: int | None
    if turn_no is None or isinstance(turn_no, bool):
        tn = None
    else:
        try:
            tn = int(turn_no)
        except (TypeError, ValueError):
            tn = None
    if len(q) < 4 or tn is None:
        return False, q, tn
    turn = turn_map.get(tn)
    if turn is None:
        return False, q, tn
    interviewer_text = str(turn.get("interviewerText") or "")
    return (q in interviewer_text), q, tn


def _has_forbidden(text: str, phrases: list[str]) -> bool:
    return bool(text) and any(p in text for p in phrases)


# ---------------------------------------------------------------------------
# 图节点
# ---------------------------------------------------------------------------
async def prepare_rubrics(state: CoachEvalState) -> dict[str, Any]:
    """整理输入 ``rubricItems`` 分组与评估上下文（不查库、不编造 rubric）。"""
    payload = state.get("payload") or {}
    rule_cfg = payload.get("ruleConfigSnapshot") or {}
    rubric_list = _dedup_rubrics(payload)

    rubric_groups: dict[str, list[str]] = defaultdict(list)
    for item in rubric_list:
        rubric_groups[item["dimensionCode"]].append(item["checkpointCode"])

    anchor_scores_view = {k: str(v) for k, v in DEFAULT_ANCHOR_LEVEL_SCORES.items()}
    for key, value in (rule_cfg.get("anchorLevelScores") or {}).items():
        anchor_scores_view[str(key)] = value

    dim_names_view = dict(DEFAULT_DIMENSION_NAMES)
    for key, value in (rule_cfg.get("dimensionNames") or {}).items():
        if isinstance(value, str) and value.strip():
            dim_names_view[str(key)] = value.strip()

    turns_view = [
        {
            "turnNo": t.get("turnNo"),
            "interviewerText": str(t.get("interviewerText") or ""),
            "candidateText": str(t.get("candidateText") or "")[:2000],
            "candidateQuestion": t.get("candidateQuestion"),
            "ruleTags": t.get("ruleTags") or [],
        }
        for t in (payload.get("turns") or [])
        if isinstance(t, dict)
    ]

    context_data = {
        "scenarioSnapshot": payload.get("scenarioSnapshot") or {},
        "rubricItems": rubric_list,
        "requiredCheckpointCodes": [r["checkpointCode"] for r in rubric_list],
        "rubricGroups": dict(rubric_groups),
        "anchorLevelScores": anchor_scores_view,
        "dimensionNames": dim_names_view,
        "forbiddenLabelPhrases": rule_cfg.get("forbiddenLabelPhrases") or [],
        "turns": turns_view,
    }
    return {
        "rubricList": rubric_list,
        "contextData": context_data,
        "retryCount": int(state.get("retryCount") or 0),
        "visitedNodes": ["prepare_rubrics"],
    }


async def _call_eval_llm(state: CoachEvalState, messages: list[dict[str, str]], node_name: str) -> dict[str, Any]:
    from app.services.coach_talent import _call_structured

    raw = await _call_structured(
        messages=messages,
        response_schema=CoachEvalLLMOutput,
        requirement=REQUIREMENT,
        prompt_version=PROMPT_VERSION,
        trace_id=(state.get("payload") or {}).get("traceId"),
        temperature=0.1,
        max_tokens=8000,
    )
    parsed = CoachEvalLLMOutput.model_validate(raw).model_dump()
    return {
        "llmOutput": parsed,
        "retryCount": int(state.get("retryCount") or 0),
        "visitedNodes": [node_name],
    }


async def assess_dimensions(state: CoachEvalState) -> dict[str, Any]:
    """LLM 逐考察点判级与整体评语（temperature=0.1）。"""
    messages = build_eval_messages(state.get("contextData") or {})
    result = await _call_eval_llm(state, messages, "assess_dimensions")
    result["retryCount"] = 0
    return result


async def repair_assessment(state: CoachEvalState) -> dict[str, Any]:
    """证据守卫发现无效证据且 ``retryCount==0`` 时，带原因重调 LLM 一次。"""
    messages = build_eval_messages(
        state.get("contextData") or {},
        repair_reasons=state.get("guardErrors") or ["证据守卫未通过"],
        previous_output=state.get("llmOutput"),
    )
    result = await _call_eval_llm(state, messages, "repair_assessment")
    result["retryCount"] = int(state.get("retryCount") or 0) + 1
    return result


async def evidence_guard(state: CoachEvalState) -> dict[str, Any]:
    """代码证据守卫：过滤篡改/非逐字 quote、强制降级 MISSING、补齐漏返考察点、剔除规则外编码。"""
    payload = state.get("payload") or {}
    rule_cfg = payload.get("ruleConfigSnapshot") or {}
    rubric_list = state.get("rubricList")
    if rubric_list is None:
        rubric_list = _dedup_rubrics(payload)
    rubric_codes = {r["checkpointCode"] for r in rubric_list}

    turn_map: dict[int, dict[str, Any]] = {}
    for turn in payload.get("turns") or []:
        if isinstance(turn, dict) and turn.get("turnNo") is not None:
            try:
                turn_map[int(turn["turnNo"])] = turn
            except (TypeError, ValueError):
                continue

    forbidden_phrases = [
        p.strip()
        for p in (rule_cfg.get("forbiddenLabelPhrases") or [])
        if isinstance(p, str) and p.strip()
    ]

    llm_out = state.get("llmOutput") or {}
    llm_items = llm_out.get("checkpoints") or []

    llm_by_code: dict[str, dict[str, Any]] = {}
    unknown_codes: list[str] = []
    errors_for_repair: list[str] = []
    warnings: list[str] = []

    for item in llm_items:
        if not isinstance(item, dict):
            continue
        code = _clean_str(item.get("checkpointCode"))
        if not code or code not in rubric_codes:
            unknown_codes.append(code or "(空)")
            warnings.append(f"已忽略评分规则清单外的考察点：{code or '(空)'}")
            errors_for_repair.append(
                f"返回了 rubricItems 之外的 checkpointCode「{code or '(空)'}」，只能返回 requiredCheckpointCodes 中的编码"
            )
            continue
        if code not in llm_by_code:
            llm_by_code[code] = item

    dropped_items = len(unknown_codes)
    has_invalid = dropped_items > 0
    checkpoints: list[dict[str, Any]] = []

    for rubric in rubric_list:
        code = rubric["checkpointCode"]
        dim = rubric["dimensionCode"]
        label = rubric["label"]

        if code not in llm_by_code:
            # 漏返考察点：代码补齐默认 MISSING（不触发 LLM 重试）
            checkpoints.append(
                {
                    "checkpointCode": code,
                    "dimensionCode": dim,
                    "label": label,
                    "coverageStatus": "MISSING",
                    "anchorLevel": 1,
                    "anchorScore": 0.0,
                    "insufficientEvidence": True,
                    "strengths": "",
                    "gaps": "",
                    "evidence": [],
                    "suggestedFollowUp": "",
                }
            )
            warnings.append(f"模型未返回考察点 {code}，已由代码按 MISSING 补齐")
            continue

        item = llm_by_code[code]
        status_raw = _clean_str(item.get("coverageStatus")).upper()
        status = status_raw if status_raw in COVERAGE_STATUSES else "MISSING"
        if status_raw not in COVERAGE_STATUSES:
            has_invalid = True
            dropped_items += 1
            warnings.append(f"考察点 {code} 返回非法 coverageStatus「{status_raw or '(空)'}」，已纠正")
            errors_for_repair.append(
                f"考察点 {code} 的 coverageStatus「{status_raw or '(空)'}」不合法，只能取 MISSING/MENTIONED/PROBED/EVIDENCED"
            )

        anchor_level = _clamp_level(item.get("anchorLevel", 1))
        strengths = _clean_str(item.get("strengths"))
        gaps = _clean_str(item.get("gaps"))
        follow_up = _clean_str(item.get("suggestedFollowUp"))
        insufficient = bool(item.get("insufficientEvidence", False))

        if status == "MISSING":
            # MISSING 项 evidence 强制为 []
            evidence_clean: list[dict[str, Any]] = []
            insufficient = True
        else:
            evidence_clean = []
            bad_quotes_here = 0
            seen_ev: set[tuple[int, str]] = set()
            raw_evidence = item.get("evidence") if isinstance(item.get("evidence"), list) else []
            for ev in raw_evidence:
                ev_dict = ev if isinstance(ev, dict) else {}
                ok, q, tn = _check_quote(ev_dict.get("quote"), ev_dict.get("turnNo"), turn_map)
                if ok and tn is not None:
                    key = (tn, q)
                    if key not in seen_ev:
                        seen_ev.add(key)
                        evidence_clean.append({"turnNo": tn, "quote": q})
                else:
                    bad_quotes_here += 1
                    dropped_items += 1
                    errors_for_repair.append(
                        f"考察点 {code} 的证据 quote「{q[:30]}」（turnNo={ev_dict.get('turnNo')}）未通过逐字校验："
                        "去空白长度须≥4 且必须为对应 turnNo 的 interviewerText 连续子串（禁止引用 candidateText 或自行改写）"
                    )

            if bad_quotes_here:
                has_invalid = True
                warnings.append(f"考察点 {code} 剔除 {bad_quotes_here} 条不合法证据 quote")

            if not evidence_clean:
                # 过滤后无证据 → 强制 MISSING + insufficientEvidence=true，anchorLevel 保持（得分按 MISSING=0）
                status = "MISSING"
                insufficient = True
                has_invalid = True
                if bad_quotes_here == 0:
                    dropped_items += 1
                warnings.append(f"考察点 {code} 过滤后无有效证据，强制降级为 MISSING")
                errors_for_repair.append(
                    f"考察点 {code} 声称 {status_raw} 但过滤后无有效证据已降级为 MISSING；"
                    "若有真实提问请引用 interviewerText 原文（长度≥4），否则保持 MISSING 且 evidence=[]"
                )

        checkpoints.append(
            {
                "checkpointCode": code,
                "dimensionCode": dim,
                "label": label,
                "coverageStatus": status,
                "anchorLevel": anchor_level,
                "anchorScore": 0.0,
                "insufficientEvidence": insufficient,
                "strengths": strengths,
                "gaps": gaps,
                "evidence": evidence_clean,
                "suggestedFollowUp": follow_up,
            }
        )

    # 整体文本清洗（禁用标签词命中仅剔除并记 warning，不触发重试循环）
    strengths_clean = [
        s
        for s in _clean_str_list(llm_out.get("strengths"))
        if not _has_forbidden(s, forbidden_phrases)
    ]

    suggestions_clean: list[dict[str, Any]] = []
    raw_suggestions = llm_out.get("improvementSuggestions") or []
    if isinstance(raw_suggestions, list):
        for sug in raw_suggestions:
            if not isinstance(sug, dict):
                continue
            title = _clean_str(sug.get("title"))
            detail = _clean_str(sug.get("detail"))
            if not title and not detail:
                continue
            if _has_forbidden(title + " " + detail, forbidden_phrases):
                warnings.append(f"改进建议「{title or detail[:20]}」命中禁用标签措辞，已剔除")
                continue
            sug_ev: list[dict[str, Any]] = []
            raw_ev = sug.get("evidence") if isinstance(sug.get("evidence"), list) else []
            for ev in raw_ev:
                ev_dict = ev if isinstance(ev, dict) else {}
                ok, q, tn = _check_quote(ev_dict.get("quote"), ev_dict.get("turnNo"), turn_map)
                if ok and tn is not None:
                    sug_ev.append({"turnNo": tn, "quote": q})
            suggestions_clean.append({"title": title, "detail": detail, "evidence": sug_ev})

    raw_attraction = llm_out.get("attractionFeedback")
    attraction_dict = raw_attraction if isinstance(raw_attraction, dict) else {}
    attraction_clean = {
        "summary": _clean_str(attraction_dict.get("summary")),
        "answeredConcerns": _clean_str_list(attraction_dict.get("answeredConcerns")),
        "unansweredConcerns": _clean_str_list(attraction_dict.get("unansweredConcerns")),
    }

    # 去重 repair 原因（保序），避免修复 prompt 冗长
    seen_err: set[str] = set()
    repair_reasons: list[str] = []
    for err in errors_for_repair:
        if err not in seen_err:
            seen_err.add(err)
            repair_reasons.append(err)

    return {
        "checkpoints": checkpoints,
        "strengths": strengths_clean,
        "improvementSuggestions": suggestions_clean,
        "attractionFeedback": attraction_clean,
        "summary": _clean_str(llm_out.get("summary")),
        "llmReturnedCodes": list(llm_by_code.keys()),
        "totalItems": len(rubric_list),
        "droppedItems": dropped_items,
        "guardInvalid": has_invalid,
        "guardErrors": repair_reasons[:30],
        "warnings": warnings,
        "visitedNodes": ["evidence_guard"],
    }


async def compute_scores(state: CoachEvalState) -> dict[str, Any]:
    """Decimal ``ROUND_HALF_UP`` 确定性算分（Java 可按 ``sum(adjustedScore*weight)/sum(weight)`` 复算核对）。"""
    payload = state.get("payload") or {}
    rule_cfg = payload.get("ruleConfigSnapshot") or {}
    weights = rule_cfg.get("weights") or {}
    if not isinstance(weights, dict):
        weights = {}
    deductions = rule_cfg.get("dimensionDeductions") or {}
    if not isinstance(deductions, dict):
        deductions = {}
    dim_names_cfg = rule_cfg.get("dimensionNames") or {}
    if not isinstance(dim_names_cfg, dict):
        dim_names_cfg = {}

    anchor_map = _anchor_decimal_map(rule_cfg)
    checkpoints: list[dict[str, Any]] = [dict(cp) for cp in (state.get("checkpoints") or [])]
    grouped_scores: dict[str, list[Decimal]] = defaultdict(list)

    for cp in checkpoints:
        level_key = str(_clamp_level(cp.get("anchorLevel", 1)))
        if cp.get("coverageStatus") == "MISSING":
            score_dec = Decimal("0")
        else:
            score_dec = anchor_map.get(level_key, Decimal(str(DEFAULT_ANCHOR_LEVEL_SCORES[level_key])))
        cp["anchorLevel"] = _clamp_level(cp.get("anchorLevel", 1))
        cp["anchorScore"] = float(score_dec)
        grouped_scores[str(cp.get("dimensionCode") or "")].append(score_dec)

    dimension_scores: list[dict[str, Any]] = []
    weighted_sum = Decimal("0")
    weight_total = Decimal("0")

    for dim, weight_value in weights.items():
        scores = grouped_scores.get(str(dim), [])
        if scores:
            raw_dec = (sum(scores, Decimal("0")) / Decimal(len(scores))).quantize(
                _ONE_DECIMAL, rounding=ROUND_HALF_UP
            )
        else:
            raw_dec = Decimal("0.0")
        deduction_dec = _to_decimal(deductions.get(dim, 0), Decimal("0"))
        adjusted_dec = max(Decimal("0.0"), raw_dec - deduction_dec).quantize(
            _ONE_DECIMAL, rounding=ROUND_HALF_UP
        )
        weight_dec = _to_decimal(weight_value, Decimal("0"))

        name_from_cfg = dim_names_cfg.get(dim)
        if isinstance(name_from_cfg, str) and name_from_cfg.strip():
            dim_name = name_from_cfg.strip()
        else:
            dim_name = DEFAULT_DIMENSION_NAMES.get(str(dim), str(dim))

        dimension_scores.append(
            {
                "dimensionCode": str(dim),
                "dimensionName": dim_name,
                "weight": weight_value,
                "rawScore": float(raw_dec),
                "adjustedScore": float(adjusted_dec),
            }
        )
        weighted_sum += adjusted_dec * weight_dec
        weight_total += weight_dec

    if weight_total == 0:
        overall_dec = Decimal("0.0")
    else:
        overall_dec = (weighted_sum / weight_total).quantize(_ONE_DECIMAL, rounding=ROUND_HALF_UP)
    overall_score = float(overall_dec)

    rubric_list = state.get("rubricList")
    if rubric_list is None:
        rubric_list = _dedup_rubrics(payload)
    rubric_by_code = {r["checkpointCode"]: r for r in rubric_list}
    llm_codes = set(state.get("llmReturnedCodes") or [])

    missed: list[dict[str, Any]] = []
    for cp in checkpoints:
        status = cp.get("coverageStatus")
        if status not in ("MISSING", "MENTIONED"):
            continue
        code = cp["checkpointCode"]
        rubric = rubric_by_code.get(code, {})
        reason_type = "MISSING" if status == "MISSING" else "SHALLOW"
        gaps = _clean_str(cp.get("gaps"))
        if reason_type == "MISSING":
            reason = gaps or "本轮对练未触及该考察点，缺少针对该标准的有效提问"
        else:
            reason = gaps or "仅提及该考察点方向，未进一步追问具体行动细节与可验证证据"

        follow_up = _clean_str(cp.get("suggestedFollowUp"))
        content_fallback = _clean_str(rubric.get("content"))
        label_text = _clean_str(cp.get("label")) or code
        if follow_up:
            suggested_question = follow_up
        elif code not in llm_codes and content_fallback:
            # 未在 LLM 返回中的缺失项：用知识条目 content 兜底 suggestedQuestion
            suggested_question = content_fallback
        else:
            suggested_question = (
                f"关于{label_text}，你能否结合一段具体项目或工作案例，"
                "详细说说当时的目标、你的个人分工与关键行动，以及最终取得的结果？"
            )

        missed.append(
            {
                "checkpointCode": code,
                "dimensionCode": cp.get("dimensionCode", ""),
                "label": cp.get("label", ""),
                "reasonType": reason_type,
                "reason": reason,
                "suggestedQuestion": suggested_question,
                "itemCode": rubric.get("itemCode", ""),
            }
        )

    summary = _clean_str(state.get("summary"))
    if not summary:
        missing_count = sum(1 for item in missed if item["reasonType"] == "MISSING")
        shallow_count = sum(1 for item in missed if item["reasonType"] == "SHALLOW")
        summary = (
            f"本次对练综合得分 {overall_dec} 分，共评估 {len(checkpoints)} 个考察点："
            f"未触及 {missing_count} 个、追问深度不足 {shallow_count} 个，"
            "建议结合报告中的遗漏清单与示范追问补强结构化深挖。"
        )

    return {
        "checkpoints": checkpoints,
        "overallScore": overall_score,
        "dimensionScores": dimension_scores,
        "missedCheckpoints": missed,
        "summary": summary,
        "visitedNodes": ["compute_scores"],
    }


def route_after_evidence_guard(state: CoachEvalState) -> str:
    """条件边：有剔除/无效证据且 retryCount==0 → repair_assessment；否则 → compute_scores。"""
    if state.get("guardInvalid") and int(state.get("retryCount") or 0) == 0:
        return "repair"
    return "compute"


# ---------------------------------------------------------------------------
# 图构建与编译缓存
# ---------------------------------------------------------------------------
def build_coach_eval_graph():
    """构建并编译 ``coach_eval_graph``（含条件边）。"""
    builder = StateGraph(CoachEvalState)
    builder.add_node("prepare_rubrics", prepare_rubrics)
    builder.add_node("assess_dimensions", assess_dimensions)
    builder.add_node("evidence_guard", evidence_guard)
    builder.add_node("repair_assessment", repair_assessment)
    builder.add_node("compute_scores", compute_scores)

    builder.add_edge(START, "prepare_rubrics")
    builder.add_edge("prepare_rubrics", "assess_dimensions")
    builder.add_edge("assess_dimensions", "evidence_guard")
    builder.add_conditional_edges(
        "evidence_guard",
        route_after_evidence_guard,
        {
            "repair": "repair_assessment",
            "compute": "compute_scores",
        },
    )
    builder.add_edge("repair_assessment", "evidence_guard")
    builder.add_edge("compute_scores", END)
    return builder.compile()


@lru_cache(maxsize=1)
def get_coach_eval_graph():
    """进程级缓存的已编译 ``coach_eval_graph``（只编译一次）。"""
    return build_coach_eval_graph()


coach_eval_graph = get_coach_eval_graph()
