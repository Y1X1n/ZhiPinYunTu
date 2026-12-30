#!/usr/bin/env python3
"""显式离线规则模式（TALENT_OFFLINE_RULE_MODE=true）实测：全流程可用且明确标注模板/离线来源，不伪装 LLM。
仅由 run_all_gj_e2e.py 在隔离栈中运行。请用 --only 选择阶段并补齐依赖。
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

    from gj_run import ids, record_ids
    import os
    stage = os.environ["GJ_STAGE"]
    if stage == "off1":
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

        record_ids(sessionId=sid)
    elif stage == "off2":
        counter.section("OFF-2")
        bid = ids()["batchId"]
        trig = hr.call("POST", f"/talent/inventory/batches/{bid}/insights", body={"force": True}, expect_code=None)
        counter.check(trig.get("code") == 0, "离线盘点洞察触发成功", str(trig.get("message")))
        ins = hr.data("GET", f"/talent/inventory/batches/{bid}/insights")
        counter.check(ins.get("insightStatus") == "DONE", "离线盘点洞察同步完成 insightStatus=DONE", str(ins.get("insightStatus")))
        counter.check(ins.get("summarySource") == "RULE_TEMPLATE" and ins.get("model") == "OFFLINE_RULE_ENGINE",
                      f"离线盘点洞察明确标 summarySource=RULE_TEMPLATE、model=OFFLINE_RULE_ENGINE（实际 {ins.get('summarySource')}/{ins.get('model')}）")
        counter.check(len(ins.get("analysisClues") or []) > 0 and len(ins.get("pendingVerification") or []) > 0,
                      "离线盘点洞察同样区分分析线索与待核实事项")

    elif stage == "off3":
        from copy import deepcopy
        for need in (False,True):
            counter.section("OFF-3-NEED" if need else "OFF-3-DRAFT")
            eid = ids()["insufficientEmployeeId" if need else "employeeId"]
            cli = hr if need else biz
            pid = int(cli.data("POST","/talent/dev/plans",body={"employeeId":eid})["id"])
            path = f"/talent/dev/plans/{pid}"
            plan = cli.data("GET",path)
            counter.check(plan["employeeId"] == eid and plan["id"] == pid, "绑定员工与计划")
            if need:
                record_ids(insufficientPlanId=pid)
                counter.check(plan["status"]=="NEED_MORE_EVIDENCE" and plan.get("discussionGuide")
                              and (plan.get("guardReport") or {}).get("model")=="OFFLINE_RULE_ENGINE","离线补证提纲")
                denied=hr.call("POST",path+"/confirm",body={"expectedVersion":plan["version"]},expect_code=None)
                counter.check(denied.get("code")==46004,"不足不得确认")
                continue
            record_ids(planId=pid)
            counter.check(plan["status"]=="DRAFT" and plan["aiDraft"].get("model")=="OFFLINE_RULE_ENGINE","离线规则草稿")
            draft=deepcopy(plan["currentDraft"])
            first=next(a for s in draft["stages"] for a in s["actions"])
            first["title"]+="（经理复核）"
            cli.data("PUT",path+"/draft",body={"expectedVersion":plan["version"],"currentDraft":draft,
                                              "editNote":"演示修改标题"})
            edited=cli.data("GET",path)
            counter.check(edited["aiDraft"]==plan["aiDraft"] and edited["currentDraft"]!=plan["currentDraft"],"修改与原稿区分")
            counter.check(itv.raw("GET",path).json().get("code") in (20003,46001,46005),"草稿不共享")
            outside=c["bizApprover"]
            for reader in (itv,outside):
                counter.check(reader.raw("GET",path+"/export").status_code==403,"未共享时本人及范围外经理不可导出")
            cli.data("POST",path+"/confirm",body={"expectedVersion":edited["version"],"shareWithEmployee":True})
            shared=itv.data("GET",path)
            counter.check(shared.get("currentDraft") and not shared.get("guardReport"),"确认后本人只见裁剪稿")
            counter.check(outside.raw("GET",path).json().get("code") in (20003,46001,46005)
                          and outside.raw("GET",path+"/export").status_code==403,"共享后范围外经理仍不可读或导出")
            for reader in (cli,itv):
                download=reader.raw("GET",path+"/export")
                counter.check(download.status_code==200 and "text/markdown" in download.headers.get("content-type","")
                              and len(download.content)>100,"经理和员工分别可导出")
                if reader is itv:
                    counter.check(all(k not in str(shared) and k not in download.text
                                      for k in ("EVAL:","PROJECT:","WISH:")),"本人页面及导出无内部引用 ID")
    else:
        return 2
    for cli in c.values():
        cli.close()
    return counter.summary("offline_mode_smoke")


if __name__ == "__main__":
    from gj_run import run_stage
    raise SystemExit(run_stage(main, 'off1','off2','off3'))
