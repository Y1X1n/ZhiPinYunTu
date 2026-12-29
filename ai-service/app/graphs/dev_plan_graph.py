"""员工发展建议 LangGraph 状态图（AI-DVP-01，`dev_plan_graph`）。

契约依据：docs/TALENT_CONTRACTS.md §6.5、§2.4。

真实 LangGraph 拓扑（编译缓存单例 + 两处 ``add_conditional_edges``）：
- ``START → evidence_gate``：
  - ``level == "INSUFFICIENT"`` → ``build_supplement_guide``（**纯代码，绝不调 LLM**，生成 ≥3 条
    ``{question, purpose}``、3 阶段空 actions、``missingEvidence`` 原样 ``missingItems``）→ ``END``；
  - 其它（``SUFFICIENT`` / ``PARTIAL``）→ ``draft_actions`` → ``action_guard``；
- ``action_guard`` 条件边：有违规且 ``retry_count == 0`` → ``repair_actions``（LLM 重试 1 次）→ ``action_guard``；
  否则 → ``finalize_actions``（固定 3 阶段输出并补齐 action 字段）→ ``END``。
"""

from __future__ import annotations

import copy
import operator
from typing import Any, Annotated, TypedDict

from pydantic import BaseModel
from langgraph.graph import END, START, StateGraph

from app.core.errors import LLMError, to_ai_error
from app.prompts import talent_insight as prompts
from app.schemas.talent_insight import DevPlanLLMOutput
from app.services.llm import get_llm_client

REQUIREMENT = "AI-DVP-01"
PROMPT_VERSION = prompts.DEV_PROMPT_FULL_VERSION

STAGE_LABELS: dict[str, str] = {
    "SHORT_TERM": "短期（0–3个月）",
    "MID_TERM": "中期（3–12个月）",
    "LONG_TERM": "中长期（1–3年）",
}
STAGE_ORDER: tuple[str, ...] = ("SHORT_TERM", "MID_TERM", "LONG_TERM")
STAGE_DEFAULT_DURATION: dict[str, str] = {
    "SHORT_TERM": "0–3个月",
    "MID_TERM": "3–12个月",
    "LONG_TERM": "1–3年",
}
VALID_ACTION_TYPES = frozenset({"TRAINING", "ROTATION", "PROJECT_STRETCH", "MENTORING"})
VALID_EVIDENCE_TYPES = frozenset({"EVAL", "PROJECT", "WISH", "COMPETENCY"})
VALID_EVIDENCE_LEVELS = frozenset({"HIGH", "MEDIUM", "LOW"})


class DevPlanState(TypedDict, total=False):
    request_data: dict[str, Any]
    trace_id: str | None
    evidence_level: str
    missing_evidence: list[dict[str, Any]]
    outcome_type: str
    stages: list[dict[str, Any]]
    discussion_guide: list[dict[str, str]]
    llm_discussion_guide: list[dict[str, str]]
    raw_actions: list[dict[str, Any]]
    guarded_actions: list[dict[str, Any]]
    guard_violations: list[str]
    has_violation: bool
    total_items: int
    dropped_items: int
    retry_count: int
    warnings: list[str]
    visited_nodes: Annotated[list[str], operator.add]


# ---------------------------------------------------------------------------
# 纯函数工具与守卫
# ---------------------------------------------------------------------------


def _as_str(value: Any) -> str:
    if value is None or isinstance(value, bool):
        return ""
    if isinstance(value, str):
        return value
    if isinstance(value, (int, float)):
        return str(value)
    return ""


def _as_llm_dict(raw: Any) -> dict[str, Any]:
    if isinstance(raw, BaseModel):
        return raw.model_dump()
    if isinstance(raw, dict):
        return raw
    return {}


def _add_warning(warnings: list[str], message: str) -> None:
    if message and message not in warnings:
        warnings.append(message)


def empty_stages() -> list[dict[str, Any]]:
    """固定 3 个空阶段对象。"""
    return [{"stage": key, "stageLabel": STAGE_LABELS[key], "actions": []} for key in STAGE_ORDER]


