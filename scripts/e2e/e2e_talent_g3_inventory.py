#!/usr/bin/env python3
"""G3 E2E：人才盘点确定性规则、人数对账、比例与梯队、敏感列忽略、校准审批与触发器（零 LLM 成本）。
仅由 run_all_gj_e2e.py 在隔离栈中运行。请用 --only 选择阶段并补齐依赖。
"""
from __future__ import annotations

import subprocess
import sys
from concurrent.futures import ThreadPoolExecutor

from gj_common import AssertCounter, clients_from_context, load_demo_context
from xlsx_helper import build_xlsx


def collect_issues(client, batch_id: int, severity: str | None = None) -> list[dict]:
    items: list[dict] = []
    page = 1
    while True:
        params = {"page": page, "pageSize": 100}
        if severity:
            params["severity"] = severity
        data = client.data("GET", f"/talent/inventory/batches/{batch_id}/issues", params=params)
        batch_items = data.get("items", [])
        items.extend(batch_items)
        if not batch_items or len(items) >= int(data.get("total", len(items))):
            break
        page += 1
    return items


from gj_run import record_ids, psql, scalar


def upload_one(client, title: str, file_bytes: bytes, filename: str, scope_mode: str = "COMPANY", scope_org_id=None) -> tuple[dict, dict]:
    batch = client.data("POST", "/talent/inventory/batches", body={
        "title": title, "periodLabel": "E2E测试周期", "scopeMode": scope_mode,
        "scopeOrgId": scope_org_id, "samplePackageCode": None,
    })
    bid = int(batch["id"])
    files = [("files", (filename, file_bytes, "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"))]
    imp = client.call("POST", f"/talent/inventory/batches/{bid}/imports",
                      files=files, params={"expectedVersion": batch["version"]}, expect_code=None)
    if imp.get("code") != 0:
        # 后端可能要求 multipart 表单字段 expectedVersion
        files2 = files + [("expectedVersion", (None, str(batch["version"]))) ]
        imp = client.call("POST", f"/talent/inventory/batches/{bid}/imports", files=files2, expect_code=None)
    return batch, imp


