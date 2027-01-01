"""识人模拟对练「候选人单轮应答」LangGraph（AI-CCH-01，`coach_turn_graph`）。

图结构（真实 ``StateGraph`` 编译 + ``add_conditional_edges``）：

    START → prepare_context → generate_candidate_turn(LLM) → fact_boundary_guard
        ├─ pass（守卫通过）→ END
        ├─ retry（守卫失败且 retryCount==0）→ repair_candidate_turn(LLM 带原因重试 1 次) → fact_boundary_guard
        └─ reject（二次仍失败）→ guard_rejected（抛 AIError 422 AI_CANDIDATE_GUARD_REJECTED）

事实边界守卫（契约 §6.1）：
- ``usedFactKeys`` 非空且 ⊆ ``unlockedFactKeys ∪ publicFactKeys``；越界幻觉标签剔除并记 warning / droppedItems，
  但 ``unlockedLayers`` 为 0 层却引用非公开 key、剔除后为空、数值守卫失败、超长/为空/含手机号均判守卫失败；
- 数字指标正则与无单位小数正则提取数值（去尾零规范化）必须命中来源数字白名单；
- 每个节点向 ``visitedNodes`` 追加真实节点名（``operator.add`` reducer 保序累计）。
"""

from __future__ import annotations

import json
import operator
import re
from decimal import Decimal, InvalidOperation
from functools import lru_cache
from typing import Annotated, Any, TypedDict

from langgraph.graph import END, START, StateGraph

from app.core.errors import AIError
from app.prompts.coach_talent import TURN_PROMPT_FULL_VERSION, TURN_PROMPT_ID, build_turn_messages
from app.schemas.coach_talent import INTENT_TAGS, CoachTurnLLMOutput

REQUIREMENT = "AI-CCH-01"
PROMPT_VERSION = TURN_PROMPT_FULL_VERSION
MAX_ANSWER_CHARS = 1200

UNIT_METRIC_RE = re.compile(r"\d+(?:\.\d+)?\s*(?:%|％|万|亿|千|元|人|家|天|个月|倍)")
DECIMAL_RE = re.compile(r"\d+\.\d+")
SOURCE_NUMBER_RE = re.compile(r"\d+(?:\.\d+)?")
PHONE_RE = re.compile(r"1[3-9]\d{9}")


class CoachTurnState(TypedDict, total=False):
    payload: dict[str, Any]
    contextData: dict[str, Any]
    llmOutput: dict[str, Any]
    answerText: str
    candidateQuestion: str | None
    usedFactKeys: list[str]
    intentTags: list[str]
    totalItems: int
    droppedItems: int
    guardPassed: bool
    guardErrors: list[str]
    warnings: list[str]
    retryCount: int
    promptChars: Annotated[int, operator.add]
    completionChars: Annotated[int, operator.add]
    visitedNodes: Annotated[list[str], operator.add]


# ---------------------------------------------------------------------------
# 纯工具函数
# ---------------------------------------------------------------------------
def normalize_number(raw: str) -> str:
    """数字规范化：去首尾空白、去小数末尾多余的 0（``4.60``→``4.6``，``4.00``→``4``）。"""
    text = (raw or "").strip()
    try:
        value = Decimal(text)
    except (InvalidOperation, ValueError):
        return text
    if not value.is_finite():
        return text
    formatted = format(value, "f")
    if "." in formatted:
        formatted = formatted.rstrip("0").rstrip(".")
    return formatted or "0"


def allowed_fact_keys(payload: dict[str, Any]) -> set[str]:
    """可用 factKey 白名单 = ``unlockedFactKeys ∪ publicFacts.factKey``。"""
    keys = {
        item.strip()
        for item in (payload.get("unlockedFactKeys") or [])
        if isinstance(item, str) and item.strip()
    }
    for fact in payload.get("publicFacts") or []:
        if isinstance(fact, dict) and isinstance(fact.get("factKey"), str) and fact["factKey"].strip():
            keys.add(fact["factKey"].strip())
    return keys


def public_fact_keys(payload: dict[str, Any]) -> set[str]:
    return {
        fact["factKey"].strip()
        for fact in (payload.get("publicFacts") or [])
        if isinstance(fact, dict) and isinstance(fact.get("factKey"), str) and fact["factKey"].strip()
    }


