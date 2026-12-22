"""盘点三分类洞察 LangGraph 状态图（AI-INV-01，`inventory_insight_graph`）。

契约依据：docs/TALENT_CONTRACTS.md §6.4。

真实 LangGraph 拓扑（编译缓存单例，`add_conditional_edges` 数字守卫重试/降级分支）：
``START → verify_snapshot → draft_insights → three_way_guard``
``three_way_guard`` 条件边：
- ``factsSummary`` 数字违规且 ``retry_count == 0`` → ``repair_facts_summary``（LLM 重试 1 次）→ ``three_way_guard``；
- 否则 → ``finalize_insight``（仍违规则 ``factsSummary = factsSnapshot.summaryText`` 且 ``summarySource="RULE_TEMPLATE"``，
  有效则 ``summarySource="AI"``）→ ``END``。
"""

from __future__ import annotations

import json
import operator
import re
from typing import Any, Annotated, TypedDict

from pydantic import BaseModel
from langgraph.graph import END, START, StateGraph

from app.core.errors import LLMError, to_ai_error
from app.prompts import talent_insight as prompts
from app.schemas.talent_insight import InventoryLLMOutput
from app.services.llm import get_llm_client

REQUIREMENT = "AI-INV-01"
PROMPT_VERSION = prompts.INVENTORY_PROMPT_FULL_VERSION

NUMBER_LITERAL_RE = re.compile(r"\d+(?:\.\d+)?")
METRIC_NUMBER_RE = re.compile(r"\d+(?:\.\d+)?\s*(?:%|％|万|亿|人|个|家)")


class InventoryInsightState(TypedDict, total=False):
    request_data: dict[str, Any]
    trace_id: str | None
    allowed_tokens: set[str]
    allowed_fact_ids: set[str]
    fallback_summary: str
    llm_output: dict[str, Any]
    facts_summary_candidate: str
    summary_number_violation: bool
    bad_number_tokens: list[str]
    analysis_clues: list[dict[str, Any]]
    dropped_clues: int
    pending_verification: list[dict[str, Any]]
    final_facts_summary: str
    summary_source: str
    retry_count: int
    warnings: list[str]
    visited_nodes: Annotated[list[str], operator.add]


# ---------------------------------------------------------------------------
# 纯函数工具（供节点与单测复用）
# ---------------------------------------------------------------------------


def normalize_number_token(token: str) -> str:
    """规范化数字字面量字符串：去前导零、去小数尾零（``"30.0"``→``"30"``，``"4.60"``→``"4.6"``）。"""
    text = (token or "").strip()
    if not text:
        return text
    if "." in text:
        int_part, frac_part = text.split(".", 1)
        int_part = int_part.lstrip("0") or "0"
        frac_part = frac_part.rstrip("0")
        return f"{int_part}.{frac_part}" if frac_part else int_part
    return text.lstrip("0") or "0"


def extract_whitelist_tokens(facts_snapshot: dict[str, Any]) -> set[str]:
    """从 ``factsSnapshot`` 整个 JSON 文本提取全部 ``\\d+(?:\\.\\d+)?`` 字面数字并规范化。"""
    raw_json = json.dumps(facts_snapshot or {}, ensure_ascii=False, default=str)
    return {normalize_number_token(m.group(0)) for m in NUMBER_LITERAL_RE.finditer(raw_json)}


def extract_summary_bad_tokens(summary: str, allowed_tokens: set[str]) -> list[str]:
    """提取 ``factsSummary`` 中带单位指标数字，返回不在白名单中的规范化数值列表（去重保序）。"""
    bad: list[str] = []
    for match in METRIC_NUMBER_RE.finditer(summary or ""):
        num_match = NUMBER_LITERAL_RE.match(match.group(0))
        if not num_match:
            continue
        normalized = normalize_number_token(num_match.group(0))
        if normalized not in allowed_tokens and normalized not in bad:
            bad.append(normalized)
    return bad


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