def collect_allowed_evidence(request_data: dict[str, Any]) -> tuple[set[str], dict[str, dict[str, str]]]:
    """收集合法 ``refId`` 集合及默认 ``{type, label}`` 元数据。"""
    ref_ids: set[str] = set()
    meta: dict[str, dict[str, str]] = {}

    def _register(ref_id: Any, default_type: str, label: str) -> None:
        if ref_id is None or isinstance(ref_id, bool):
            return
        text = str(ref_id).strip()
        if not text:
            return
        ref_ids.add(text)
        meta.setdefault(text, {"type": default_type, "label": label or text})

    for item in request_data.get("officialEvaluations") or []:
        if isinstance(item, dict):
            period = _as_str(item.get("periodLabel")).strip()
            _register(item.get("refId"), "EVAL", f"{period} 正式评价" if period else "正式评价")

    for item in request_data.get("projects") or []:
        if isinstance(item, dict):
            name = _as_str(item.get("projectName")).strip() or _as_str(item.get("projectCode")).strip()
            _register(item.get("refId"), "PROJECT", name or "项目经历")

    wish = request_data.get("wish")
    if isinstance(wish, dict) and wish:
        _register(wish.get("refId"), "WISH", "本人发展意愿")

    for item in request_data.get("competencyRequirements") or []:
        if isinstance(item, dict):
            title = (
                _as_str(item.get("title")).strip()
                or _as_str(item.get("itemCode")).strip()
                or _as_str(item.get("dimensionCode")).strip()
            )
            _register(item.get("refId"), "COMPETENCY", title or "岗位胜任标准")

    return ref_ids, meta


def collect_allowed_measures(request_data: dict[str, Any]) -> dict[str, dict[str, Any]]:
    measures: dict[str, dict[str, Any]] = {}
    for item in request_data.get("candidateMeasures") or []:
        if isinstance(item, dict) and item.get("measureId") is not None:
            mid = str(item.get("measureId")).strip()
            if mid:
                measures.setdefault(mid, item)
    return measures


def _extract_actions(raw: dict[str, Any]) -> list[dict[str, Any]]:
    """兼容 ``{"actions":[...]}`` 或 ``{"stages":[{"stage":..., "actions":[...]}]}`` 两种 LLM 返回形态。"""
    direct = raw.get("actions")
    if isinstance(direct, list) and direct:
        return [dict(a) if isinstance(a, dict) else {} for a in direct]
    stages = raw.get("stages")
    flattened: list[dict[str, Any]] = []
    if isinstance(stages, list):
        for st in stages:
            if not isinstance(st, dict):
                continue
            st_name = _as_str(st.get("stage")).strip()
            actions = st.get("actions")
            if isinstance(actions, list):
                for a in actions:
                    if not isinstance(a, dict):
                        flattened.append({})
                        continue
                    item = dict(a)
                    if not item.get("stage") and st_name:
                        item["stage"] = st_name
                    flattened.append(item)
    return flattened


def _extract_guide(raw: dict[str, Any]) -> list[dict[str, str]]:
    raw_guide = raw.get("discussionGuide")
    if isinstance(raw_guide, list):
        guide: list[dict[str, str]] = []
        for item in raw_guide:
            if isinstance(item, dict):
                q = _as_str(item.get("question")).strip()
                p = _as_str(item.get("purpose")).strip()
            else:
                q = _as_str(item).strip()
                p = ""
            if q:
                guide.append({"question": q, "purpose": p or "管理者与员工发展沟通参考问题"})
        return guide
    prompts_list = raw.get("discussionPrompts")
    if isinstance(prompts_list, list):
        result: list[dict[str, str]] = []
        for item in prompts_list:
            q = _as_str(item).strip()
            if q:
                result.append({"question": q, "purpose": "管理者与员工发展沟通参考问题"})
        return result
    return []


