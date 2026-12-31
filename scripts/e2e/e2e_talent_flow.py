#!/usr/bin/env python3
"""Reconcile the current run using GETs and read-only queries against the isolated PG."""
import json
import os
from datetime import datetime
from gj_common import AssertCounter, clients_from_context, load_demo_context
from gj_run import ids, private, save, scalar, run_checked
from guojin_checks import evaluation_sql, approval_pair_valid, frozen_score_matches, score_matches, verify_development


def rows(query):
    return json.loads(scalar(f"SELECT coalesce(json_agg(row_to_json(q)), '[]'::json) FROM ({query}) q"))


def one(query):
    result = rows(query)
    if len(result) != 1:
        raise ValueError('missing or ambiguous object')
    return result[0]


def main():
    c = clients_from_context(load_demo_context())
    hr, itv, admin = c["hr"], c["interviewer"], c["admin"]
    check = AssertCounter()
    obj = ids()
    if not all(type(i) is int and i>0 for i in obj.values()):
        return 1
    company, sid, bid, rev, eid, pid = (obj[k] for k in
        ('companyId','sessionId','batchId','revision','employeeId','planId'))
    start = datetime.fromisoformat(os.environ['GJ_STARTED']).isoformat()
    proof = dict(objects=obj)
    check.section("F01 本次面试官与会话规则")
    rep = itv.data("GET",f"/talent/coach/sessions/{sid}/report")
    session = one(f"""SELECT s.interviewer_user_id,s.rule_config_id,s.kb_package_id,s.scenario_id,r.config_json,
                             s.scenario_snapshot->'ruleConfigId' AS snapshot_rule_id,
                             s.scenario_snapshot->'scoreRuleVersion' AS score_rule_version,
                             s.scenario_snapshot->'lockedScoreRule' AS frozen_rule
                      FROM talent_svc.talent_coach_sessions s JOIN talent_svc.talent_rule_configs r
                      ON r.company_id=s.company_id AND r.id=s.rule_config_id
                      WHERE s.company_id={company} AND s.id={sid} AND s.created_at>='{start}'
                      AND s.status='COMPLETED' AND s.report_status='DONE' AND r.status IN ('PUBLISHED','ARCHIVED')""")
    detail = itv.data("GET",f"/talent/coach/sessions/{sid}")
    check.check(session['interviewer_user_id']==itv.data("GET","/talent/me/context")['userId']
                and detail.get('ruleConfigId')==session['rule_config_id']
                and detail.get('kbPackageId')==session['kb_package_id']
                and detail.get('scenarioId')==session['scenario_id'], "同一面试官、场景与锁定版本")
    config = session['frozen_rule']
    check.check(frozen_score_matches(session),"会话已冻结创建时的评分规则、版本与来源")
    weights = config.get('weights') if isinstance(config,dict) else None
    if not isinstance(weights,dict):
        return 1
    check.check(rep.get('sessionId')==sid and rep.get('reportStatus')=='DONE' and rep.get('boundaryNotice')
                and bool(rep.get('model')) and (rep['model']=='OFFLINE_RULE_ENGINE')==(os.environ['GJ_PROFILE']=='offline'),
                "同一会话、模式正确、边界可查")
    check.check(score_matches(rep,weights),"按锁定规则核分")
    proof['coach'] = dict(sessionId=sid,ruleConfigId=session['rule_config_id'],model=rep['model'],
                          weights=weights,overallScore=rep['overallScore'],
                          adjusted={r['dimensionCode']:r['adjustedScore'] for r in rep['dimensionScores']})

    check.section("F02 批准版与提交版相同")
    path=f"/talent/inventory/batches/{bid}"
    batch=hr.data("GET",path)
    log=hr.data("GET",path+"/approvals")
    check.check(batch['id']==bid and batch['currentRevision']==rev and approval_pair_valid(batch,log),"本轮双人审批")
    events=rows(f"""SELECT id,action,operator_id,snapshot_hash FROM talent_svc.talent_inventory_approvals
                     WHERE company_id={company} AND batch_id={bid} AND revision={rev}
                     AND created_at>='{start}' ORDER BY id""")
    submit,approve=events[-2:]
    count=sum(r['action']=='APPROVE' for r in events)
    pairs=sorted((r['id'],r['operatorId']) for r in log if r['revision']==rev)
    check.check(count==1 and (submit['action'],approve['action'])==('SUBMIT','APPROVE')
                and pairs[-2:]==[(r['id'],r['operator_id']) for r in (submit,approve)]
                and submit['snapshot_hash']==approve['snapshot_hash']==batch['submitSnapshotHash'],
                "本次目标批准、操作人、摘要与库一致")
    proof['approval']=dict(companyId=company,batchId=bid,revision=rev,status=batch['status'],
        submittedBy=submit['operator_id'],approvedBy=approve['operator_id'],approveCount=count,
        submitSnapshotHash=submit['snapshot_hash'],approvedSnapshotHash=approve['snapshot_hash'])

    check.section("F03 冻结证据与生效稿")
    def lookup(evid):
        result=rows(evaluation_sql(company,eid,evid))
        return result[0] if len(result)==1 else None
    plan, ev, refs = verify_development(hr,check,obj,lookup)
    if not ev:
        return 1
    obj['evalId']=ev['evalId']
    obj['confirmedRevision']=max(r['revision'] for r in plan['revisions'])
    wish=obj['wishId']
    stored=one(f"""SELECT p.current_draft_json,p.ai_draft_json,r.draft_snapshot
                    FROM talent_svc.talent_dev_plans p JOIN talent_svc.talent_dev_wishes w
                    ON w.id=p.wish_id AND w.company_id=p.company_id AND w.employee_id=p.employee_id
                    JOIN talent_svc.talent_dev_plan_revisions r ON r.plan_id=p.id
                    WHERE p.company_id={company} AND p.employee_id={eid} AND p.id={pid} AND w.id={wish}
                    AND w.status='SUBMITTED' AND w.created_at<=p.created_at
                    AND w.valid_until>=(p.created_at AT TIME ZONE 'Asia/Shanghai')::date
                    AND p.confirmed_at>='{start}' AND r.revision={obj['confirmedRevision']}""")
    check.check(stored['ai_draft_json']==plan['aiDraft'] and
                stored['current_draft_json']==stored['draft_snapshot']==plan['currentDraft'],"原稿、生效稿与修订记录")
    proof['evaluation']=dict(companyId=company,employeeId=eid,evalId=ev['evalId'],batchId=bid,batchRevision=rev)
    proof['plan']=dict(planId=pid,employeeId=eid,wishId=wish,level=plan['evidenceLevel'],status=plan['status'],
                       generationStatus=plan['generationStatus'],confirmedRevision=obj['confirmedRevision'],**refs)
    second=hr.data("GET",f"/talent/dev/plans/{obj['insufficientPlanId']}")
    n=sum(len(s.get("actions",[])) for draft in ['aiDraft','currentDraft']
          for s in (second.get(draft) or {}).get('stages') or [])
    check.check(second['employeeId']==obj['insufficientEmployeeId']!=eid and second['id']==obj['insufficientPlanId']
                and second['status']=='NEED_MORE_EVIDENCE' and not n,"补证对照无措施")
    proof['insufficient']=dict(planId=second['id'],employeeId=second['employeeId'],status=second['status'],actionCount=n)

    check.section("F04 目标审计和平台聚合")
    proof['audit']=[]
    for action,kind,target,actor in [('INV_APPROVED','INVENTORY_BATCH',bid,approve['operator_id']),
                                     ('DEV_PLAN_CONFIRM','DEV_PLAN',pid,plan['confirmedBy'])]:
        row=one(f"""SELECT actor_user_id,created_at FROM talent_svc.talent_audit_events
                    WHERE company_id={company} AND action='{action}' AND target_type='{kind}'
                    AND target_id='{target}' AND created_at BETWEEN '{start}' AND now()""")
        check.check(row['actor_user_id']==actor,"审计操作者和对象一致")
        proof['audit'].append(dict(companyId=company,action=action,targetType=kind,targetId=target,
                                   operatorId=row['actor_user_id'],timestamp=row['created_at']))
    for params in (dict(type='TALENT_AUDIT'),{}):
        logs=admin.data("GET","/analytics/admin/audit-logs",params=dict(page=1,pageSize=20,**params))
        check.check(logs.get('items') and logs.get('total',0)>0,"平台聚合查询可用")
    for cli in c.values():
        cli.close()
    save(private("proof.json"),proof)
    return check.summary("flow")


if __name__ == "__main__":
    from gj_run import run_stage
    raise SystemExit(run_stage(main, 'flow'))
