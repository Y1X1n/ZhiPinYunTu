"""Prepare two known synthetic employees only. Never create plans while searching."""
import os
from datetime import date,timedelta
from gj_common import AssertCounter,clients_from_context,load_demo_context
from gj_run import ids,record_ids,scalar


def main():
    c=clients_from_context(load_demo_context())
    counter=AssertCounter()
    own=c["interviewer"]
    company,batch=ids()['companyId'],ids()['batchId']
    emp=int(own.data("GET","/talent/me/context")["employeeId"])
    second=os.environ['GJ_SECOND_EMPLOYEE']
    import re
    if not re.fullmatch(r'[A-Za-z0-9_-]{1,48}',second):
        return 1
    other=int(scalar(f"SELECT id FROM talent_svc.talent_employees WHERE company_id={company} AND employee_no='{second}'"))
    if emp==other:
        return 1
    for i in (emp,other):
        if scalar(f"SELECT count(*) FROM talent_svc.talent_official_evaluations WHERE company_id={company} AND employee_id={i} AND batch_id={batch}")!='1':
            return 1
    record_ids(employeeId=emp,insufficientEmployeeId=other)
    counter.section("WISH_VALID")
    saved=own.data("POST","/talent/dev/my/wish",body={
        "targetDirection":"项目稳定性与专业复盘","rotationScope":"LOCAL_ONLY",
        "careerInterestText":"希望参与业务复盘和专业训练",
        "preferredActions":["TRAINING"],"validUntil":(date.today()+timedelta(days=90)).isoformat()})
    current=c["hr"].data("GET",f"/talent/dev/employees/{emp}")["currentWish"]
    counter.check(current and current['id']==saved['id'] and current['employeeId']==emp,"本人有效意愿")
    if os.environ['GJ_PROFILE']=='offline':
        record_ids(wishId=int(saved['id']))
    counter.section("WISH_ABSENT")
    detail=c['hr'].data("GET",f"/talent/dev/employees/{other}")
    counter.check(detail['employee']['employeeId']==other and detail['currentWish'] is None,"对照员工缺本人意愿")
    for cli in c.values():
        cli.close()
    return counter.summary('fixture')


if __name__ == "__main__":
    from gj_run import run_stage
    raise SystemExit(run_stage(main, 'fixture'))