def guard_development_actions_pure(
    raw_actions: list[dict[str, Any]],
    request_data: dict[str, Any],
) -> dict[str, Any]:
    """``action_guard`` 确定性规则（返回过滤后动作、违规原因列表与统计）。"""
    measures_by_id = collect_allowed_measures(request_data)
    allowed_measure_ids = set(measures_by_id.keys())
    allowed_ref_ids, ref_meta = collect_allowed_evidence(request_data)

    rule_cfg = request_data.get("ruleConfigSnapshot") if isinstance(request_data.get("ruleConfigSnapshot"), dict) else {}
    forbidden_raw = rule_cfg.get("forbiddenLabelPhrases") if isinstance(rule_cfg, dict) else []
    forbidden_phrases = [str(p) for p in (forbidden_raw or []) if isinstance(p, str) and p.strip()]

    wish = request_data.get("wish") if isinstance(request_data.get("wish"), dict) else {}
    rotation_scope = _as_str(wish.get("rotationScope")).strip().upper()

    clean_actions: list[dict[str, Any]] = []
    violations: list[str] = []
    partial_drops = 0

    for index, action in enumerate(raw_actions or []):
        if not isinstance(action, dict):
            violations.append(f"第 {index + 1} 条建议不是合法对象")
            continue

        # 1) measureId 白名单（不在集合或为 null 剔除）
        raw_mid = action.get("measureId")
        mid = str(raw_mid).strip() if raw_mid is not None and not isinstance(raw_mid, bool) else ""
        if not mid or mid not in allowed_measure_ids:
            violations.append(f"第 {index + 1} 条建议 measureId={mid or 'null'} 不在候选措施集合内")
            continue

        # 2) stage / actionType 枚举
        stage = _as_str(action.get("stage")).strip().upper()
        if stage not in STAGE_LABELS:
            violations.append(f"measureId={mid} 的 stage 非法：{action.get('stage')!r}")
            continue
        action_type = _as_str(action.get("actionType")).strip().upper()
        if action_type not in VALID_ACTION_TYPES:
            violations.append(f"measureId={mid} 的 actionType 非法：{action.get('actionType')!r}")
            continue

        # 3) 意愿边界：NO_ROTATION 拒 ROTATION
        if rotation_scope == "NO_ROTATION" and action_type == "ROTATION":
            violations.append(f"员工意愿 NO_ROTATION，已拒绝 ROTATION 措施（measureId={mid}）")
            continue

        # 4) evidenceRefs 白名单过滤：非空且全部/保留项 ∈ refIds；过滤后为空剔除整条
        refs_raw = action.get("evidenceRefs")
        refs_list = refs_raw if isinstance(refs_raw, list) else []
        clean_refs: list[dict[str, str]] = []
        seen_ref_ids: set[str] = set()
        invalid_ref_count = 0
        for ref in refs_list:
            if isinstance(ref, dict):
                raw_id = ref.get("id") if ref.get("id") is not None else ref.get("refId")
                eid = str(raw_id).strip() if raw_id is not None and not isinstance(raw_id, bool) else ""
                label = _as_str(ref.get("label")).strip()
                etype = _as_str(ref.get("type")).strip().upper()
            else:
                eid = str(ref).strip() if ref is not None and not isinstance(ref, bool) else ""
                label = ""
                etype = ""
            if not eid or eid not in allowed_ref_ids:
                invalid_ref_count += 1
                continue
            meta = ref_meta.get(eid, {})
            clean_type = etype if etype in VALID_EVIDENCE_TYPES else meta.get("type", "EVAL")
            clean_label = label or meta.get("label", eid)
            if eid not in seen_ref_ids:
                seen_ref_ids.add(eid)
                clean_refs.append({"type": clean_type, "id": eid, "label": clean_label})

        if not clean_refs:
            violations.append(f"measureId={mid} 的 evidenceRefs 无有效证据引用，整条剔除")
            continue

        # 5) 反标签禁词（title + rationale + actionDetail 子串匹配）
        title = _as_str(action.get("title")).strip()
        rationale = _as_str(action.get("rationale")).strip()
        action_detail = _as_str(action.get("actionDetail")).strip()
        text_to_check = f"{title} {rationale} {action_detail}"
        hits = [phrase for phrase in forbidden_phrases if phrase in text_to_check]
        if hits:
            violations.append(f"measureId={mid} 命中禁用标签表述：{', '.join(hits)}")
            continue

        if invalid_ref_count > 0:
            partial_drops += invalid_ref_count
            violations.append(f"measureId={mid} 剔除了 {invalid_ref_count} 个无效 evidenceRefs 引用")

        clean_actions.append(
            {
                "stage": stage,
                "actionType": action_type,
                "measureId": mid,
                "title": title,
                "rationale": rationale,
                "evidenceRefs": clean_refs,
                "actionDetail": action_detail,
                "expectedOutcome": _as_str(action.get("expectedOutcome")).strip(),
                "prerequisites": action.get("prerequisites"),
                "durationHint": _as_str(action.get("durationHint")).strip(),
                "reviewMilestone": _as_str(action.get("reviewMilestone")).strip(),
                "evidenceLevel": _as_str(action.get("evidenceLevel")).strip(),
                "riskNote": _as_str(action.get("riskNote")).strip(),
                "actionKey": _as_str(action.get("actionKey")).strip(),
            }
        )

    total_items = len(raw_actions or [])
    dropped_items = total_items - len(clean_actions)
    warnings: list[str] = []
    if dropped_items > 0:
        warnings.append(f"action_guard 剔除 {dropped_items} 条不合规措施建议")
    if partial_drops > 0:
        warnings.append(f"action_guard 过滤 {partial_drops} 个无效证据引用")

    return {
        "guarded_actions": clean_actions,
        "guard_violations": violations,
        "has_violation": bool(violations),
        "total_items": total_items,
        "dropped_items": dropped_items,
        "warnings": warnings,
    }


