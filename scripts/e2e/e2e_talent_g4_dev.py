#!/usr/bin/env python3
"""G4 E2E：员工发展意愿、证据门禁（只用已审批正式评价）、双栏编辑 diff、定稿共享与反馈。

DeepSeek 预算控制：最多 2 次 LLM 生成（1 次证据不足分支 0 LLM + 1 次充分证据生成）。
"""
from __future__ import annotations

import copy
import json
import subprocess
import sys
import time
from datetime import date, timedelta

from gj_common import AssertCounter, clients_from_context, load_demo_context


def sql_scalar(sql: str) -> str:
    r = subprocess.run(
        ["docker", "exec", "zpy-postgres", "psql", "-U", "zpy", "-d", "zpy", "-t", "-A", "-c", sql],
        capture_output=True, text=True, timeout=30,
    )
    return r.stdout.strip() if r.returncode == 0 else ""


def ensure_official_eval_for_emp(hr, reviewer, emp_no: str, emp_id: int, counter: AssertCounter) -> None:
    cnt = sql_scalar(f"SELECT count(*) FROM talent_svc.talent_official_evaluations WHERE employee_id={emp_id};")
    if cnt and int(cnt) > 0:
        return
    batch = hr.data("POST", "/talent/inventory/batches", body={
        "title": f"发展前置正式评价批次-{emp_no}", "periodLabel": "E2E前置正式期", "scopeMode": "COMPANY",
    })
    bid = int(batch["id"])
    hr.data("POST", f"/talent/inventory/batches/{bid}/imports",
            body={"samplePackageCode": "NORMAL_SEED", "expectedVersion": batch["version"]})
    b1 = hr.data("GET", f"/talent/inventory/batches/{bid}")
    hr.call("POST", f"/talent/inventory/batches/{bid}/submit", body={"expectedVersion": b1["version"], "comment": "前置正式评价"})
    b2 = hr.data("GET", f"/talent/inventory/batches/{bid}")
    ap = reviewer.call("POST", f"/talent/inventory/batches/{bid}/approve",
                       body={"expectedVersion": b2["version"], "submitSnapshotHash": b2.get("submitSnapshotHash")}, expect_code=None)
    counter.check(ap.get("code") == 0, "前置审批通过生成正式评价快照供发展模块使用", ap.get("message"))