def _default_fallback_summary(facts_snapshot: dict[str, Any]) -> str:
    catalog = facts_snapshot.get("factCatalog")
    parts: list[str] = []
    if isinstance(catalog, list):
        for item in catalog[:12]:
            if isinstance(item, dict):
                label = _as_str(item.get("label")).strip() or _as_str(item.get("factId")).strip()
                value_text = _as_str(item.get("valueText")).strip()
                if label and value_text:
                    parts.append(f"{label}：{value_text}")
    return "；".join(parts) if parts else "本批次暂无可用事实摘要，请以规则统计页数据为准。"


def run_three_way_guard_pure(
    llm_output: dict[str, Any],
    *,
    allowed_tokens: set[str],
    allowed_fact_ids: set[str],
    baseline_pending_items: list[dict[str, Any]],
) -> dict[str, Any]:
    """§6.4 ``three_way_guard`` 确定性守卫逻辑（无 LLM 副作用）。"""
    raw_summary = _as_str(llm_output.get("factsSummary")).strip()
    bad_tokens = extract_summary_bad_tokens(raw_summary, allowed_tokens)
    summary_violation = (not raw_summary) or bool(bad_tokens)

    # ② 引用存在守卫：factRefs 非空且全部 ∈ factCatalog.factId，否则整条剔除并计 droppedClues
    raw_clues = llm_output.get("analysisClues")
    clue_list = raw_clues if isinstance(raw_clues, list) else []
    clean_clues: list[dict[str, Any]] = []
    dropped_clues = 0
    for clue in clue_list:
        if not isinstance(clue, dict):
            dropped_clues += 1
            continue
        refs_raw = clue.get("factRefs")
        refs_list = refs_raw if isinstance(refs_raw, list) else []
        refs: list[str] = []
        valid = bool(refs_list)
        for ref in refs_list:
            if ref is None or isinstance(ref, (bool, dict, list)):
                valid = False
                continue
            ref_text = str(ref).strip()
            if not ref_text or ref_text not in allowed_fact_ids:
                valid = False
            if ref_text and ref_text not in refs:
                refs.append(ref_text)
        if not refs:
            valid = False
        if not valid:
            dropped_clues += 1
            continue
        clean_clues.append(
            {
                "title": _as_str(clue.get("title")).strip(),
                "detail": _as_str(clue.get("detail")).strip(),
                "inferenceBasis": _as_str(clue.get("inferenceBasis")).strip(),
                "factRefs": refs,
            }
        )

    # ③ 待核实基线守恒：以 baselinePendingItems 为准一一映射，AI 只润色 questionToVerify
    raw_questions = llm_output.get("pendingQuestions")
    question_list = raw_questions if isinstance(raw_questions, list) else []
    question_map: dict[str, str] = {}
    for item in question_list:
        if not isinstance(item, dict):
            continue
        raw_pid = item.get("pendingItemId")
        if raw_pid is None or isinstance(raw_pid, bool):
            continue
        pid = str(raw_pid).strip()
        question = _as_str(item.get("questionToVerify")).strip()
        if pid and question and pid not in question_map:
            question_map[pid] = question

    pending_verification: list[dict[str, Any]] = []
    seen_pids: set[str] = set()
    for base in baseline_pending_items or []:
        if not isinstance(base, dict):
            continue
        raw_pid = base.get("pendingItemId")
        if raw_pid is None or isinstance(raw_pid, bool):
            continue
        pid = str(raw_pid).strip()
        if not pid or pid in seen_pids:
            continue
        seen_pids.add(pid)
        question = question_map.get(pid, "")
        if not question:
            detail = _as_str(base.get("detail")).strip()
            label = _as_str(base.get("label")).strip() or pid
            question = detail or f"请部门负责人核实「{label}」的具体情况、差异原因及佐证材料。"
        pending_verification.append({"pendingItemId": pid, "questionToVerify": question})

    return {
        "facts_summary_candidate": raw_summary,
        "summary_number_violation": summary_violation,
        "bad_number_tokens": bad_tokens,
        "analysis_clues": clean_clues,
        "dropped_clues": dropped_clues,
        "pending_verification": pending_verification,
    }