# ---------------------------------------------------------------------------
# 图节点（async）
# ---------------------------------------------------------------------------


async def evidence_gate(state: DevPlanState) -> dict[str, Any]:
    request_data = state.get("request_data") or {}
    assessment = request_data.get("evidenceAssessment")
    if not isinstance(assessment, dict):
        assessment = {}
    level = _as_str(assessment.get("level")).strip().upper()
    missing_raw = assessment.get("missingItems")
    missing_items = copy.deepcopy(missing_raw) if isinstance(missing_raw, list) else []
    return {
        "evidence_level": level,
        "missing_evidence": missing_items,
        "retry_count": int(state.get("retry_count") or 0),
        "visited_nodes": ["evidence_gate"],
    }


def _route_by_evidence(state: DevPlanState) -> str:
    if state.get("evidence_level") == "INSUFFICIENT":
        return "build_supplement_guide"
    return "draft_actions"


def _targeted_supplement_item(missing: dict[str, Any]) -> dict[str, str]:
    code = _as_str(missing.get("code")).strip()
    label = _as_str(missing.get("label")).strip()
    reason = _as_str(missing.get("reason")).strip()
    hint = _as_str(missing.get("actionHint")).strip()
    label_text = label or code or "待补充材料"
    code_upper = code.upper()

    if "EVAL" in code_upper or "评价" in label_text:
        question = f"针对「{label_text}」，该员工最近一个考核周期的绩效等级、潜力评估与具体工作成果依据是什么？"
        purpose = f"补充已审批正式评价证据（{reason or hint or '当前缺少已确认的历史评价'}）"
    elif "WISH" in code_upper or "意愿" in label_text:
        question = f"关于「{label_text}」，你本人希望的发展方向、目标岗位以及对轮岗/培养方式的偏好和边界是什么？"
        purpose = f"确认本人有效发展意愿，避免替员工做主（{reason or hint or '缺少本人发展意愿确认'}）"
    elif "PROJECT" in code_upper or "项目" in label_text:
        question = f"针对「{label_text}」，过去 12 个月你在哪些重点项目中承担了核心角色？有哪些可核实的交付物或成果？"
        purpose = f"补充已核实项目历练事实（{reason or hint or '当前缺少已核实项目记录'}）"
    elif "COMPETENCY" in code_upper or "胜任" in label_text:
        question = f"对照目标岗位要求，关于「{label_text}」你认为自己目前已具备哪些关键行为表现，哪些仍需提升？"
        purpose = f"补齐岗位胜任标准对照依据（{reason or hint or '缺少目标岗位胜任标准'}）"
    else:
        suffix = f"（补充建议：{hint}）" if hint else ""
        question = f"关于「{label_text}」，目前有哪些已发生的事实、记录或业务表现可以补充说明？{suffix}"
        purpose = f"补齐发展判断证据缺口：{reason or label_text}"

    return {"question": question, "purpose": purpose}


