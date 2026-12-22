"""盘点洞察（AI-INV-01）与员工发展建议（AI-DVP-01）编排服务。

负责把请求模型序列化为图输入、``await graph.ainvoke(...)`` 执行编译缓存的 LangGraph，
并将最终 state 映射为契约要求的**顶层平铺裸 JSON**（不包 Result）。
"""

from __future__ import annotations

from typing import Any

from app.core.config import get_settings
from app.graphs.dev_plan_graph import ainvoke_dev_plan
from app.graphs.inventory_insight_graph import ainvoke_inventory_insight
from app.prompts.talent_insight import INVENTORY_PROMPT_FULL_VERSION, DEV_PROMPT_FULL_VERSION
from app.schemas.talent_insight import DevelopmentInsightRequest, InventoryInsightRequest


async def generate_inventory_insight(payload: InventoryInsightRequest) -> dict[str, Any]:
    """AI-INV-01：运行 ``inventory_insight_graph`` 并返回 §6.4 契约 JSON。"""
    request_data = payload.model_dump()
    final_state = await ainvoke_inventory_insight(request_data, trace_id=payload.traceId)

    return {
        "factsSummary": str(final_state.get("final_facts_summary") or ""),
        "summarySource": str(final_state.get("summary_source") or "RULE_TEMPLATE"),
        "analysisClues": list(final_state.get("analysis_clues") or []),
        "pendingVerification": list(final_state.get("pending_verification") or []),
        "guardReport": {
            "droppedClues": int(final_state.get("dropped_clues") or 0),
            "retried": int(final_state.get("retry_count") or 0) > 0,
            "warnings": list(final_state.get("warnings") or []),
            "visitedNodes": list(final_state.get("visited_nodes") or []),
        },
        "model": get_settings().deepseek_chat_model,
        "promptVersion": INVENTORY_PROMPT_FULL_VERSION,
    }


async def generate_development_plan(payload: DevelopmentInsightRequest) -> dict[str, Any]:
    """AI-DVP-01：运行 ``dev_plan_graph`` 并返回 §6.5 / §7.1 顶层平铺契约 JSON。"""
    request_data = payload.model_dump()
    final_state = await ainvoke_dev_plan(request_data, trace_id=payload.traceId)

    missing_evidence = final_state.get("missing_evidence")
    discussion_guide = final_state.get("discussion_guide")

    return {
        "outcomeType": str(final_state.get("outcome_type") or "DRAFT"),
        "stages": list(final_state.get("stages") or []),
        "missingEvidence": list(missing_evidence) if isinstance(missing_evidence, list) else [],
        "discussionGuide": list(discussion_guide) if isinstance(discussion_guide, list) else [],
        "guardReport": {
            "totalItems": int(final_state.get("total_items") or 0),
            "droppedItems": int(final_state.get("dropped_items") or 0),
            "retryCount": int(final_state.get("retry_count") or 0),
            "warnings": list(final_state.get("warnings") or []),
            "visitedNodes": list(final_state.get("visited_nodes") or []),
        },
        "model": get_settings().deepseek_chat_model,
        "promptVersion": DEV_PROMPT_FULL_VERSION,
    }