# ---------------------------------------------------------------------------
# 图节点（async）
# ---------------------------------------------------------------------------


async def verify_snapshot(state: InventoryInsightState) -> dict[str, Any]:
    request_data = state.get("request_data") or {}
    facts_snapshot = request_data.get("factsSnapshot")
    if not isinstance(facts_snapshot, dict):
        facts_snapshot = {}

    allowed_tokens = extract_whitelist_tokens(facts_snapshot)
    allowed_fact_ids: set[str] = set()
    catalog = facts_snapshot.get("factCatalog")
    if isinstance(catalog, list):
        for item in catalog:
            if isinstance(item, dict) and item.get("factId") is not None:
                fid = str(item.get("factId")).strip()
                if fid:
                    allowed_fact_ids.add(fid)

    fallback_summary = _as_str(facts_snapshot.get("summaryText")).strip() or _default_fallback_summary(facts_snapshot)
    warnings = list(state.get("warnings") or [])
    if not str(request_data.get("dataHash") or "").strip():
        _add_warning(warnings, "请求未携带 dataHash，已直接按 factsSnapshot 快照数字白名单校验")

    return {
        "allowed_tokens": allowed_tokens,
        "allowed_fact_ids": allowed_fact_ids,
        "fallback_summary": fallback_summary,
        "retry_count": int(state.get("retry_count") or 0),
        "warnings": warnings,
        "visited_nodes": ["verify_snapshot"],
    }


async def _invoke_inventory_llm(
    request_data: dict[str, Any],
    *,
    allowed_fact_ids: set[str],
    allowed_tokens: set[str],
    trace_id: str | None,
    bad_tokens: list[str] | None = None,
    previous_summary: str | None = None,
) -> dict[str, Any]:
    messages = prompts.build_inventory_messages(
        request_data,
        allowed_fact_ids=sorted(allowed_fact_ids),
        allowed_tokens=sorted(allowed_tokens),
        bad_tokens=bad_tokens,
        previous_summary=previous_summary,
    )
    client = get_llm_client()
    try:
        raw = await client.chat_json(
            messages,
            response_schema=InventoryLLMOutput,
            trace_id=trace_id,
            requirement=REQUIREMENT,
            prompt_version=PROMPT_VERSION,
            temperature=0.1,
            max_tokens=2500,
        )
    except LLMError as exc:
        raise to_ai_error(exc, requirement=REQUIREMENT, trace_id=trace_id) from exc
    return _as_llm_dict(raw)


async def draft_insights(state: InventoryInsightState) -> dict[str, Any]:
    llm_output = await _invoke_inventory_llm(
        state.get("request_data") or {},
        allowed_fact_ids=state.get("allowed_fact_ids") or set(),
        allowed_tokens=state.get("allowed_tokens") or set(),
        trace_id=state.get("trace_id"),
    )
    return {"llm_output": llm_output, "visited_nodes": ["draft_insights"]}


async def three_way_guard(state: InventoryInsightState) -> dict[str, Any]:
    request_data = state.get("request_data") or {}
    baseline = request_data.get("baselinePendingItems")
    baseline_list = baseline if isinstance(baseline, list) else []
    result = run_three_way_guard_pure(
        state.get("llm_output") or {},
        allowed_tokens=state.get("allowed_tokens") or set(),
        allowed_fact_ids=state.get("allowed_fact_ids") or set(),
        baseline_pending_items=baseline_list,
    )

    warnings = list(state.get("warnings") or [])
    dropped = int(result["dropped_clues"])
    if dropped > 0:
        _add_warning(warnings, f"已剔除 {dropped} 条 factRefs 为空或不存在的分析线索")
    bad_tokens = result["bad_number_tokens"]
    if bad_tokens:
        _add_warning(warnings, f"factsSummary 含白名单外数字：{', '.join(str(x) for x in bad_tokens[:6])}")
    elif result["summary_number_violation"]:
        _add_warning(warnings, "factsSummary 为空，视为事实摘要校验未通过")

    result["warnings"] = warnings
    result["visited_nodes"] = ["three_way_guard"]
    return result