def build_supplement_guide(state: DevPlanState) -> dict[str, Any]:
    """纯代码分支（**绝不调用 LLM**）：生成缺失材料访谈提纲与 3 个空阶段。"""
    missing_items = state.get("missing_evidence") or []
    guide: list[dict[str, str]] = []
    seen_questions: set[str] = set()

    for item in missing_items:
        if not isinstance(item, dict):
            continue
        entry = _targeted_supplement_item(item)
        if entry["question"] not in seen_questions:
            seen_questions.add(entry["question"])
            guide.append(entry)

    # 通用开放式兜底问题：确保 discussionGuide 至少 3 条
    fallback_questions = [
        {
            "question": "过去 12 个月中，你本人主导或深度参与的关键工作与项目有哪些？请具体说明你的个人分工与可核实成果。",
            "purpose": "在正式材料补齐前，通过面谈收集可后续核实的职责与成果事实线索",
        },
        {
            "question": "结合你的兴趣和职业规划，下一阶段你更希望深耕当前专业方向还是拓展新的岗位职责？对培养方式有哪些偏好？",
            "purpose": "了解员工真实发展诉求与培养偏好，为补齐意愿材料提供参考",
        },
        {
            "question": "你认为当前岗位进阶到目标方向最需要补足的能力或经验是什么？希望团队和导师提供哪些具体支持？",
            "purpose": "收集员工自我认知与发展支持需求，作为后续正式评估的沟通输入",
        },
        {
            "question": "上述缺失的正式评价、意愿或项目材料需要经过哪些确认流程？预计何时可以完成补充与核实？",
            "purpose": "明确证据补齐的后续步骤与时间预期，便于安排下一次发展面谈",
        },
    ]
    for entry in fallback_questions:
        if len(guide) >= 3:
            break
        if entry["question"] not in seen_questions:
            seen_questions.add(entry["question"])
            guide.append(entry)

    warnings = list(state.get("warnings") or [])
    _add_warning(warnings, "证据完备度为 INSUFFICIENT：未调用大模型生成具体措施，仅输出补充证据沟通提纲")

    return {
        "outcome_type": "NEED_MORE_EVIDENCE",
        "stages": empty_stages(),
        "discussion_guide": guide,
        "total_items": 0,
        "dropped_items": 0,
        "guard_violations": [],
        "has_violation": False,
        "warnings": warnings,
        "visited_nodes": ["build_supplement_guide"],
    }


async def _invoke_dev_llm(
    request_data: dict[str, Any],
    *,
    trace_id: str | None,
    guard_violations: list[str] | None = None,
    previous_actions: list[dict[str, Any]] | None = None,
) -> dict[str, Any]:
    allowed_ref_ids, _ = collect_allowed_evidence(request_data)
    allowed_measure_ids = set(collect_allowed_measures(request_data).keys())
    messages = prompts.build_dev_messages(
        request_data,
        allowed_ref_ids=sorted(allowed_ref_ids),
        allowed_measure_ids=sorted(allowed_measure_ids),
        guard_violations=guard_violations,
        previous_actions=previous_actions,
    )
    client = get_llm_client()
    try:
        raw = await client.chat_json(
            messages,
            response_schema=DevPlanLLMOutput,
            trace_id=trace_id,
            requirement=REQUIREMENT,
            prompt_version=PROMPT_VERSION,
            temperature=0.2,
            max_tokens=4000,
        )
    except LLMError as exc:
        raise to_ai_error(exc, requirement=REQUIREMENT, trace_id=trace_id) from exc
    return _as_llm_dict(raw)


