#!/usr/bin/env python3
"""三环节连贯与平台审计日志聚合验收（不额外消耗 LLM 调用，验证已跑通的数据闭环与跨服务聚合）。"""
from __future__ import annotations

import sys

from gj_common import AssertCounter, clients_from_context, load_demo_context


def main() -> int:
    ctx = load_demo_context()
    c = clients_from_context(ctx)
    hr, itv, admin = c["hr"], c["interviewer"], c["admin"]
    counter = AssertCounter()

    counter.section("F01 识人环节成果连贯可查（已生成报告含维度/回放/边界）")
    sessions = itv.data("GET", "/talent/coach/sessions", params={"page": 1, "pageSize": 20})
    counter.check(isinstance(sessions.get("items"), list), "面试官可查询本人历史对练会话")
    completed = [s for s in sessions.get("items", []) if s.get("status") == "COMPLETED" or s.get("reportStatus") == "DONE"]
    counter.check(len(completed) >= 1, "存在已完成的对练报告会话（供三环节演示连贯使用）")
    if completed:
        sid = int(completed[0]["id"])
        rep = itv.data("GET", f"/talent/coach/sessions/{sid}/report")
        counter.check(rep.get("overallScore") is not None and bool(rep.get("dimensionScores")), "已完成报告含总分与维度分")
        counter.check(bool(rep.get("boundaryNotice")), "报告保留能力边界声明")

    counter.section("F02 盘点正式快照已落库且不被修改")
    batches = hr.data("GET", "/talent/inventory/batches", params={"status": "APPROVED", "page": 1, "pageSize": 20})
    counter.check(batches.get("total", 0) >= 1, "存在已 APPROVED 的盘点批次（正式评价来源）")
    if batches.get("items"):
        bid = int(batches["items"][0]["id"])
        approvals = hr.data("GET", f"/talent/inventory/batches/{bid}/approvals")
        counter.check(isinstance(approvals, list) and len(approvals) >= 2, "审批流水至少包含提交与批准两条记录", approvals)

    counter.section("F03 平台管理端聚合第 7 源 TALENT_AUDIT 审计日志")
    logs = admin.call("GET", "/analytics/admin/audit-logs", params={"type": "TALENT_AUDIT", "page": 1, "pageSize": 20}, expect_code=None)
    counter.check(logs.get("code") == 0, "平台管理员查询 TALENT_AUDIT 日志类型成功", logs.get("message"))
    if logs.get("code") == 0:
        ld = logs.get("data") or {}
        counter.check(int(ld.get("total", 0)) >= 1 and len(ld.get("items", [])) >= 1, "人才域关键操作已写入审计并被平台端聚合查询到", ld.get("total"))
        first = (ld.get("items") or [None])[0]
        if isinstance(first, dict):
            counter.check("detail" in first or "summary" in first or "action" in first, "审计日志项包含动作或摘要字段", list(first.keys()))

    all_logs = admin.call("GET", "/analytics/admin/audit-logs", params={"page": 1, "pageSize": 10}, expect_code=None)
    counter.check(all_logs.get("code") == 0, "不传 type 聚合全部来源（含第 7 源 UNION）SQL 类型对齐正常无报错", all_logs.get("message"))

    for cli in c.values():
        cli.close()
    return counter.summary("e2e_talent_flow")


if __name__ == "__main__":
    sys.exit(main())