def _route_after_three_way_guard(state: InventoryInsightState) -> str:
    if state.get("summary_number_violation") and int(state.get("retry_count") or 0) == 0:
        return "repair_facts_summary"
    return "finalize_insight"


async def repair_facts_summary(state: InventoryInsightState) -> dict[str, Any]:
    previous_llm = state.get("llm_output") or {}
    repair_raw = await _invoke_inventory_llm(
        state.get("request_data") or {},
        allowed_fact_ids=state.get("allowed_fact_ids") or set(),
        allowed_tokens=state.get("allowed_tokens") or set(),
        trace_id=state.get("trace_id"),
        bad_tokens=state.get("bad_number_tokens") or [],
        previous_summary=state.get("facts_summary_candidate") or "",
    )
    # 容错合并：若修复响应只返回了 factsSummary（未携带 clues/questions），保留上一轮合法部分供守卫复核
    merged = dict(previous_llm)
    for key, value in repair_raw.items():
        if value is not None:
            merged[key] = value

    return {
        "llm_output": merged,
        "retry_count": int(state.get("retry_count") or 0) + 1,
        "visited_nodes": ["repair_facts_summary"],
    }


async def finalize_insight(state: InventoryInsightState) -> dict[str, Any]:
    warnings = list(state.get("warnings") or [])
    if state.get("summary_number_violation"):
        final_summary = state.get("fallback_summary") or _default_fallback_summary(
            (state.get("request_data") or {}).get("factsSnapshot") or {}
        )
        summary_source = "RULE_TEMPLATE"
        _add_warning(warnings, "factsSummary 重试后仍未通过数字守卫，已降级为 Java 规则模板摘要")
    else:
        final_summary = state.get("facts_summary_candidate") or state.get("fallback_summary") or ""
        summary_source = "AI"

    return {
        "final_facts_summary": final_summary,
        "summary_source": summary_source,
        "warnings": warnings,
        "visited_nodes": ["finalize_insight"],
    }


# ---------------------------------------------------------------------------
# 编译与缓存（模块级单例，绝不每次请求重复编译）
# ---------------------------------------------------------------------------


def build_inventory_insight_graph() -> Any:
    """构建并编译 ``inventory_insight_graph`` 真实 StateGraph。"""
    builder = StateGraph(InventoryInsightState)
    builder.add_node("verify_snapshot", verify_snapshot)
    builder.add_node("draft_insights", draft_insights)
    builder.add_node("three_way_guard", three_way_guard)
    builder.add_node("repair_facts_summary", repair_facts_summary)
    builder.add_node("finalize_insight", finalize_insight)

    builder.add_edge(START, "verify_snapshot")
    builder.add_edge("verify_snapshot", "draft_insights")
    builder.add_edge("draft_insights", "three_way_guard")
    builder.add_conditional_edges(
        "three_way_guard",
        _route_after_three_way_guard,
        {
            "repair_facts_summary": "repair_facts_summary",
            "finalize_insight": "finalize_insight",
        },
    )
    builder.add_edge("repair_facts_summary", "three_way_guard")
    builder.add_edge("finalize_insight", END)
    return builder.compile()


_COMPILED_GRAPH = build_inventory_insight_graph()
# 兼容按名称直接取图的调用方
inventory_insight_graph = _COMPILED_GRAPH


def get_inventory_insight_graph() -> Any:
    """返回进程内缓存的已编译图单例。"""
    return _COMPILED_GRAPH


async def ainvoke_inventory_insight(request_data: dict[str, Any], trace_id: str | None = None) -> dict[str, Any]:
    """执行盘点洞察图并返回最终状态。"""
    initial: InventoryInsightState = {
        "request_data": request_data,
        "trace_id": trace_id,
        "retry_count": 0,
        "warnings": [],
        "visited_nodes": [],
    }
    return await _COMPILED_GRAPH.ainvoke(initial)
