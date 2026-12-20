# -*- coding: utf-8 -*-
import time, base64, sys, datetime, httpx
GW="http://127.0.0.1:18080"
c=httpx.Client(base_url=GW, timeout=120)
R=[]
def rec(name, okv, info=""):
    R.append((name, okv)); print(("[PASS] " if okv else "[FAIL] ")+name+(" | "+str(info) if info else ""), flush=True)
def call(method, path, token=None, body=None, files=None):
    h={"Authorization":"Bearer "+token} if token else {}
    r=c.request(method, GW+path, json=body if files is None else None, headers=h, files=files)
    try: return r.status_code, r.json()
    except Exception: return r.status_code, {"code":-1,"raw":r.text[:200]}
def ok(resp, name):
    st, j = resp
    if j.get("code")!=0: raise AssertionError(f"{name} 失败 st={st} {j}")
    return j.get("data")
def poll(fn, timeout, interval, desc):
    t0=time.time()
    while time.time()-t0 < timeout:
        v=fn()
        if v: return v
        time.sleep(interval)
    raise AssertionError("poll timeout: "+desc)

ts=str(int(time.time()))[-7:]
png=base64.b64decode("iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mP8z8BQDwAEhQGAhKmMIQAAAABJRU5ErkJggg==")

st,j=call("POST","/api/user/auth/login",body={"phone":"13800000000","password":"Admin@123456"})
adm=ok((st,j),"admin login"); AT=adm["token"]; rec("A0 管理员登录（经网关）", True, "role="+adm["user"]["role"])
st,j=call("POST","/api/ai/qa/chat",body={"messages":[{"role":"user","content":"你好"}]})
rec("A1 网关 /api/ai 无 token → 401/20001", st==401 and j.get("code")==20001, f"http={st} code={j.get('code')}")

hphone="139"+ts+"1"
st,j=call("POST","/api/user/auth/register",body={"phone":hphone,"password":"Passw0rd!23","role":"HR","nickname":"M3HR"})
hr=ok((st,j),"HR register"); HT=hr["token"]; rec("B1 注册 HR", True, hphone)
base={"name":"M3验收科技有限公司-"+ts,"creditCode":"91310000MA3TEST"+ts,"industry":"互联网","scale":"100-499人","city":"上海","address":"上海浦东","description":"M3 验收企业"}
ok(call("PUT","/api/company/companies/mine",HT,base),"PUT company")
up=ok(call("POST","/api/company/files",HT,files={"file":("lic.png",png,"image/png")}),"upload")
base["qualFiles"]=[up]; ok(call("PUT","/api/company/companies/mine",HT,base),"PUT company2")
comp=ok(call("POST","/api/company/companies/mine/submit",HT),"submit company"); cid=comp["id"]
ok(call("POST",f"/api/company/admin/audits/{cid}/approve",AT),"approve company")
rec("B2 企业入驻→审核通过", True, f"companyId={cid}")
jobbody={"title":"M3测试Java工程师-"+ts,"category":"技术研发","city":"上海","workType":"FULL_TIME","salaryMin":20000,"salaryMax":30000,"experience":"3-5年","education":"本科","headcount":2}
job=ok(call("POST","/api/job/jobs",HT,jobbody),"create job"); jid=job["id"]
jobbody.update({"description":"负责Java后端开发，要求熟悉 Spring Boot、MySQL。","profile":{"skills":["Java","Spring Boot"],"dimensions":[{"name":"专业能力","weight":1.0,"requirement":"熟悉Java"}],"summary":"Java后端"}})
ok(call("PUT",f"/api/job/jobs/{jid}",HT,jobbody),"PUT job")
ok(call("POST",f"/api/job/jobs/{jid}/submit",HT),"submit job")
ok(call("POST",f"/api/job/admin/reviews/{jid}/approve",AT),"approve job")
poll(lambda: (lambda d: d if any(it["id"]==jid for it in d.get("items",[])) else None)(ok(call("GET",f"/api/job/jobs/search?keyword={ts}&pageSize=10"),"search")), 20, 1, "job searchable")
rec("B3 职位发布→审核→ES 可搜", True, f"jobId={jid}")

