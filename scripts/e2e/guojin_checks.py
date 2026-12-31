"""国金只读验收。仅处理接口返回的业务字段，失败信息不打印员工详情。"""
from decimal import Decimal, DecimalException, ROUND_HALF_UP


DIMENSIONS = dict(COVERAGE=25,STAR_PROBE=30,QUESTION_QUALITY=15,ANCHOR_FEEDBACK=15,ATTRACTION_COMPLIANCE=15)


def frozen_score_matches(session):
    """核对版本及来源，按建场时的字段优先级独立展开兼容格式。"""
    source, frozen = session.get('config_json'), session.get('frozen_rule')
    rule_id = session.get('rule_config_id')
    if (not isinstance(source, dict) or not isinstance(frozen, dict)
            or session.get('score_rule_version') != 2 or type(rule_id) is not int
            or rule_id <= 0 or session.get('snapshot_rule_id') != rule_id):
        return False
    nested = source.get('coachScore')
    nested = nested if isinstance(nested, dict) else {}
    expected = dict(source)
    if expected.get('weights') is None:
        for key, value in nested.items():
            if expected.get(key) is None:
                expected[key] = value
    for key in ('sensitiveDeductionPerHit','promiseDeductionPerHit'):
        for scope in (source,nested):
            if key in scope:
                expected[key] = scope[key]
                break
            compliance = scope.get('compliance')
            if isinstance(compliance,dict) and key in compliance:
                expected[key] = compliance[key]
                break
    weights = expected.get('weights')
    return isinstance(weights,dict) and set(weights)==set(DIMENSIONS) and frozen==expected


def score_matches(report,weights):
    """按 Java 的十进制规则独立复算，拒绝重复维度和非法评分。"""
    seen = set()
    total = weighted = Decimal(0)
    try:
        for row in report["dimensionScores"]:
            code = row["dimensionCode"]
            raw, adjusted, weight = (Decimal(str(row[k])) for k in ("rawScore", "adjustedScore", "weight"))
            if code not in weights or weight != Decimal(str(weights[code])) or code in seen or not (0 <= adjusted <= raw <= 100 and 0 <= weight <= 100):
                return False
            seen.add(code)
            total += weight
            weighted += weight * adjusted
        return seen == set(weights) and total > 0 and (weighted / total).quantize(
            Decimal("0.1"), rounding=ROUND_HALF_UP) == Decimal(str(report["overallScore"]))
    except (KeyError, TypeError, DecimalException):
        return False


def two_approvers(actors, company, submitter):
    return (len(actors)==2 and type(submitter) is int and submitter>0
            and all(type(a.get("userId")) is int and a["userId"]>0 and a.get("companyId")==company
                    and a.get("dataScope")=="ALL_COMPANY" and "inv:approve" in (a.get("permissions") or [])
                    for a in actors)
            and len({submitter,actors[0]["userId"],actors[1]["userId"]})==3)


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




def action_refs(draft, allowed, levels, manual, counter):
    actions = [a for s in (draft or {}).get("stages") or [] for a in s.get("actions") or []]
    counter.check(bool(actions) and all(a.get("evidenceLevel") in levels for a in actions),
                  "措施非空且 PARTIAL 上限 MEDIUM")
    used = []
    for action in actions:
        refs = action.get("evidenceRefs") or []
        if (not refs and manual and action.get("isCustom") is True
                and (action.get("rationale") or "").strip() and (action.get("actionDetail") or "").strip()):
            continue
        counter.check(bool(refs) and all(r.get("id") in allowed and
                      r.get("type",r["id"].split(":")[0]) == r["id"].split(":")[0] for r in refs),
                      "原稿与生效稿中非人工补充的措施均引用冻结记录")
        used.extend(r.get("id") for r in refs)
    return used