async def draft_actions(state: DevPlanState) -> dict[str, Any]:
    request_data = state.get("request_data") or {}
    llm_raw = await _invoke_dev_llm(request_data, trace_id=state.get("trace_id"))
    return {
        "raw_actions": _extract_actions(llm_raw),
        "llm_discussion_guide": _extract_guide(llm_raw),
        "visited_nodes": ["draft_actions"],
    }


async def action_guard(state: DevPlanState) -> dict[str, Any]:
    request_data = state.get("request_data") or {}
    result = guard_development_actions_pure(state.get("raw_actions") or [], request_data)
    warnings = list(state.get("warnings") or [])
    for msg in result["warnings"]:
        _add_warning(warnings, msg)
    result["warnings"] = warnings
    result["visited_nodes"] = ["action_guard"]
    return result


def _route_after_action_guard(state: DevPlanState) -> str:
    if state.get("has_violation") and int(state.get("retry_count") or 0) == 0:
        return "repair_actions"
    return "finalize_actions"


async def repair_actions(state: DevPlanState) -> dict[str, Any]:
    request_data = state.get("request_data") or {}
    previous_actions = state.get("raw_actions") or []
    violations = state.get("guard_violations") or []
    repair_raw = await _invoke_dev_llm(
        request_data,
        trace_id=state.get("trace_id"),
        guard_violations=violations,
        previous_actions=previous_actions,
    )
    # 若修复响应只给了 actions 而未给 discussionGuide，保留上一轮已给的沟通问题
    guide = _extract_guide(repair_raw)
    if not guide and "discussionGuide" not in repair_raw and "discussionPrompts" not in repair_raw:
        guide = list(state.get("llm_discussion_guide") or [])

    warnings = list(state.get("warnings") or [])
    _add_warning(warnings, "首次措施草稿触发守卫违规，已执行 1 次 LLM 修复重试")

    return {
        "raw_actions": _extract_actions(repair_raw),
        "llm_discussion_guide": guide,
        "retry_count": int(state.get("retry_count") or 0) + 1,
        "warnings": warnings,
        "visited_nodes": ["repair_actions"],
    }


def _normalize_prerequisites(value: Any, default_value: Any) -> list[str]:
    if isinstance(value, list):
        result = [_as_str(x).strip() for x in value if _as_str(x).strip()]
        if result or value == []:
            # 若 LLM 显式给了非空列表则采用；给了空列表时仍回退措施库前置条件（若库中也没有则为空）
            if result:
                return result
    elif isinstance(value, str) and value.strip():
        return [value.strip()]
    if isinstance(default_value, list):
        return [_as_str(x).strip() for x in default_value if _as_str(x).strip()]
    if isinstance(default_value, str) and default_value.strip():
        return [default_value.strip()]
    return []