now=datetime.datetime.now(datetime.timezone.utc)
fair=ok(call("POST","/api/fair/admin/fairs",AT,{"title":"M3秋季招聘会-"+ts,"type":"SOCIAL","startAt":(now+datetime.timedelta(days=1)).isoformat(),"endAt":(now+datetime.timedelta(days=2)).isoformat(),"location":"上海世博中心","description":"M3 验收招聘会"}),"create fair"); fid=fair["id"]
ok(call("POST",f"/api/fair/admin/fairs/{fid}/publish",AT),"publish fair")
pubs=ok(call("GET","/api/fair/fairs?pageSize=50"),"public fairs")
rec("C1 招聘会发布→公开列表可见", any(x["id"]==fid for x in pubs.get("items",[])), f"fairId={fid} total={pubs.get('total')}")
part=ok(call("POST",f"/api/fair/fairs/{fid}/apply",HT),"apply fair"); pid=part["id"]
pend=ok(call("GET","/api/fair/admin/participations?status=PENDING&pageSize=50",AT),"participations")
rec("C2 参展报名进入审核队列", any(x["id"]==pid for x in pend.get("items",[])), f"partId={pid}")
ok(call("POST",f"/api/fair/admin/participations/{pid}/approve",AT),"approve participation")
ok(call("POST",f"/api/fair/fairs/{fid}/jobs",HT,{"jobId":jid}),"link job")
det=ok(call("GET",f"/api/fair/fairs/{fid}"),"fair detail")
rec("C3 关联职位→公开详情含该职位", any(x["id"]==jid for x in det.get("jobs",[])), f"jobs={[x['id'] for x in det.get('jobs',[])]}")
poll(lambda: (lambda d: d if any(n["title"]=="参展报名通过" for n in d.get("items",[])) else None)(ok(call("GET","/api/notify/notifications?pageSize=20",HT),"notif")), 12, 1, "FAIR_AUDIT notify")
rec("C4 HR 收到 FAIR_AUDIT 站内信", True, "title=参展报名通过")

sphone="139"+ts+"2"
st,j=call("POST","/api/user/auth/register",body={"phone":sphone,"password":"Passw0rd!23","role":"SEEKER","nickname":"M3求职者"})
seeker=ok((st,j),"seeker register"); ST=seeker["token"]; suid=seeker["user"]["id"]
rep=ok(call("POST",f"/api/job/jobs/{jid}/report",ST,{"reason":"虚假职位","detail":"薪资描述不实"}),"report job"); rid=rep["id"]
rl=ok(call("GET","/api/job/admin/reports?status=PENDING&pageSize=50",AT),"reports list")
rec("D1 举报提交→管理端待处理队列", any(x["id"]==rid for x in rl.get("items",[])), f"reportId={rid}")
ok(call("POST",f"/api/job/admin/reports/{rid}/handle",AT,{"action":"DISMISS","note":"核实无异常"}),"handle report")
st,j=call("POST",f"/api/job/admin/reports/{rid}/handle",AT,{"action":"DISMISS"})
rec("D2 已处理举报再处理→40061", j.get("code")==40061, f"code={j.get('code')}")

ul=ok(call("GET",f"/api/user/admin/users?role=SEEKER&keyword={sphone[3:]}&page=1&pageSize=10",AT),"users list")
found=[u for u in ul.get("items",[]) if u["id"]==suid]
rec("E1 用户列表过滤且无 password 字段", bool(found) and ("password" not in str(ul).lower()), f"total={ul.get('total')}")
ok(call("POST",f"/api/user/admin/users/{suid}/status",AT,{"status":"DISABLED"}),"disable user")
st,j=call("POST","/api/user/auth/login",body={"phone":sphone,"password":"Passw0rd!23"}); rec("E2 禁用后登录→20005", j.get("code")==20005, f"code={j.get('code')}")
ok(call("POST",f"/api/user/admin/users/{suid}/status",AT,{"status":"ACTIVE"}),"enable user")
st,j=call("POST","/api/user/auth/login",body={"phone":sphone,"password":"Passw0rd!23"}); rec("E3 重新启用→登录成功", j.get("code")==0, f"code={j.get('code')}")
st,j=call("POST","/api/user/admin/users/1/status",AT,{"status":"DISABLED"}); rec("E4 操作 ADMIN 账号→20003", j.get("code")==20003, f"code={j.get('code')}")

hrd=ok(call("GET","/api/analytics/hr/dashboard",HT),"hr dashboard")
rec("F1 HR 数据看板", hrd.get("jobs",{}).get("published",0)>=1, f"jobs={hrd.get('jobs')} apps={hrd.get('applications',{}).get('total')}")
add=ok(call("GET","/api/analytics/admin/dashboard",AT),"admin dashboard")
rec("F2 管理端数据看板", add.get("users",{}).get("admins",0)>=1 and add.get("hub",{}).get("done",0)>=1, f"users={add.get('users')} hub={add.get('hub')}")
st,j=call("POST","/api/ai/qa/chat",ST,{"messages":[{"role":"user","content":"帮我准备一下面试"}]})
rec("F3 网关 /api/ai/qa/chat 带 token 真实调用", st==200 and bool((j.get("reply") or "").strip()), f"http={st} reply={(j.get('reply') or '')[:30]}")
ins=ok(call("POST","/api/analytics/admin/insight",AT),"admin insight")
rec("F4 管理端 AI 运营分析真实返回", bool(ins.get("summary")), f"summary={(ins.get('summary') or '')[:40]} highlights={len(ins.get('highlights') or [])}")

passed=sum(1 for _,o in R if o); failed=[n for n,o in R if not o]
print(f"\n===== M3 E2E 汇总：PASS {passed} / {len(R)} =====")
for n in failed: print("FAIL:", n)
sys.exit(0 if not failed else 1)