def visible_unlocked_layers(payload: dict[str, Any]) -> list[dict[str, Any]]:
    """本轮可见的已解锁层（fail-closed）：``factKey`` 必须在 ``unlockedFactKeys`` 内；unlock 集合为空则一层都不放行。"""
    unlocked_keys = {
        item.strip()
        for item in (payload.get("unlockedFactKeys") or [])
        if isinstance(item, str) and item.strip()
    }
    return [
        layer
        for layer in (payload.get("unlockedLayers") or [])
        if isinstance(layer, dict) and str(layer.get("factKey", "")).strip() in unlocked_keys
    ]


def whitelist_numbers(payload: dict[str, Any]) -> set[str]:
    """来源数字白名单：``sanitizedResume`` JSON + 全部 ``publicFacts.text`` + 可见解锁层 ``layerText`` + ``currentQuestion``。"""
    chunks: list[str] = [json.dumps(payload.get("sanitizedResume") or {}, ensure_ascii=False)]
    for fact in payload.get("publicFacts") or []:
        if isinstance(fact, dict) and fact.get("text"):
            chunks.append(str(fact["text"]))
    for layer in visible_unlocked_layers(payload):
        if layer.get("layerText"):
            chunks.append(str(layer["layerText"]))
    current_question = payload.get("currentQuestion")
    if current_question:
        chunks.append(str(current_question))
    source_text = "\n".join(chunks)
    return {normalize_number(num) for num in SOURCE_NUMBER_RE.findall(source_text)}


def _sorted_numbers(values: set[str]) -> list[str]:
    def _key(text: str) -> tuple[int, Decimal | str]:
        try:
            return (0, Decimal(text))
        except InvalidOperation:
            return (1, text)  # type: ignore[return-value]

    return sorted(values, key=_key)


def _dedup_keep_order(items: list[str]) -> list[str]:
    seen: set[str] = set()
    result: list[str] = []
    for item in items:
        if item and item not in seen:
            seen.add(item)
            result.append(item)
    return result


# ---------------------------------------------------------------------------
# 图节点
# ---------------------------------------------------------------------------
async def prepare_context(state: CoachTurnState) -> dict[str, Any]:
    """组装候选人上下文（只使用传入的 public / unlocked / 简历字段；knowledgeSnippets 仅作方法参考）。"""
    payload = state.get("payload") or {}
    unlocked_keys = _dedup_keep_order(
        [k.strip() for k in (payload.get("unlockedFactKeys") or []) if isinstance(k, str) and k.strip()]
    )

    public_facts = [
        {"factKey": fact.get("factKey", ""), "text": fact.get("text", "")}
        for fact in (payload.get("publicFacts") or [])
        if isinstance(fact, dict)
    ]
    # 防御性二次裁剪（fail-closed）：只放行 factKey 在 unlockedFactKeys 内的层；unlock 集合为空则全部剔除
    unlocked_layers = [
        {
            "factKey": layer.get("factKey", ""),
            "triggerTags": layer.get("triggerTags") or [],
            "layerText": layer.get("layerText", ""),
        }
        for layer in visible_unlocked_layers(payload)
    ]

    snippets = [
        {
            "itemCode": item.get("itemCode", ""),
            "kbType": item.get("kbType", ""),
            "title": str(item.get("title") or "")[:200],
            "content": str(item.get("content") or "")[:800],
        }
        for item in (payload.get("knowledgeSnippets") or [])[:6]
        if isinstance(item, dict)
    ]
    history = [
        {"role": str(item.get("role") or ""), "text": str(item.get("text") or "")[:1000]}
        for item in (payload.get("history") or [])[-8:]
        if isinstance(item, dict)
    ]

    context_data: dict[str, Any] = {
        "jobFamily": payload.get("jobFamily") or "",
        "positionTitle": payload.get("positionTitle") or "",
        "persona": str(payload.get("persona") or "")[:1000],
        "sanitizedResume": payload.get("sanitizedResume") or {},
        "publicFacts": public_facts,
        "unlockedLayers": unlocked_layers,
        "unlockedFactKeys": unlocked_keys,
        "revealedFactKeys": payload.get("revealedFactKeys") or [],
        "allowedFactKeys": sorted(allowed_fact_keys(payload)),
        "allowedQuantitativeNumbers": _sorted_numbers(whitelist_numbers(payload)),
        "history": history,
        "currentQuestion": payload.get("currentQuestion") or "",
        "candidateConcerns": [
            {"concernCode": c.get("concernCode", ""), "questionHint": c.get("questionHint", "")}
            for c in (payload.get("candidateConcerns") or [])
            if isinstance(c, dict)
        ],
        "knowledgeSnippets": snippets,
    }
    return {
        "contextData": context_data,
        "retryCount": int(state.get("retryCount") or 0),
        "visitedNodes": ["prepare_context"],
    }


