#!/usr/bin/env python3
"""显式离线规则模式（TALENT_OFFLINE_RULE_MODE=true）实测：全流程可用且明确标注模板/离线来源，不伪装 LLM。

前置：zpy-talent-service 以 TALENT_OFFLINE_RULE_MODE=true 启动，且 bootstrap_guojin_demo.py 已生成演示上下文。
"""
from __future__ import annotations

import sys
import time
import uuid

from gj_common import AssertCounter, clients_from_context, load_demo_context


def main() -> int:
    ctx = load_demo_context()
    c = clients_from_context(ctx)
    hr, biz, itv = c["hr"], c["biz"], c["interviewer"]
    counter = AssertCounter()

    counter.section("OFF-1 对练离线模式：模板应答标注、明确 OFFLINE_RULE_ENGINE 报告与边界声明")
    scenarios = itv.data("GET", "/talent/coach/scenarios")
    s = scenarios[0]
    cands = itv.data("GET", "/talent/coach/candidates")
    cand = next((x for x in cands if x.get("jobFamily") == s.get("jobFamily")), cands[0])
    sess = itv.data("POST", "/talent/coach/sessions", body={"scenarioId": s["id"], "candidateProfileId": cand["id"], "mode": "FREE"})
    sid = int(sess["id"])
    itv.data("POST", f"/talent/coach/sessions/{sid}/start", body={})

    r1 = itv.data("POST", f"/talent/coach/sessions/{sid}/turns",
                  body={"clientTurnId": str(uuid.uuid4()), "text": "介绍一下项目背景和你本人具体做了什么？最后结果占比多少？", "channel": "TEXT"})
    t1 = r1.get("turn") or r1
    counter.check(t1.get("responseSource") == "RULE_TEMPLATE",
                  f"离线候选人轮次明确标 responseSource=RULE_TEMPLATE（实际 {t1.get('responseSource')}）")
    counter.check(len(str(t1.get("candidateText") or "").strip()) > 0, "离线候选人回答非空")

    r2 = itv.data("POST", f"/talent/coach/sessions/{sid}/turns",
                  body={"clientTurnId": str(uuid.uuid4()), "text": "当时的目标和难点是什么？", "channel": "TEXT"})
    counter.check(r2.get("turnCount") == 2, "第 2 轮完成 turnCount=2")

    detail = itv.data("GET", f"/talent/coach/sessions/{sid}")
    counter.check("layerText" not in str(detail.get("turns")) and not detail.get("revealedPlaybook"),
                  "离线进行中会话同样不泄露隐藏层剧本")
    fin = itv.data("POST", f"/talent/coach/sessions/{sid}/finish", body={"expectedVersion": detail["version"]})
    counter.check(fin.get("status") in ("COMPLETED", "GENERATING_REPORT") or fin.get("reportStatus") in ("DONE", "PENDING"),
                  "离线结束对练成功", str(fin.get("status")))

    rep = None
    for _ in range(10):
        time.sleep(0.5)
        rep = itv.data("GET", f"/talent/coach/sessions/{sid}/report")
        if rep.get("reportStatus") == "DONE":
            break
    counter.check(rep.get("status") == "COMPLETED" and rep.get("reportStatus") == "DONE",
                  "离线模式报告同步/快速生成完成（status=COMPLETED, reportStatus=DONE）")
    counter.check(rep.get("report") is not None and len(rep.get("dimensionScores") or []) > 0,
                  "离线模式报告含评分维度与非空报告体")
    counter.check(rep.get("model") == "OFFLINE_RULE_ENGINE",
                  f"离线报告 model 明确标 OFFLINE_RULE_ENGINE 不冒充大模型（实际 {rep.get('model')}）")
    bn = str(rep.get("boundaryNotice") or "")
    counter.check("非语言表达" in bn and "不构成对任何人的正式人事评价" in bn,
                  "离线报告同样带语音/非语言边界声明与不构成人事决定声明")

    counter.section("OFF-2 盘点离线洞察：本地规则模板三分类且标注 RULE_TEMPLATE")
    batches = hr.data("GET", "/talent/inventory/batches", params={"page": 1, "pageSize": 20})
    b = next((x for x in (batches.get("items") or []) if x.get("dataHash") or x.get("rowCount")), (batches.get("items") or [None])[0])
    counter.check(b is not None, "存在可查看盘点批次")
    if b is not None:
        bid = int(b["id"])
        trig = hr.call("POST", f"/talent/inventory/batches/{bid}/insights", body={"force": True}, expect_code=None)
        counter.check(trig.get("code") == 0, "离线盘点洞察触发成功", str(trig.get("message")))
        ins = hr.data("GET", f"/talent/inventory/batches/{bid}/insights")
        counter.check(ins.get("insightStatus") == "DONE", "离线盘点洞察同步完成 insightStatus=DONE", str(ins.get("insightStatus")))
        counter.check(ins.get("summarySource") == "RULE_TEMPLATE" and ins.get("model") == "OFFLINE_RULE_ENGINE",
                      f"离线盘点洞察明确标 summarySource=RULE_TEMPLATE、model=OFFLINE_RULE_ENGINE（实际 {ins.get('summarySource')}/{ins.get('model')}）")
        counter.check(len(ins.get("analysisClues") or []) > 0 and len(ins.get("pendingVerification") or []) > 0,
                      "离线盘点洞察同样区分分析线索与待核实事项")

    counter.section("OFF-3 发展离线规则建议（明确标记 OFFLINE_RULE_ENGINE，不发 Kafka 等 LLM）")
    emps = biz.data("GET", "/talent/dev/employees", params={"page": 1, "pageSize": 100}).get("items", [])
    draft_checked = False
    insufficient_checked = False
    for e in emps:
        if draft_checked and insufficient_checked:
            break
        p = biz.call("POST", "/talent/dev/plans", body={"employeeId": e["employeeId"]}, expect_code=None)
        if p.get("code") != 0:
            continue
        pid = int(p["data"]["id"])
        pd = biz.data("GET", f"/talent/dev/plans/{pid}")
        for _ in range(15):
            if pd.get("status") != "GENERATING":
                break
            time.sleep(0.8)
            pd = biz.data("GET", f"/talent/dev/plans/{pid}")
        ai_draft = pd.get("aiDraft") or {}
        if pd.get("status") == "DRAFT" and not draft_checked:
            counter.check(ai_draft.get("model") == "OFFLINE_RULE_ENGINE",
                          f"离线发展 DRAFT 草稿 model=OFFLINE_RULE_ENGINE（实际 {ai_draft.get('model')}）")
            counter.check(len(pd.get("stages") or ai_draft.get("stages") or []) > 0,
                          "离线发展 DRAFT 含短中长期阶段建议")
            draft_checked = True
        elif pd.get("status") == "NEED_MORE_EVIDENCE" and not insufficient_checked:
            guard_model = (pd.get("guardReport") or {}).get("model")
            counter.check(guard_model == "OFFLINE_RULE_ENGINE",
                          f"离线证据不足分支 guardReport 同样标 model=OFFLINE_RULE_ENGINE（实际 {guard_model}）")
            counter.check(len(pd.get("discussionGuide") or ai_draft.get("discussionGuide") or []) > 0,
                          "离线证据不足分支产出沟通提纲而非硬编处方")
            insufficient_checked = True

    counter.check(draft_checked, "至少实测到 1 个离线发展 DRAFT 分支")
    counter.check(insufficient_checked, "至少实测到 1 个离线 NEED_MORE_EVIDENCE 证据不足分支")

    for cli in c.values():
        cli.close()
    return counter.summary("offline_mode_smoke")


if __name__ == "__main__":
    sys.exit(main())