def evaluation_sql(company, eid, evid):
    """Read the exact frozen evaluation, even when it is older than the latest three."""
    if not all(type(i) is int and i > 0 for i in (company,eid,evid)):
        raise ValueError("invalid evaluation identity")
    return f"""SELECT id AS "evalId",batch_id AS "batchId",batch_revision AS "batchRevision",
            period_label AS "periodLabel",performance_rating AS "performanceRating",
            potential_level AS "potentialLevel",successor_readiness AS "successorReadiness"
            FROM talent_svc.talent_official_evaluations WHERE id={int(evid)}
            AND company_id={company} AND employee_id={eid}"""


def verify_development(hr, counter, ids, lookup=None):
    from gj_run import Blocked
    pid, eid = ids["planId"], ids["employeeId"]
    plan = hr.data("GET", f"/talent/dev/plans/{pid}")
    counter.check(plan.get("id")==pid and plan.get("generationStatus")=="DONE"
                  and plan.get("status") in ("CONFIRMED","COMMUNICATED"), "可找到本次已确认计划")
    detail = hr.data("GET", f"/talent/dev/employees/{eid}")
    snap = plan.get("evidenceSnapshot") or {}
    counter.check(eid==snap.get("employeeId")==plan.get("employeeId")==detail["employee"].get("employeeId"),
                  "计划和冻结材料属于同一人")
    level = plan.get("evidenceLevel")
    counter.check(level in ("PARTIAL","SUFFICIENT") and level==(snap.get("evidenceAssessment") or {}).get("level"),
                  "冻结等级一致")
    allowed = set(snap.get("allowedRefIds") or [])
    wish = snap.get("wish") or {}
    counter.check(ids["wishId"]==plan.get("wishId")==wish.get("wishId")
                  and wish.get("refId")==f"WISH:{ids['wishId']}" and wish["refId"] in allowed,"有效意愿与本次一致")
    frozen = {wish["refId"]} if wish.get("refId") else set()
    for collection, kind, key in (("officialEvaluations","EVAL","evalId"),("projects","PROJECT","projectId"),
                                  ("competencyRequirements","COMPETENCY","itemCode")):
        for obj in snap.get(collection) or []:
            if obj.get(key) and obj.get("refId")==f"{kind}:{obj[key]}":
                frozen.add(obj["refId"])
    levels = {"LOW","MEDIUM"} if level=="PARTIAL" else {"LOW","MEDIUM","HIGH"}
    ai = action_refs(plan.get("aiDraft"), allowed & frozen, levels, False, counter)
    current = action_refs(plan.get("currentDraft"), allowed & frozen, levels, True, counter)
    main = None
    for ev in snap.get("officialEvaluations") or []:
        bid, evid = ev["batchId"],ev["evalId"]
        actual = (lookup(evid) if lookup else
                  next((e for e in detail["officialEvaluations"] if e["evalId"]==evid),None))
        if not lookup and actual is None:
            raise Blocked("历史待核")
        fields = ("batchId","evalId","performanceRating","potentialLevel","periodLabel","successorReadiness")
        match = (actual and all(actual.get(k)==ev.get(k) for k in fields)
                 and actual.get("batchRevision") and actual["batchRevision"]==ev.get("batchRevision",actual["batchRevision"])
                 and ev.get("refId")==f"EVAL:{evid}" and ev["refId"] in allowed)
        counter.check(bool(match),"正式评价与批准版本一致")
        if not match:
            continue
        path = f"/talent/inventory/batches/{bid}"
        batch = hr.data("GET",path)
        approvals = hr.data("GET",path+"/approvals")
        counter.check(bid==batch["id"] and actual["batchRevision"]==batch.get("currentRevision")
                      and approval_pair_valid(batch,approvals),"来源批次已批准，当前版本由两人提交与批准")
        if bid==ids["batchId"] and actual["batchRevision"]==ids["revision"]:
            main=actual
    counter.check(main is not None,"含本次批次正式评价")
    return plan,main,dict(allowed=sorted(allowed),frozen=sorted(frozen),aiRefs=ai,currentRefs=current)