async def _call_turn_llm(state: CoachTurnState, messages: list[dict[str, str]], node_name: str) -> dict[str, Any]:
    # 延迟导入避免 service ↔ graph 模块级循环依赖；同时便于单测在 service 或 LLM 客户端层打桩
    from app.services.coach_talent import _call_structured

    retry_count = int(state.get("retryCount") or 0)
    raw = await _call_structured(
        messages=messages,
        response_schema=CoachTurnLLMOutput,
        requirement=REQUIREMENT,
        prompt_version=PROMPT_VERSION,
        trace_id=(state.get("payload") or {}).get("traceId"),
        temperature=0.2 if retry_count > 0 else 0.3,
        max_tokens=2000,
    )
    parsed = CoachTurnLLMOutput.model_validate(raw).model_dump()
    prompt_chars = sum(len(str(m.get("content") or "")) for m in messages)
    completion_chars = len(json.dumps(parsed, ensure_ascii=False))
    return {
        "llmOutput": parsed,
        "retryCount": retry_count,
        "promptChars": prompt_chars,
        "completionChars": completion_chars,
        "visitedNodes": [node_name],
    }


async def generate_candidate_turn(state: CoachTurnState) -> dict[str, Any]:
    """LLM 首次生成候选人回答（temperature=0.3）。"""
    messages = build_turn_messages(state.get("contextData") or {})
    result = await _call_turn_llm(state, messages, "generate_candidate_turn")
    result["retryCount"] = 0
    return result


async def repair_candidate_turn(state: CoachTurnState) -> dict[str, Any]:
    """带守卫失败原因重调 LLM 一次（retryCount 0→1）。"""
    reasons = state.get("guardErrors") or ["事实边界守卫未通过"]
    messages = build_turn_messages(
        state.get("contextData") or {},
        repair_reasons=reasons,
        previous_output=state.get("llmOutput"),
    )
    result = await _call_turn_llm(state, messages, "repair_candidate_turn")
    result["retryCount"] = int(state.get("retryCount") or 0) + 1
    return result