async def finalize_actions(state: DevPlanState) -> dict[str, Any]:
    request_data = state.get("request_data") or {}
    measures_by_id = collect_allowed_measures(request_data)
    plan_id = request_data.get("planId")
    plan_part = str(plan_id) if plan_id is not None else "0"
    evidence_level = state.get("evidence_level") or "PARTIAL"

    warnings = list(state.get("warnings") or [])
    grouped: dict[str, list[dict[str, Any]]] = {key: [] for key in STAGE_ORDER}
    used_keys: set[str] = set()
    seq = 0

    for action in state.get("guarded_actions") or []:
        seq += 1
        mid = action["measureId"]
        measure = measures_by_id.get(mid) or {}
        stage = action["stage"]
        if stage not in grouped:
            stage = "SHORT_TERM"

        action_key = _as_str(action.get("actionKey")).strip() or f"act-{plan_part}-{seq}"
        if action_key in used_keys:
            action_key = f"act-{plan_part}-{seq}"
        used_keys.add(action_key)

        title = action.get("title") or _as_str(measure.get("title")).strip() or mid
        title = title[:80]
        action_detail = action.get("actionDetail") or _as_str(measure.get("content")).strip() or title
        duration_hint = action.get("durationHint") or _as_str(measure.get("suggestedDuration")).strip() or STAGE_DEFAULT_DURATION[stage]
        review_milestone = action.get("reviewMilestone") or _as_str(measure.get("reviewCadence")).strip()

        ev_level = _as_str(action.get("evidenceLevel")).strip().upper()
        if ev_level not in VALID_EVIDENCE_LEVELS:
            ev_level = "HIGH" if evidence_level == "SUFFICIENT" else "MEDIUM"

        rationale = action.get("rationale") or ""
        if evidence_level == "PARTIAL":
            if ev_level == "HIGH":
                ev_level = "MEDIUM"
                _add_warning(warnings, "部分证据不足，单条措施的证据强度已从高调整为中")
            if "待核实" not in rationale:
                rationale = "部分依据待核实。" + rationale

        grouped[stage].append(
            {
                "actionKey": action_key,
                "stage": stage,
                "actionType": action["actionType"],
                "measureId": mid,
                "isCustom": False,
                "title": title,
                "rationale": rationale,
                "evidenceRefs": copy.deepcopy(action.get("evidenceRefs") or []),
                "actionDetail": action_detail,
                "expectedOutcome": action.get("expectedOutcome") or "",
                "prerequisites": _normalize_prerequisites(action.get("prerequisites"), measure.get("prerequisites")),
                "durationHint": duration_hint,
                "reviewMilestone": review_milestone,
                "evidenceLevel": ev_level,
                "riskNote": action.get("riskNote") or "",
            }
        )

    stages = [
        {"stage": key, "stageLabel": STAGE_LABELS[key], "actions": grouped[key]} for key in STAGE_ORDER
    ]
    return {
        "outcome_type": "DRAFT",
        "stages": stages,
        "discussion_guide": list(state.get("llm_discussion_guide") or []),
        "warnings": warnings,
        "visited_nodes": ["finalize_actions"],
    }


# ---------------------------------------------------------------------------
# 编译与缓存
# ---------------------------------------------------------------------------


def build_dev_plan_graph() -> Any:
    """构建并编译 ``dev_plan_graph`` 真实 StateGraph。"""
    builder = StateGraph(DevPlanState)
    builder.add_node("evidence_gate", evidence_gate)
    builder.add_node("build_supplement_guide", build_supplement_guide)
    builder.add_node("draft_actions", draft_actions)
    builder.add_node("action_guard", action_guard)
    builder.add_node("repair_actions", repair_actions)
    builder.add_node("finalize_actions", finalize_actions)

    builder.add_edge(START, "evidence_gate")
    builder.add_conditional_edges(
        "evidence_gate",
        _route_by_evidence,
        {
            "build_supplement_guide": "build_supplement_guide",
            "draft_actions": "draft_actions",
        },
    )
    builder.add_edge("build_supplement_guide", END)
    builder.add_edge("draft_actions", "action_guard")
    builder.add_conditional_edges(
        "action_guard",
        _route_after_action_guard,
        {
            "repair_actions": "repair_actions",
            "finalize_actions": "finalize_actions",
        },
    )
    builder.add_edge("repair_actions", "action_guard")
    builder.add_edge("finalize_actions", END)
    return builder.compile()


_COMPILED_GRAPH = build_dev_plan_graph()
dev_plan_graph = _COMPILED_GRAPH


def get_dev_plan_graph() -> Any:
    """返回进程内缓存的已编译图单例。"""
    return _COMPILED_GRAPH


async def ainvoke_dev_plan(request_data: dict[str, Any], trace_id: str | None = None) -> dict[str, Any]:
    """执行发展建议图并返回最终状态。"""
    initial: DevPlanState = {
        "request_data": request_data,
        "trace_id": trace_id,
        "retry_count": 0,
        "warnings": [],
        "visited_nodes": [],
    }
    return await _COMPILED_GRAPH.ainvoke(initial)
