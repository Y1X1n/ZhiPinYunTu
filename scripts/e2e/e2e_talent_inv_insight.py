#!/usr/bin/env python3
"""盘点在线 AI 三分类洞察全链路联调（HR 触发 → Kafka → Hub 配额/幂等 → LangGraph inventory_insight_graph → 回写）。"""
from __future__ import annotations

import sys
import time

from gj_common import AssertCounter, clients_from_context, load_demo_context


def main() -> int:
    ctx = load_demo_context()
    c = clients_from_context(ctx)
    hr = c["hr"]
    counter = AssertCounter()

    counter.section("II01 选择一个已有规则的盘点批次并触发在线 AI 解读")
    batches = hr.data("GET", "/talent/inventory/batches", params={"page": 1, "pageSize": 50})
    items = batches.get("items") or []
    # 优先选有比例/后备异常或warning/blocked的批次，让分析线索更有素材
    chosen = next((b for b in items if int(b.get("warningCount") or 0) > 0), None) or (items[0] if items else None)
    counter.check(chosen is not None, "存在可用于在线解读的盘点批次")
    if not chosen:
        return counter.summary("e2e_talent_inv_insight")
    bid = int(chosen["id"])

    trig = hr.call("POST", f"/talent/inventory/batches/{bid}/insights", body={"force": True}, expect_code=None)
    counter.check(trig.get("code") == 0, "触发盘点在线 AI 洞察接口成功", trig.get("message"))

    final = None
    last_status = None
    for _ in range(45):
        time.sleep(2.5)
        ins = hr.data("GET", f"/talent/inventory/batches/{bid}/insights")
        last_status = ins.get("insightStatus")
        if last_status == "DONE" and ins.get("factsSummaryText"):
            final = ins
            break
        if last_status == "FAILED":
            final = ins
            break
    counter.check(final is not None and final.get("insightStatus") == "DONE",
                  "盘点 AI 解读异步任务在时限内完成 DONE", last_status)

    if final and final.get("insightStatus") == "DONE":
        counter.check(isinstance(final.get("dataFacts"), dict) and len(final["dataFacts"]) > 0, "dataFacts 由规则事实生成且非空")
        counter.check(isinstance(final.get("factsSummaryText"), str) and len(final["factsSummaryText"].strip()) > 0,
                      "AI 摘要文本非空")
        src = final.get("summarySource")
        counter.check(src == "AI", "摘要通过数字守卫来源为 AI（非模板降级；若为 RULE_TEMPLATE 说明数字守卫需对齐）", src)
        clues = final.get("analysisClues") or []
        counter.check(isinstance(clues, list), "analysisClues 返回数组")
        bad_ref = [cl for cl in clues if not cl.get("factRefs")]
        counter.check(len(bad_ref) == 0, "所有存活线索均带非空事实引用 factRefs", bad_ref[:1])
        pending = final.get("pendingVerification") or []
        counter.check(isinstance(pending, list) and len(pending) >= 1, "待核实事项列表非空")
        no_q = [p for p in pending if not str(p.get("questionToVerify") or "").strip()]
        counter.check(len(no_q) == 0, "每条待核实事项都有具体核实问题 questionToVerify")
        print(f"  [info] summarySource={src}, clues={len(clues)}, pending={len(pending)}, guard={str(final.get('guardReport'))[:200]}")

        # 确认在线 AI 解读没有改变正式评价状态或批次状态
        b_after = hr.data("GET", f"/talent/inventory/batches/{bid}")
        counter.check(b_after.get("status") == chosen.get("status"), "AI 解读前后盘点批次业务状态完全不变", (chosen.get("status"), b_after.get("status")))

    for cli in c.values():
        cli.close()
    return counter.summary("e2e_talent_inv_insight")


if __name__ == "__main__":
    sys.exit(main())