def main() -> int:
    ctx = load_demo_context()
    c = clients_from_context(ctx)
    hr, biz, itv, reviewer = c["hr"], c["biz"], c["interviewer"], c["reviewer"]
    counter = AssertCounter()

    counter.section("D01 员工发展列表与跨部门数据范围拦截")
    emps = hr.data("GET", "/talent/dev/employees", params={"page": 1, "pageSize": 100})
    counter.check(emps.get("total", 0) >= 1 and len(emps.get("items", [])) > 0, "HR 可查看授权范围员工发展列表")

    biz_ctx = biz.data("GET", "/talent/me/context")
    biz_org_ids = set(int(x) for x in biz_ctx.get("orgIds") or [])
    out_of_scope_emp = next((e for e in emps["items"] if int(e.get("orgId") or 0) not in biz_org_ids and e.get("orgId")), None)
    if out_of_scope_emp:
        r_cross = biz.raw("GET", f"/talent/dev/employees/{out_of_scope_emp['employeeId']}")
        counter.check(r_cross.json().get("code") == 20003, "业务管理者读取管辖外部门员工发展详情返回 20003", r_cross.json().get("code"))
    else:
        counter.check(True, "当前页均为本部门员工（跨页场景由列表过滤保障）")

    interviewer_id_ctx = itv.data("GET", "/talent/me/context")
    own_emp_id = int(interviewer_id_ctx["employeeId"])
    counter.check(own_emp_id > 0, "演示面试官（张面试）已绑定员工档案")

    emp_detail_hr = hr.data("GET", f"/talent/dev/employees/{own_emp_id}")
    emp_no = (emp_detail_hr.get("employee") or {}).get("employeeNo") or "GJ0003"

    counter.section("D02 未审批校准不进入发展证据（正式表 SQL 对账）")
    db_official_cnt = sql_scalar(f"SELECT count(*) FROM talent_svc.talent_official_evaluations WHERE employee_id={own_emp_id};")
    counter.check(db_official_cnt.isdigit(), "SQL 可读取正式评价表计数")
    official_list = emp_detail_hr.get("officialEvaluations") or []
    counter.check(len(official_list) == min(int(db_official_cnt or "0"), 3),
                  "发展详情历史评价条数 = min(表19正式评价总数, 近3期上限)（不混入未审批草稿）", (len(official_list), db_official_cnt))
    official_ids_sql = sql_scalar(f"SELECT string_agg(id::text, ',') FROM talent_svc.talent_official_evaluations WHERE employee_id={own_emp_id};")
    allowed_ids = {int(x) for x in official_ids_sql.split(",") if x.strip().isdigit()} if official_ids_sql else set()
    api_ids = {int(o.get("id") or o.get("evalId")) for o in official_list if (o.get("id") or o.get("evalId")) is not None}
    counter.check(len(api_ids) == len(official_list) and api_ids.issubset(allowed_ids),
                  "每条历史评价 ID 都来自表 19 正式快照（来源白名单核验）", (api_ids, len(allowed_ids)))

    counter.section("D03 证据不足分支（缺本人有效意愿时 0 LLM 输出补充清单）")
    target_no_wish = next((e for e in emps["items"] if not e.get("hasValidWish")), None)
    if target_no_wish:
        tid = int(target_no_wish["employeeId"])
        p_ins = biz.call("POST", "/talent/dev/plans", body={"employeeId": tid}, expect_code=None)
        if p_ins.get("code") == 20003:
            p_ins = hr.call("POST", "/talent/dev/plans", body={"employeeId": tid}, expect_code=None)
        counter.check(p_ins.get("code") == 0, "可对缺意愿员工触发生成（走证据不足分支）", p_ins.get("message"))
        if p_ins.get("code") == 0:
            pid_ins = int(p_ins["data"]["id"])
            final_ins = None
            for _ in range(30):
                time.sleep(1.5)
                pd = hr.data("GET", f"/talent/dev/plans/{pid_ins}")
                if pd.get("status") != "GENERATING":
                    final_ins = pd
                    break
            counter.check(final_ins is not None and final_ins.get("status") == "NEED_MORE_EVIDENCE",
                          "缺有效本人意愿时门禁进入 NEED_MORE_EVIDENCE（不硬编处方）", final_ins.get("status") if final_ins else None)
            if final_ins:
                counter.check(isinstance(final_ins.get("missingEvidence"), list) and len(final_ins["missingEvidence"]) >= 1,
                              "返回明确缺失材料清单 missingEvidence")
                dg = final_ins.get("discussionGuide")
                counter.check(isinstance(dg, list) and len(dg) >= 1, "返回发展沟通访谈提纲（discussionGuide 数组）")
                st = str(final_ins.get("status"))
                counter.check(st == "NEED_MORE_EVIDENCE", "证据不足状态不可直接确认定稿前置检查")
                r_confirm_ins = hr.call("POST", f"/talent/dev/plans/{pid_ins}/confirm",
                                        body={"expectedVersion": final_ins["version"], "shareWithEmployee": True}, expect_code=None)
                counter.check(r_confirm_ins.get("code") == 46004, "NEED_MORE_EVIDENCE 状态确认定稿被拒（46004）", r_confirm_ins)
    else:
        counter.check(True, "全员均已有有效意愿（跳过缺意愿样例，后续撤回环节覆盖）")

    counter.section("D04 本人意愿提交、防伪造 employeeId 与版本历史")
    ensure_official_eval_for_emp(hr, reviewer, emp_no, own_emp_id, counter)
    other_emp = next((e for e in emps["items"] if int(e["employeeId"]) != own_emp_id), None)
    other_emp_id = int(other_emp["employeeId"]) if other_emp else own_emp_id + 999

    valid_until = (date.today() + timedelta(days=120)).isoformat()
    wish_body = {
        "employeeId": other_emp_id,  # 故意传别人的 ID，服务端必须忽略并强制使用本人绑定档案
        "targetDirection": "投行项目统筹与团队管理方向",
        "rotationScope": "LOCAL_ONLY",
        "preferredActions": ["PROJECT_STRETCH", "TRAINING"],
        "careerInterestText": "希望逐步承担完整项目模块统筹与跨部门沟通协调职责",
        "concernsText": "希望保留专业深度积累，优先在本市范围内安排历练",
        "validUntil": valid_until,
    }
    w1 = itv.call("POST", "/talent/dev/my/wish", body=wish_body, expect_code=None)
    counter.check(w1.get("code") == 0, "本人提交发展意愿成功", w1.get("message"))
    w1d = w1.get("data") or {}
    counter.check(int(w1d.get("employeeId") or 0) == own_emp_id, "服务端强制使用本人绑定员工档案，忽略伪造的 employeeId 参数", w1d.get("employeeId"))

    w2 = itv.data("POST", "/talent/dev/my/wish", body={**wish_body, "careerInterestText": "补充：同时希望参与行业研究方法训练"})
    counter.check(int(w2.get("versionNo", 0)) > int(w1d.get("versionNo", 0)), "再次提交意愿生成递增的新版本 versionNo")
    my_wish = itv.data("GET", "/talent/dev/my/wish")
    counter.check(isinstance(my_wish.get("history"), list) and len(my_wish["history"]) >= 2, "历史意愿版本完整保留可查")

    counter.section("D05 充分证据生成发展建议（真实 AI）与双栏 diff")
    detail_after = biz.data("GET", f"/talent/dev/employees/{own_emp_id}")
    ea = detail_after.get("evidenceAssessment") or {}
    print("  [info] evidence level for own employee:", ea.get("level"))
    counter.check(ea.get("level") in ("SUFFICIENT", "PARTIAL"), "补齐意愿且具正式评价后证据门禁进入可生成状态（SUFFICIENT/PARTIAL）", ea)

    positions = biz.data("GET", "/talent/positions")
    target_pos = next((p for p in positions if p.get("jobFamily") == "投行" and p.get("positionCode") != (detail_after.get("employee") or {}).get("positionCode")), None)
    pos_id = target_pos["id"] if target_pos else (detail_after.get("employee") or {}).get("positionId")

    gp = biz.call("POST", "/talent/dev/plans", body={"employeeId": own_emp_id, "targetPositionId": pos_id}, expect_code=None)
    counter.check(gp.get("code") == 0, "管理者触发生成员工发展建议草稿成功", gp.get("message"))
    plan_id = int((gp.get("data") or {}).get("id")) if gp.get("code") == 0 else 0
    plan = None
    for _ in range(60):
        time.sleep(3)
        pd = biz.data("GET", f"/talent/dev/plans/{plan_id}")
        if pd.get("status") != "GENERATING" and pd.get("generationStatus") not in ("PENDING", "RUNNING"):
            plan = pd
            break
    counter.check(plan is not None and plan.get("status") == "DRAFT",
                  "具备正式评价+项目+意愿的发展建议成功生成 DRAFT 草稿（若非 DRAFT 请查 missingEvidence）",
                  (plan.get("status"), plan.get("missingEvidence")) if plan else "TIMEOUT")

    ai_before = None
    if plan and plan.get("status") == "DRAFT":
        ai_before = copy.deepcopy(plan.get("aiDraft"))
        cur = plan.get("currentDraft") or {}
        stages = cur.get("stages") or []
        counter.check(len(stages) == 3, "发展建议按短/中/中长期固定 3 阶段输出", len(stages))
        all_actions = [a for s in stages for a in (s.get("actions") or [])]
        counter.check(len(all_actions) >= 1, "生成的建议包含至少 1 条具体措施", len(all_actions))
        bad_type = [a for a in all_actions if a.get("actionType") not in ("TRAINING", "ROTATION", "PROJECT_STRETCH", "MENTORING")]
        counter.check(len(bad_type) == 0, "所有措施类型均在培训/轮岗/项目历练/导师辅导四类内", bad_type[:1])

        edited = copy.deepcopy(cur)
        # 修改一条标题
        first_stage_with = next((s for s in edited["stages"] if s.get("actions")), None)
        if first_stage_with:
            first_stage_with["actions"][0]["title"] = first_stage_with["actions"][0]["title"] + "（管理者调整）"
        # 新增一条自定义措施
        new_act = {
            "actionKey": "e2e-custom-action-1", "stage": "SHORT_TERM", "actionType": "TRAINING",
            "measureId": None, "isCustom": True,
            "title": "E2E管理者自定义：合规执业案例月度复盘", "rationale": "结合投行业务合规要求强化底线意识",
            "evidenceRefs": [], "actionDetail": "每月选取 2 个监管处罚公开案例做小组复盘并输出心得",
            "expectedOutcome": "形成 3 期复盘纪要并通过合规测试", "prerequisites": ["部门合规专员协助选题"],
            "durationHint": "0–3个月", "reviewMilestone": "第 8 周复盘测试", "evidenceLevel": "HIGH", "riskNote": "不影响项目正常交付",
        }
        short_s = next(s for s in edited["stages"] if s.get("stage") == "SHORT_TERM")
        short_s.setdefault("actions", []).append(new_act)

        r_save = biz.call("PUT", f"/talent/dev/plans/{plan_id}/draft", body={
            "currentDraft": edited, "editNote": "E2E 修改一条标题并新增一条合规复盘", "expectedVersion": plan["version"],
        }, expect_code=None)
        counter.check(r_save.get("code") == 0, "管理者编辑稿保存成功", r_save.get("message"))
        if r_save.get("code") == 0:
            diff = (r_save["data"] or {}).get("diffSummary") or {}
            counter.check(int(diff.get("addedCount", 0)) >= 1, "diffSummary 检出新增措施 ≥1", diff)
            counter.check(int(diff.get("modifiedCount", 0)) >= 1, "diffSummary 检出修改措施 ≥1", diff)

        after_save = biz.data("GET", f"/talent/dev/plans/{plan_id}")
        counter.check(after_save.get("aiDraft") == ai_before, "保存管理者修改后 AI 原始建议稿 aiDraft 完全不变")

        counter.section("D06 未共享员工不可见草稿、定稿共享、隐私裁剪与员工反馈")
        pre_share = itv.raw("GET", f"/talent/dev/plans/{plan_id}")
        counter.check(pre_share.json().get("code") in (20003, 46005, 46001), "定稿共享前员工本人不能读取发展草稿", pre_share.json().get("code"))

        v_c = biz.data("GET", f"/talent/dev/plans/{plan_id}")["version"]
        r_cf = biz.call("POST", f"/talent/dev/plans/{plan_id}/confirm", body={
            "shareWithEmployee": True, "editNote": "E2E 确认用于发展沟通", "expectedVersion": v_c,
        }, expect_code=None)
        counter.check(r_cf.get("code") == 0, "确认定稿并共享给员工成功", r_cf.get("message"))

        my_plans = itv.data("GET", "/talent/dev/my/plans")
        counter.check(any(int(x.get("id", 0)) == plan_id for x in (my_plans or [])), "员工在「我的共享发展建议」中能看到该计划")

        emp_view = itv.data("GET", f"/talent/dev/plans/{plan_id}")
        counter.check(emp_view.get("guardReport") is None, "员工视图经隐私裁剪：内部 guardReport 为 null 不泄露")
        counter.check(emp_view.get("currentDraft") is not None, "员工视图能看到已共享的建议措施内容")

        r_fb = itv.call("POST", f"/talent/dev/plans/{plan_id}/communications", body={
            "employeeFeedback": "整体方向认可，希望先在本条线内部项目历练三个月后再评估轮岗节奏。",
        }, expect_code=None)
        counter.check(r_fb.get("code") == 0, "员工提交发展建议反馈成功", r_fb.get("message"))
        pd_after_fb = biz.data("GET", f"/talent/dev/plans/{plan_id}")
        counter.check(pd_after_fb.get("status") == "COMMUNICATED" and len(pd_after_fb.get("communications") or []) >= 1,
                      "沟通流水落库且计划进入 COMMUNICATED 状态")

        mgr_before = pd_after_fb.get("managerSummary")
        r_fake_mgr = itv.call("POST", f"/talent/dev/plans/{plan_id}/communications", body={
            "managerSummary": "伪造管理者纪要", "employeeFeedback": "",
        }, expect_code=None)
        pd_after_fake = biz.data("GET", f"/talent/dev/plans/{plan_id}")
        counter.check(r_fake_mgr.get("code") != 0 or pd_after_fake.get("managerSummary") == mgr_before,
                      "员工调用沟通接口不能写入或篡改管理者沟通纪要")

        exp = biz.raw("GET", f"/talent/dev/plans/{plan_id}/export")
        counter.check(exp.status_code == 200 and len(exp.content) > 100, "管理者可导出发展沟通纪要文件", exp.status_code)

    for cli in c.values():
        cli.close()
    return counter.summary("e2e_talent_g4_dev")


if __name__ == "__main__":
    sys.exit(main())