def main() -> int:
    ctx = load_demo_context()
    c = clients_from_context(ctx)
    hr, biz, reviewer, biz_app = c["hr"], c["biz"], c["reviewer"], c["bizApprover"]
    counter = AssertCounter()

    counter.section("I01 受控测试包列表与模板下载")
    samples = hr.data("GET", "/talent/inventory/samples")
    counter.check(isinstance(samples, list) and len(samples) >= 3, "受控测试包列表非空（≥3）", samples)
    codes = {s["code"] for s in samples} if isinstance(samples, list) else set()
    counter.check("NORMAL_SEED" in codes and "HEADCOUNT_MISSING_ISSUES" in codes and "RATIO_SUCCESSOR_ISSUES" in codes,
                  "3 个标准测试包编码齐全", codes)
    tpl = hr.raw("GET", "/talent/inventory/template", params={"format": "xlsx"})
    counter.check(tpl.status_code == 200 and tpl.content[:2] == b"PK", "Excel 模板下载返回合法 XLSX", tpl.status_code)

    sample_files = {}
    for code in sorted(codes & {"NORMAL_SEED", "HEADCOUNT_MISSING_ISSUES", "RATIO_SUCCESSOR_ISSUES"}):
        rf = hr.raw("GET", f"/talent/inventory/samples/{code}/file")
        counter.check(rf.status_code == 200 and rf.content[:2] == b"PK", f"测试包 {code} 可下载 xlsx 原件", rf.status_code)
        sample_files[code] = rf.content

    counter.section("I02 正常基准包：0 问题与统计完整性")
    b_normal = hr.data("POST", "/talent/inventory/batches", body={
        "title": "E2E正常基准盘点", "periodLabel": "2026H2模拟", "scopeMode": "COMPANY",
    })
    nb_id = int(b_normal["id"])
    imp_n = hr.data("POST", f"/talent/inventory/batches/{nb_id}/imports",
                    body={"samplePackageCode": "NORMAL_SEED", "expectedVersion": b_normal["version"]})
    counter.check(imp_n.get("blockerCount") == 0, "正常基准包 BLOCKER=0", imp_n)
    counter.check(imp_n.get("warningCount") == 0, "正常基准包 WARNING=0", imp_n)

    st_n = hr.data("GET", f"/talent/inventory/batches/{nb_id}/stats", params={"mode": "RAW"})
    total_n = int(st_n["headcount"])
    counter.check(total_n >= 100, "正常包员工总数 ≥100", total_n)
    perf_sum = sum(int(x["count"]) for x in st_n["perfDist"])
    counter.check(perf_sum == total_n, "绩效分布人数加总等于原始总人数", (perf_sum, total_n))
    counter.check(len(st_n["nineBox"]["cells"]) == 9, "九宫格固定 9 格")
    nb_sum = sum(int(cell["count"]) for cell in st_n["nineBox"]["cells"])
    counter.check(nb_sum == total_n, "九宫格人数加总等于原始总人数", (nb_sum, total_n))
    for item in st_n["potentialDist"]:
        counter.check("numerator" in item and "denominator" in item and "pct" in item, "每个比例项均含分子分母与 pct")

    # 下载同一测试包 Excel 后重新上传 → 与 samplePackageCode 导入统计一致
    b_reup = hr.data("POST", "/talent/inventory/batches", body={
        "title": "E2E下载后再上传验证", "periodLabel": "2026H2模拟", "scopeMode": "COMPANY",
    })
    reup_id = int(b_reup["id"])
    files = [("files", ("reup.xlsx", sample_files["NORMAL_SEED"], "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"))]
    reup_imp = hr.call("POST", f"/talent/inventory/batches/{reup_id}/imports", files=files + [("expectedVersion", (None, str(b_reup["version"])))], expect_code=None)
    counter.check(reup_imp.get("code") == 0, "下载的测试包 Excel 可重新经 multipart 上传解析", reup_imp.get("message"))
    if reup_imp.get("code") == 0:
        st_reup = hr.data("GET", f"/talent/inventory/batches/{reup_id}/stats", params={"mode": "RAW"})
        counter.check(int(st_reup["headcount"]) == total_n, "下载再上传后的统计人数与样包直导一致")

    counter.section("I03 人数不一致与缺失异常包：双口径与阻断提交")
    b_hm = hr.data("POST", "/talent/inventory/batches", body={
        "title": "E2E人数缺失异常包", "periodLabel": "2026H2模拟", "scopeMode": "COMPANY",
    })
    hm_id = int(b_hm["id"])
    imp_hm = hr.data("POST", f"/talent/inventory/batches/{hm_id}/imports",
                     body={"samplePackageCode": "HEADCOUNT_MISSING_ISSUES", "expectedVersion": b_hm["version"]})
    counter.check(int(imp_hm.get("blockerCount", 0)) > 0, "人数缺失包产生 BLOCKER", imp_hm)

    hm_issues = collect_issues(hr, hm_id)
    rule_codes = {i["ruleCode"] for i in hm_issues}
    counter.check("R05_REPORTED_HEADCOUNT_MISMATCH" in rule_codes, "检出 R05 上报人数与底表不一致规则", sorted(rule_codes))
    counter.check("R01_REQUIRED_MISSING" in rule_codes, "检出 R01 必填缺失规则")
    counter.check("R02_DUPLICATE_KEY" in rule_codes, "检出 R02 重复工号规则")

    rec_hm = hr.data("GET", f"/talent/inventory/batches/{hm_id}/reconcile")
    mismatch_rows = [r for r in rec_hm["rows"] if r.get("mismatch")]
    counter.check(len(mismatch_rows) >= 1, "人数对账表存在 mismatch=true 行")
    if mismatch_rows:
        mr = mismatch_rows[0]
        counter.check(mr["rosterRowCount"] != mr["reportedHeadcount"] or mr["diff"] != 0, "对账行同时展示底表人数与上报人数差异", mr)

    st_hm = hr.data("GET", f"/talent/inventory/batches/{hm_id}/stats", params={"mode": "RAW"})
    dedup = hr.data("GET", f"/talent/inventory/batches/{hm_id}/stats", params={"mode": "DEDUP_PREVIEW"})
    counter.check(dedup.get("mode") == "DEDUP_PREVIEW" and bool(st_hm.get("dataHash"))
                  and st_hm["dataHash"] == dedup.get("dataHash"), "去重预览与原始统计使用同一批底表")
    counter.check(dedup["headcount"] == st_hm["distinctEmployeeCount"] < st_hm["headcount"]
                  and dedup["headcount"] + dedup["duplicateRowCount"] + dedup["missingEmployeeNoCount"]
                  == st_hm["headcount"], "去重预览可从原始人数扣除重复与空工号行复算")
    for stats in (st_hm, dedup):
        cells = stats["nineBox"]["cells"]
        denominator = stats["nineBoxDenominator"]
        counter.check(len(cells) == 9 and sum(c["count"] for c in cells) == denominator
                      and all(c["denominator"] == denominator and c["count"] == len(c["employeeNos"]) for c in cells)
                      and denominator + stats["nineBoxExcludedCount"] == stats["headcount"],
                      f"{stats['mode']} 九格合计、明细人数、分母与未入格人数一致")
    rec_sum = rec_hm.get("summary", {}).get("rosterRows")
    if rec_sum is not None:
        counter.check(int(st_hm["headcount"]) == int(rec_sum), "默认 RAW 分布总人数与对账底表行数一致（未偷偷去重）")

    sub_fail = hr.call("POST", f"/talent/inventory/batches/{hm_id}/submit",
                       body={"expectedVersion": b_hm.get("version", 1)}, expect_code=None)
    counter.check(sub_fail.get("code") == 45020, "存在 OPEN BLOCKER 时提交审批被拒（45020）", sub_fail)

    blocker_issues = [i for i in hm_issues if i.get("severity") == "BLOCKER"]
    if blocker_issues:
        ack_fail = hr.call("POST", f"/talent/inventory/batches/{hm_id}/issues/{blocker_issues[0]['id']}/ack",
                           body={"handleNote": "尝试跳过阻断项", "expectedVersion": 999}, expect_code=None)
        counter.check(ack_fail.get("code") in (45023, 45010, 40004), "BLOCKER 不允许通过 ACK 跳过", ack_fail)

    counter.section("I04 业务管理者本部门权限与跨部门文件拦截")
    tree = biz.data("GET", "/talent/orgs/tree")
    def find_org_code(nodes, code):
        for n in nodes:
            if n.get("orgCode") == code:
                return n
            f = find_org_code(n.get("children") or [], code)
            if f:
                return f
        return None
    ib_node = find_org_code(tree, "IB")
    rs_node = find_org_code(tree, "RS")
    counter.check(ib_node is not None, "业务管理者可查看本部门树节点 IB")

    # 业务管理者建本部门批次
    biz_b = biz.call("POST", "/talent/inventory/batches", body={
        "title": "李投行本部门盘点批次", "periodLabel": "2026H2模拟", "scopeMode": "DEPT",
        "scopeOrgId": int(ib_node["id"]) if ib_node else None,
    }, expect_code=None)
    counter.check(biz_b.get("code") == 0, "业务管理者可建本部门盘点批次", biz_b)

    # 业务管理者上传含其他部门（RS）行的文件 → 整批拒绝 45012 且 staging 不增加
    cross_rows = [
        ["工号", "姓名", "部门编码", "岗位编码", "职级", "绩效等级", "潜力等级"],
        ["GJ0002", "模拟员工2", "IB", "IB-EXEC", "VP", "A", "MEDIUM"],
        ["GJ9998", "跨部门人员", "RS", "RS-ANALYST", "A", "B", "MEDIUM"],
    ]
    if ib_node and rs_node:
        b_cross = biz.data("POST", "/talent/inventory/batches", body={
            "title": "跨部门越权测试批次", "periodLabel": "E2E", "scopeMode": "DEPT", "scopeOrgId": int(ib_node["id"]),
        })
        xbytes = build_xlsx([("员工底表", cross_rows)])
        r_cross = biz.call("POST", f"/talent/inventory/batches/{b_cross['id']}/imports",
                           files=[("files", ("cross.xlsx", xbytes, "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet")),
                                  ("expectedVersion", (None, str(b_cross["version"])))], expect_code=None)
        counter.check(r_cross.get("code") == 45012, "BIZ_MANAGER 上传含非管辖部门行整批拒绝返回 45012", r_cross)
        rows_after = biz.data("GET", f"/talent/inventory/batches/{b_cross['id']}/staging-rows", params={"page": 1, "pageSize": 20})
        counter.check(int(rows_after.get("total", 0)) == 0, "越权导入被拒后 staging 表 0 行写入", rows_after)

    counter.section("I05 敏感身份证列忽略不入库与 CSV 公式中和")
    custom_rows = [
        ["工号", "姓名", "部门编码", "岗位编码", "职级", "绩效等级", "潜力等级", "身份证号"],
        ["GJ0001", "测试员工一", "HRD", "HR-ADMIN", "P3", "=SUM(1,2)", "MEDIUM", "110101199001011234"],
        ["GJ0002", "测试员工二", "IB", "IB-EXEC", "VP", "B", "LOW", "110101199002022345"],
    ]
    # 为避免新员工工号未在岗位表导致解析失败，使用样包岗位编码（HRD 若无 HR-ADMIN 则改用 GJ0001 对应岗位编码从批次详情外查询不到，这里只用 IB 部门合法岗位）
    custom_rows[1][2] = "IB"
    custom_rows[1][3] = "IB-EXEC"
    custom_rows[1][4] = "VP"
    custom_bytes = build_xlsx([("员工底表", custom_rows)])
    # 通过 hr 上传到独立全公司批次
    b_sec = hr.data("POST", "/talent/inventory/batches", body={
        "title": "敏感列与CSV注入验证", "periodLabel": "E2E-SEC", "scopeMode": "COMPANY",
    })
    sec_id = int(b_sec["id"])
    r_sec = hr.call("POST", f"/talent/inventory/batches/{sec_id}/imports",
                    files=[("files", ("sec_test.xlsx", custom_bytes, "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet")),
                           ("expectedVersion", (None, str(b_sec["version"])))], expect_code=None)
    counter.check(r_sec.get("code") == 0, "含身份证号列的测试文件可导入（敏感列被忽略）", r_sec.get("message"))
    if r_sec.get("code") == 0:
        d = r_sec["data"]
        ignored = d.get("ignoredSensitiveColumns") or []
        counter.check(len(ignored) >= 1, "返回忽略敏感列提示非空", d.get("ignoredSensitiveColumns"))
        st_rows = hr.data("GET", f"/talent/inventory/batches/{sec_id}/staging-rows", params={"page": 1, "pageSize": 50})
        all_raw_str = str(st_rows)
        counter.check("110101199001011234" not in all_raw_str and "11010119900101" not in all_raw_str,
                      "staging rawJson 绝不包含身份证号字符串（API 级验证）")
        exp_csv = hr.raw("GET", f"/talent/inventory/batches/{sec_id}/export", params={"type": "issues"})
        counter.check(exp_csv.status_code == 200 and exp_csv.content.startswith(b"\xef\xbb\xbf"), "异常导出 CSV 带 UTF-8 BOM", exp_csv.status_code)
        if exp_csv.status_code == 200:
            csv_text = exp_csv.content.decode("utf-8-sig", errors="replace")
            import re
            bad = re.findall(r"(?:^|\n|,)\"?=(?:SUM|HYPERLINK|1)", csv_text)
            counter.check(len(bad) == 0, "CSV 中以 = 开头的公式已做中和（未出现在未转义列首）", bad[:5])

    counter.section("I06 比例与梯队异常包、校准与禁自审审批全流程")
    b_rt = hr.data("POST", "/talent/inventory/batches", body={
        "title": "E2E比例与梯队异常包", "periodLabel": "2026H2模拟", "scopeMode": "COMPANY",
    })
    rt_id = int(b_rt["id"])
    hr.data("POST", f"/talent/inventory/batches/{rt_id}/imports",
            body={"samplePackageCode": "RATIO_SUCCESSOR_ISSUES", "expectedVersion": b_rt["version"]})
    rt_issues = collect_issues(hr, rt_id)
    rt_rules = {i["ruleCode"] for i in rt_issues}
    counter.check("R07_RATIO_OUT_OF_RANGE" in rt_rules, "比例异常包检出 R07 比例越界", sorted(rt_rules))
    counter.check("R09_KEY_POSITION_SUCCESSOR_GAP" in rt_rules, "比例异常包检出 R09 后备缺口")

    # 未全部确认 WARNING 不能提交
    v_rt = hr.data("GET", f"/talent/inventory/batches/{rt_id}")["version"]
    r_sub_early = hr.call("POST", f"/talent/inventory/batches/{rt_id}/submit",
                          body={"expectedVersion": v_rt, "comment": "未确认先提交"}, expect_code=None)
    counter.check(r_sub_early.get("code") in (45020, 45010), "WARNING 未全部 ACK 时提交被拒", r_sub_early)

    # 逐批 ACK OPEN WARNING（循环拉 OPEN 避免分页位移）
    acked = 0
    for _ in range(100):
        open_page = hr.data("GET", f"/talent/inventory/batches/{rt_id}/issues",
                            params={"severity": "WARNING", "status": "OPEN", "page": 1, "pageSize": 50})
        batch_open = open_page.get("items", [])
        if not batch_open:
            break
        bv = hr.data("GET", f"/talent/inventory/batches/{rt_id}")["version"]
        for iss in batch_open:
            if iss.get("status") != "OPEN":
                continue
            r_ack = hr.call("POST", f"/talent/inventory/batches/{rt_id}/issues/{iss['id']}/ack",
                            body={"handleNote": "E2E已核实：属业务结构波动，非数据造假，提交复核说明", "expectedVersion": bv}, expect_code=None)
            if r_ack.get("code") == 0:
                acked += 1
            # 每次 ack 后 batch version 可能递增，重新取最新版本供下一次 ack
            bv = hr.data("GET", f"/talent/inventory/batches/{rt_id}")["version"]
    counter.check(acked > 0, "WARNING 逐条填写说明确认成功", acked)

    # 校准一名员工（取一名当前绩效非 A 的员工）
    st_emp = hr.data("GET", f"/talent/inventory/batches/{rt_id}/staging-rows",
                     params={"entityType": "EMPLOYEE", "page": 1, "pageSize": 100})
    target_emp = None
    for row in st_emp.get("items", []):
        pj = row.get("parsedJson") or row.get("parsed_json") or {}
        perf = pj.get("performance_rating") or pj.get("performanceRating")
        if perf and perf != "A" and row.get("bizKey"):
            target_emp = row
            break
    counter.check(target_emp is not None, "找到非 A 绩效员工用于校准测试")
    if target_emp:
        emp_no = target_emp["bizKey"]
        r_no_reason = hr.call("PUT", f"/talent/inventory/batches/{rt_id}/calibrations/{emp_no}", body={
            "proposedPerf": "A", "proposedPotential": None, "proposedReadiness": None,
            "reasonDetail": "短", "evidenceNote": "",
        }, expect_code=None)
        counter.check(r_no_reason.get("code") == 45021, "缺校准理由依据保存被拒（45021）", r_no_reason)

        st_rt_before = hr.data("GET", f"/talent/inventory/batches/{rt_id}/stats", params={"mode": "RAW"})
        saved_cal = hr.call("PUT", f"/talent/inventory/batches/{rt_id}/calibrations/{emp_no}", body={
            "proposedPerf": "A", "proposedPotential": "HIGH", "proposedReadiness": None,
            "reasonCode": "EVIDENCE_SUPPLEMENT",
            "reasonDetail": "补充该员工本季度核心项目交付成果与跨团队评价记录",
            "evidenceNote": "人才盘点校准会纪要第 3 条讨论结论与项目结项报告摘要",
        }, expect_code=None)
        counter.check(saved_cal.get("code") == 0, "理由依据完整的校准保存成功", saved_cal.get("message"))

        st_draft = hr.data("GET", f"/talent/inventory/batches/{rt_id}/stats", params={"mode": "CALIBRATION_DRAFT"})
        counter.check(int(st_draft.get("headcount", 0)) > 0 and "nineBox" in st_draft, "校准草案分布可计算且不改原数据")
        st_after_raw = hr.data("GET", f"/talent/inventory/batches/{rt_id}/stats", params={"mode": "RAW"})
        counter.check(st_after_raw["perfDist"] == st_rt_before["perfDist"],
                      "保存校准草稿后同批次 RAW 原始分布完全不变（未被草稿污染）")

    v_now = hr.data("GET", f"/talent/inventory/batches/{rt_id}")["version"]
    sub_ok = hr.call("POST", f"/talent/inventory/batches/{rt_id}/submit",
                     body={"expectedVersion": v_now, "comment": "异常已核实说明，申请盘点审批"}, expect_code=None)
    counter.check(sub_ok.get("code") == 0, "条件满足后提交审批成功进入待审批", sub_ok.get("message"))

    b_pending = hr.data("GET", f"/talent/inventory/batches/{rt_id}")
    counter.check(b_pending["status"] == "PENDING_APPROVAL", "批次状态为 PENDING_APPROVAL")

    # 提交后锁定：再次提交或改校准被拒
    r_locked_cal = hr.call("PUT", f"/talent/inventory/batches/{rt_id}/calibrations/{emp_no if target_emp else 'GJ0001'}", body={
        "proposedPerf": "S", "reasonCode": "OTHER", "reasonDetail": "审批锁定测试说明文字十以上", "evidenceNote": "测试依据说明十个字以上",
    }, expect_code=None)
    counter.check(r_locked_cal.get("code") in (45010, 45021), "PENDING_APPROVAL 期间禁止修改校准（锁定）", r_locked_cal)

    # 禁自审：王人力（有 inv:approve）批自己提交的批次 → 45022
    r_self_app = hr.call("POST", f"/talent/inventory/batches/{rt_id}/approve", body={
        "expectedVersion": b_pending["version"], "submitSnapshotHash": b_pending.get("submitSnapshotHash"),
    }, expect_code=None)
    counter.check(r_self_app.get("code") == 45022, "提交人审批自己提交的批次被禁自审拒绝（45022）", r_self_app)

    # 审批人赵复核批准 → 正式快照落库
    r_ap = reviewer.call("POST", f"/talent/inventory/batches/{rt_id}/approve", body={
        "expectedVersion": b_pending["version"], "submitSnapshotHash": b_pending.get("submitSnapshotHash"), "comment": "复核通过",
    }, expect_code=None)
    counter.check(r_ap.get("code") == 0, "非本人提交的审批人批准成功", r_ap)
    b_done = hr.data("GET", f"/talent/inventory/batches/{rt_id}")
    counter.check(b_done["status"] == "APPROVED", "批准后批次为 APPROVED")

    record_ids(batchId=rt_id, revision=int(b_done["currentRevision"]))
    st_off = hr.data("GET", f"/talent/inventory/batches/{rt_id}/stats", params={"mode": "OFFICIAL"})
    counter.check(int(st_off.get("headcount", 0)) >= 1, "正式生效分布 OFFICIAL 可查询且人数>0")

    db_cnt = psql(f"SELECT count(*) FROM talent_svc.talent_official_evaluations WHERE batch_id = {rt_id};")
    counter.check(db_cnt.returncode == 0 and int(db_cnt.stdout.strip() or "0") > 0, "数据库正式评价快照表确实写入记录", db_cnt.stdout)

    counter.section("I07 并发审批幂等与数据库触发器防改删实证")
    b_con = hr.data("POST", "/talent/inventory/batches", body={
        "title": "E2E并发审批测试", "periodLabel": "2026H2模拟", "scopeMode": "COMPANY",
    })
    con_id = int(b_con["id"])
    hr.data("POST", f"/talent/inventory/batches/{con_id}/imports",
            body={"samplePackageCode": "NORMAL_SEED", "expectedVersion": b_con["version"]})
    b_con_sub = hr.data("GET", f"/talent/inventory/batches/{con_id}")
    sub_con = hr.call("POST", f"/talent/inventory/batches/{con_id}/submit",
                      body={"expectedVersion": b_con_sub["version"]}, expect_code=None)
    counter.check(sub_con.get("code") == 0, "正常包批次提交审批成功")
    b_con_p = hr.data("GET", f"/talent/inventory/batches/{con_id}")

    def do_approve(cli):
        return cli.call("POST", f"/talent/inventory/batches/{con_id}/approve", body={
            "expectedVersion": b_con_p["version"], "submitSnapshotHash": b_con_p.get("submitSnapshotHash"),
        }, expect_code=None)

    from guojin_checks import two_approvers
    actors = [cli.data("GET", "/talent/me/context") for cli in (reviewer,c["reviewer2"])]
    if not two_approvers(actors,int(ctx["companyId"]),hr.data("GET", "/talent/me/context")["userId"]):
        counter.check(False,"并发前必须有两位有权且独立的审批人")
        return counter.summary("g3")
    counter.check(do_approve(biz_app).get("code")==20003,"部门审批人不得批准全公司批次")
    with ThreadPoolExecutor(max_workers=2) as pool:
        fut1 = pool.submit(do_approve, reviewer)
        fut2 = pool.submit(do_approve, c["reviewer2"])
        r1 = fut1.result()
        r2 = fut2.result()
    succ_codes = sum(1 for r in (r1, r2) if r.get("code") == 0)
    counter.check(succ_codes == 2, "两次有权请求均成功，后者幂等返回")
    counter.check(do_approve(biz_app).get("code")==20003,"部门审批人不能借幂等响应读出全公司批次")
    cnt_con = psql(f"SELECT count(*) FROM talent_svc.talent_official_evaluations WHERE batch_id = {con_id};")
    cnt_distinct = psql(f"SELECT count(DISTINCT employee_id) FROM talent_svc.talent_official_evaluations WHERE batch_id = {con_id};")
    counter.check(cnt_con.stdout.strip() == cnt_distinct.stdout.strip(), "并发/重复审批不会产生重复正式评价记录", (cnt_con.stdout.strip(), cnt_distinct.stdout.strip()))

    company_id = int(ctx["companyId"])
    revision = int(b_con_p["currentRevision"])
    employees = scalar(f"SELECT count(*) FROM talent_svc.talent_inventory_staging_rows WHERE batch_id={con_id} AND revision={revision} AND entity_type='EMPLOYEE'")
    counter.check(cnt_con.returncode == cnt_distinct.returncode == 0 and employees.isdigit()
                  and int(employees)>0 and employees==cnt_con.stdout.strip(), "所有员工均有且只有一个正式快照")
    counter.check(scalar(f"SELECT count(*) FROM talent_svc.talent_inventory_approvals WHERE batch_id={con_id} AND revision={revision} AND action='APPROVE'")=="1", "同版只有一条批准记录")
    counter.check(scalar(f"SELECT count(*) FROM talent_svc.talent_audit_events WHERE company_id={company_id} AND target_type='INVENTORY_BATCH' AND target_id='{con_id}' AND action='INV_APPROVED'")=="1", "本次并发审批只产生一条目标审计")

    # 触发器拒绝 UPDATE / DELETE（真实 PG 执行，预期非零退出）
    upd_trig = psql(f"BEGIN; UPDATE talent_svc.talent_official_evaluations SET performance_rating='D' WHERE batch_id={con_id}; ROLLBACK;")
    counter.check(upd_trig.returncode != 0 and "append-only" in (upd_trig.stderr + upd_trig.stdout),
                  "触发器拦截对正式评价快照的 UPDATE", (upd_trig.returncode, upd_trig.stderr[:120]))
    del_trig = psql(f"BEGIN; DELETE FROM talent_svc.talent_audit_events WHERE company_id={company_id} AND target_id='{con_id}' AND action='INV_APPROVED'; ROLLBACK;")
    counter.check(del_trig.returncode != 0 and "append-only" in (del_trig.stderr + del_trig.stdout),
                  "触发器拦截对审计事件表的 DELETE", (del_trig.returncode, del_trig.stderr[:120]))

    # 盘点批次详情中 HR 与管理者范围交叉验证
    hr_insights_meta = hr.call("GET", f"/talent/inventory/batches/{nb_id}/insights", expect_code=None)
    counter.check(hr_insights_meta.get("code") == 0 and "dataFacts" in (hr_insights_meta.get("data") or {}),
                  "AI 解读接口的 dataFacts 由规则事实提供（即使未生成 AI 也可读）", hr_insights_meta.get("code"))

    # A separate synthetic batch for UI pagination. It is never submitted.
    roster = [["工号", "姓名", "部门编码", "岗位编码", "职级", "绩效等级", "潜力等级"]]
    roster.extend([["GJ0003", "合成回归", "IB", "IB-EXEC", "VP", "B", "MEDIUM"] for _ in range(51)])
    group, uploaded = upload_one(hr, "重复来源分页复核", build_xlsx([("员工底表", roster)]), "group.xlsx")
    group_id = int(group["id"])
    duplicates = hr.data("GET", f"/talent/inventory/batches/{group_id}/issues",
                         params={"ruleCode": "R02_DUPLICATE_KEY", "pageSize": 100})
    counter.check(uploaded.get("code") == 0 and duplicates["total"] == 51
                  and all(i["relatedTruncated"] and not i["relatedRowIds"] for i in duplicates["items"]),
                  "51 行重复组仅按页读取")
    record_ids(duplicateBatchId=group_id)

    for cli in c.values():
        cli.close()
    return counter.summary("e2e_talent_g3_inventory")


if __name__ == "__main__":
    from gj_run import run_stage
    raise SystemExit(run_stage(main, 'g3'))