async def fact_boundary_guard(state: CoachTurnState) -> dict[str, Any]:
    """纯代码事实边界守卫：factKey 白名单、量化数字白名单、长度、非空、手机号。"""
    payload = state.get("payload") or {}
    output = state.get("llmOutput") or {}

    raw_answer = output.get("answerText")
    answer_text = (raw_answer if isinstance(raw_answer, str) else str(raw_answer or "")).strip()

    raw_question = output.get("candidateQuestion")
    candidate_question = raw_question.strip()[:200] if isinstance(raw_question, str) else None
    if candidate_question and not candidate_question:
        candidate_question = None
    if candidate_question and answer_text != candidate_question and answer_text.endswith(candidate_question):
        # 防模型把独立反问字段又重复拼到 answerText 末尾
        answer_text = answer_text[: -len(candidate_question)].rstrip()

    used_keys_raw = [
        item.strip()
        for item in (output.get("usedFactKeys") or [])
        if isinstance(item, str) and item.strip()
    ]
    used_keys = _dedup_keep_order(used_keys_raw)
    total_items = len(used_keys)

    allowed_keys = allowed_fact_keys(payload)
    public_keys = public_fact_keys(payload)
    payload_layers = payload.get("unlockedLayers") or []

    out_of_bounds = [k for k in used_keys if k not in allowed_keys]
    non_public_used = [k for k in used_keys if k not in public_keys]

    errors: list[str] = []
    warnings: list[str] = []
    dropped = 0

    if len(payload_layers) == 0 and non_public_used:
        errors.append(
            "unlockedLayers 为 0 层，不得返回非公开 usedFactKeys："
            + "、".join(non_public_used[:10])
            + "；请只引用公开事实 factKey"
        )

    kept_keys = [k for k in used_keys if k in allowed_keys]
    if out_of_bounds:
        dropped += len(out_of_bounds)
        warnings.append(
            "已剔除越界幻觉 usedFactKeys（不在 unlockedFactKeys ∪ publicFactKeys 内）：" + "、".join(out_of_bounds[:10])
        )
    if not kept_keys:
        errors.append("usedFactKeys 不能为空，须至少引用一个 allowedFactKeys 中的真实 factKey")

    if not answer_text:
        errors.append("answerText 为空")
    elif len(answer_text) > MAX_ANSWER_CHARS:
        errors.append(f"answerText 长度 {len(answer_text)} 字超过上限 {MAX_ANSWER_CHARS} 字，请精简")

    if PHONE_RE.search(answer_text):
        errors.append("answerText 包含手机号格式数字，禁止输出个人联系方式")

    # 数字指标守卫：带单位量化 token 数值部分 + 无单位小数都必须在来源白名单内
    allowed_numbers = whitelist_numbers(payload)
    bad_tokens: list[str] = []
    for token in UNIT_METRIC_RE.findall(answer_text):
        num_match = SOURCE_NUMBER_RE.match(token)
        if num_match and normalize_number(num_match.group(0)) not in allowed_numbers:
            bad_tokens.append(token.strip())
    for decimal_token in DECIMAL_RE.findall(answer_text):
        if normalize_number(decimal_token) not in allowed_numbers:
            bad_tokens.append(decimal_token)
    unique_bad = _dedup_keep_order(bad_tokens)
    if unique_bad:
        errors.append(
            "answerText 出现白名单外量化数字/小数："
            + "、".join(unique_bad[:10])
            + "；只能使用来源文本中出现的数值（allowedQuantitativeNumbers 内）"
        )

    intent_tags = _dedup_keep_order(
        [tag for tag in (output.get("intentTags") or []) if isinstance(tag, str) and tag in INTENT_TAGS]
    )
    if candidate_question and "ASK_BACK" not in intent_tags:
        intent_tags.append("ASK_BACK")
    if not intent_tags:
        intent_tags = ["DETAIL"]

    guard_passed = not errors
    retry_count = int(state.get("retryCount") or 0)
    if retry_count > 0:
        warnings.append("首次回答未通过事实边界守卫，已带失败原因修正并重试")

    return {
        "answerText": answer_text,
        "candidateQuestion": candidate_question,
        "usedFactKeys": kept_keys,
        "intentTags": intent_tags,
        "totalItems": total_items,
        "droppedItems": dropped if guard_passed else 0,
        "guardPassed": guard_passed,
        "guardErrors": errors,
        "warnings": warnings,
        "visitedNodes": ["fact_boundary_guard"],
    }


async def guard_rejected(state: CoachTurnState) -> dict[str, Any]:
    """二次守卫仍失败：显式抛 422，绝不塞假回复冒充成功。"""
    reasons = state.get("guardErrors") or ["事实边界守卫未通过"]
    raise AIError(
        code="AI_CANDIDATE_GUARD_REJECTED",
        message="AI 候选人回答未通过事实边界校验，请重试本轮：" + "；".join(reasons)[:180],
        requirement=REQUIREMENT,
        status_code=422,
    )


def route_after_fact_guard(state: CoachTurnState) -> str:
    """条件边：passed→END；retryCount==0 失败→repair；二次失败→reject。"""
    if state.get("guardPassed"):
        return "pass"
    if int(state.get("retryCount") or 0) == 0:
        return "retry"
    return "reject"


# ---------------------------------------------------------------------------
# 图构建与编译缓存
# ---------------------------------------------------------------------------
def build_coach_turn_graph():
    """构建并编译 ``coach_turn_graph``（含条件边）。"""
    builder = StateGraph(CoachTurnState)
    builder.add_node("prepare_context", prepare_context)
    builder.add_node("generate_candidate_turn", generate_candidate_turn)
    builder.add_node("fact_boundary_guard", fact_boundary_guard)
    builder.add_node("repair_candidate_turn", repair_candidate_turn)
    builder.add_node("guard_rejected", guard_rejected)

    builder.add_edge(START, "prepare_context")
    builder.add_edge("prepare_context", "generate_candidate_turn")
    builder.add_edge("generate_candidate_turn", "fact_boundary_guard")
    builder.add_conditional_edges(
        "fact_boundary_guard",
        route_after_fact_guard,
        {
            "pass": END,
            "retry": "repair_candidate_turn",
            "reject": "guard_rejected",
        },
    )
    builder.add_edge("repair_candidate_turn", "fact_boundary_guard")
    builder.add_edge("guard_rejected", END)
    return builder.compile()


@lru_cache(maxsize=1)
def get_coach_turn_graph():
    """进程级缓存的已编译 ``coach_turn_graph``（只编译一次）。"""
    return build_coach_turn_graph()


coach_turn_graph = get_coach_turn_graph()
