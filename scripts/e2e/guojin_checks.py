"""国金只读验收。仅处理接口返回的业务字段，失败信息不打印员工详情。"""
from decimal import Decimal, DecimalException, ROUND_HALF_UP


def score_matches(report):
    """按 Java 的十进制规则独立复算，拒绝重复维度和非法评分。"""
    seen = set()
    total = weighted = Decimal(0)
    try:
        for row in report["dimensionScores"]:
            code = row["dimensionCode"]
            raw, adjusted, weight = (Decimal(str(row[k])) for k in ("rawScore", "adjustedScore", "weight"))
            if not code or code in seen or not (0 <= adjusted <= raw <= 100 and 0 <= weight <= 100):
                return False
            seen.add(code)
            total += weight
            weighted += weight * adjusted
        return total > 0 and (weighted / total).quantize(
            Decimal("0.1"), rounding=ROUND_HALF_UP) == Decimal(str(report["overallScore"]))
    except (KeyError, TypeError, DecimalException):
        return False


def approval_pair_valid(batch, approvals):
    """只接受当前版最后一次提交后的批准，撤回、驳回和旧版不能充数。"""
    revision = batch.get("currentRevision")
    if batch.get("status") != "APPROVED" or not revision or not isinstance(approvals, list):
        return False
    rows = sorted((r for r in approvals if r.get("revision") == revision), key=lambda r: r["id"])
    if len(rows) < 2:
        return False
    submit, approve = rows[-2:]
    return (submit["id"] < approve["id"] and submit.get("action") == "SUBMIT"
            and approve.get("action") == "APPROVE" and bool(submit.get("operatorId"))
            and bool(approve.get("operatorId")) and submit["operatorId"] != approve["operatorId"])


def verify_development(hr, counter):
    """按新生成计划的冻结评价找回员工与批次。仅验证可与近三期对账的演示数据。"""
    plans = hr.data("GET", "/talent/dev/plans", params={"page": 1, "pageSize": 100})
    chosen = next((p for p in plans["items"] if p.get("generationStatus") == "DONE"
                   and p.get("status") in ("DRAFT", "CONFIRMED", "COMMUNICATED")), None)
    counter.check(chosen is not None, "可找到已生成具体措施的发展计划（先完成 G4 或 OFF-3）")
    if not chosen:
        return
    plan = hr.data("GET", f"/talent/dev/plans/{int(chosen['id'])}")
    employee_id = int(chosen["employeeId"])
    detail = hr.data("GET", f"/talent/dev/employees/{employee_id}")
    snapshot = plan.get("evidenceSnapshot") or {}
    counter.check(plan.get("id") == chosen["id"] and employee_id == plan.get("employeeId")
                  == snapshot.get("employeeId") == (detail.get("employee") or {}).get("employeeId"),
                  "计划、证据快照、员工档案属于同一人")
    level = plan.get("evidenceLevel")
    counter.check(level in ("PARTIAL", "SUFFICIENT")
                  and (snapshot.get("evidenceAssessment") or {}).get("level") == level,
                  "具体措施的证据等级与冻结评估一致")
    allowed = set(snapshot.get("allowedRefIds") or [])
    wish = snapshot.get("wish") or {}
    counter.check(bool(wish.get("wishId")) and wish.get("refId") == f"WISH:{wish['wishId']}"
                  and wish["refId"] in allowed, "有效意愿进入冻结引用清单")
    evaluations = snapshot.get("officialEvaluations") or []
    refs = {wish.get("refId")}
    for field in ("officialEvaluations", "projects", "competencyRequirements"):
        refs.update(row.get("refId") for row in snapshot.get(field) or [])
    actions = [action for stage in (plan.get("aiDraft") or {}).get("stages") or []
               for action in stage.get("actions") or []]
    levels = {"LOW", "MEDIUM"} if level == "PARTIAL" else {"LOW", "MEDIUM", "HIGH"}
    counter.check(bool(actions) and all(a.get("evidenceLevel") in levels for a in actions),
                  "生成措施非空，部分充分时每条措施至多为 MEDIUM")
    counter.check(bool(actions) and all(a.get("evidenceRefs") and all(
        ref.get("id") and ref["id"] in allowed and ref["id"] in refs for ref in a["evidenceRefs"])
        for a in actions), "每条生成措施均引用已冻结且在允许清单内的证据")

    fields = ("evalId", "batchId", "performanceRating", "potentialLevel")
    def signature(row):
        return tuple(row.get(k) for k in fields)
    official = {signature(row) for row in detail.get("officialEvaluations") or []}
    matched = bool(evaluations) and all(
        e.get("batchId") and e.get("evalId") and e.get("refId") == f"EVAL:{e['evalId']}"
        and e["refId"] in allowed and signature(e) in official for e in evaluations)
    counter.check(matched, "计划冻结评价的 ID、批次、绩效与潜力均能在员工近三期正式评价中核对")
    if not matched:
        return
    for bid in sorted({int(e["batchId"]) for e in evaluations}):
        path = f"/talent/inventory/batches/{bid}"
        batch = hr.data("GET", path)
        approvals = hr.data("GET", path + "/approvals")
        counter.check(batch.get("id") == bid and approval_pair_valid(batch, approvals),
                      "证据来源批次已批准，当前版本由两人提交与批准")
