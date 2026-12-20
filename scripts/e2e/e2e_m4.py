# -*- coding: utf-8 -*-
import time, sys, httpx
GW = "http://127.0.0.1:18080"
c = httpx.Client(base_url=GW, timeout=60)
R = []
def rec(name, okv, info=""):
    R.append((name, okv)); print(("[PASS] " if okv else "[FAIL] ") + name + (" | " + str(info) if info else ""), flush=True)
def call(method, path, token=None, body=None):
    h = {"Authorization": "Bearer " + token} if token else {}
    r = c.request(method, GW + path, json=body, headers=h)
    try: return r.status_code, r.json()
    except Exception: return r.status_code, {"code": -1, "raw": r.text[:200]}
def ok(resp, name):
    st, j = resp
    if not isinstance(j, dict) or j.get("code") != 0:
        raise AssertionError(name + " 失败 st=%s %s" % (st, str(j)[:200]))
    return j.get("data")

ts = str(int(time.time()))[-7:]
adm = ok(call("POST", "/api/user/auth/login", body={"phone": "13800000000", "password": "Admin@123456"}), "admin login"); AT = adm["token"]
hr = ok(call("POST", "/api/user/auth/login", body={"phone": "13977869741", "password": "Passw0rd!23"}), "hr login"); HT = hr["token"]
sphone = "139" + ts + "3"
sk = ok(call("POST", "/api/user/auth/register", body={"phone": sphone, "password": "Passw0rd!23", "role": "SEEKER", "nickname": "M4求职者"}), "seeker register")
ST = sk["token"]; suid = sk["user"]["id"]
rec("A 注册 SEEKER (M4)", True, sphone)

# ---- 1. 简历多份/默认/可见性 + 人才搜索
marker = "Skill" + ts
r1 = ok(call("POST", "/api/resume/resumes", ST, {"basic": {"name": "李四", "phone": sphone, "email": "lisi@test.com"}, "intent": {"expectedCity": "杭州", "expectedCategory": "前端开发", "expectedSalaryMin": 15000, "expectedSalaryMax": 22000, "workType": "FULL_TIME"}, "skills": ["Vue3", "TypeScript", marker], "experiences": [{"company": "某前端公司", "title": "前端工程师", "startDate": "2021-07", "endDate": "2025-03", "description": "负责中后台前端"}], "educations": [], "projects": [], "selfEvaluation": "熟悉 Vue 生态"}), "create resume1")
r2 = ok(call("POST", "/api/resume/resumes", ST, {"basic": {"name": "李四备份"}, "intent": {}, "skills": ["React"], "educations": [], "experiences": [], "projects": [], "selfEvaluation": ""}), "create resume2")
ok(call("POST", "/api/resume/resumes/%s/default" % r2["id"], ST), "set default r2")
mine = ok(call("GET", "/api/resume/resumes/mine", ST), "mine")
dmap = {x["id"]: x.get("isDefault") for x in mine}
rec("B1 多份简历 + 设默认唯一", dmap.get(r2["id"]) is True and dmap.get(r1["id"]) is False, dmap)
ok(call("POST", "/api/resume/resumes/%s/default" % r1["id"], ST), "set default r1")
ok(call("PUT", "/api/resume/resumes/%s/visibility" % r1["id"], ST, {"visibility": "OPEN_TO_RECOMMEND"}), "open visibility")
put = ok(call("PUT", "/api/resume/resumes/%s" % r1["id"], ST, {"basic": {"name": "李四", "phone": sphone}, "intent": {"expectedCity": "杭州", "expectedCategory": "前端开发", "expectedSalaryMin": 15000, "expectedSalaryMax": 22000, "workType": "FULL_TIME"}, "skills": ["Vue3", "TypeScript", marker], "visibility": "APPLICATIONS_ONLY"}), "PUT try override visibility")
rec("B2 可见性：PUT 不可覆盖（保留 OPEN）", put.get("visibility") == "OPEN_TO_RECOMMEND", "visibility=" + str(put.get("visibility")))
t1 = ok(call("GET", "/api/resume/talent/search?keyword=%s" % marker, HT), "talent keyword")
hit = [x for x in t1.get("items", []) if x.get("resumeId") == r1["id"]]
rec("B3 HR 人才搜索命中开放简历且脱敏", len(hit) == 1 and hit[0]["name"] == "李*" and ("phone" not in str(t1).lower() and sphone not in str(t1)), "name=%s total=%s" % (hit[0]["name"] if hit else None, t1.get("total")))
t2 = ok(call("GET", "/api/resume/talent/search?keyword=React&city=&category=", HT), "talent React")
rec("B4 未开放简历不出现", all(x.get("resumeId") != r2["id"] for x in t2.get("items", [])), "total=%s" % t2.get("total"))
t3 = ok(call("GET", "/api/resume/talent/search?keyword=&city=%E6%9D%AD%E5%B7%9E&category=%E5%89%8D%E7%AB%AF", HT), "talent city/category")
rec("B5 人才搜索城市+类别过滤", any(x.get("resumeId") == r1["id"] for x in t3.get("items", [])), "total=%s" % t3.get("total"))
st, j = call("GET", "/api/resume/talent/search?keyword=x", ST); rec("B6 SEEKER 调人才搜索→20003", j.get("code") == 20003, "code=%s" % j.get("code"))

# ---- 2. 收藏职位
sr = ok(call("GET", "/api/job/jobs/search?keyword=&page=1&pageSize=10"), "search jobs")
jobs = sr.get("items", [])
if not jobs: raise AssertionError("no published jobs")
J = jobs[0]["id"]
f1 = ok(call("POST", "/api/job/jobs/%s/favorite" % J, ST), "favorite")
ok(call("POST", "/api/job/jobs/%s/favorite" % J, ST), "favorite idempotent")
favs = ok(call("GET", "/api/job/favorites/mine?page=1&pageSize=10", ST), "favorites mine")
rec("C1 收藏职位 + 我的收藏含该职位", f1.get("favorited") is True and any(x["id"] == J for x in favs.get("items", [])), "jobId=%s favTotal=%s" % (J, favs.get("total")))
st, j = call("POST", "/api/job/jobs/99999999/favorite", ST); rec("C2 收藏不存在职位→40010", j.get("code") == 40010, "code=%s" % j.get("code"))
ok(call("DELETE", "/api/job/jobs/%s/favorite" % J, ST), "unfavorite")
ok(call("DELETE", "/api/job/jobs/%s/favorite" % J, ST), "unfavorite idempotent")
favs2 = ok(call("GET", "/api/job/favorites/mine?page=1&pageSize=10", ST), "favorites mine2")
rec("C3 取消收藏（幂等）后列表不含", all(x["id"] != J for x in favs2.get("items", [])), "favTotal=%s" % favs2.get("total"))
ok(call("POST", "/api/job/jobs/%s/favorite" % J, ST), "re-favorite for UI")

# ---- 3. 操作日志 + 中枢任务观测
logs = ok(call("GET", "/api/analytics/admin/audit-logs?page=1&pageSize=3", AT), "audit logs")
rec("D1 操作日志聚合返回", len(logs.get("items", [])) >= 1 and "-" in str(logs["items"][0].get("id")), "total=%s first=%s" % (logs.get("total"), logs["items"][0]["id"] if logs.get("items") else None))
jl = ok(call("GET", "/api/analytics/admin/audit-logs?type=JOB_REVIEW&page=1&pageSize=5", AT), "job review logs")
rec("D2 操作日志按类型过滤", all(x.get("logType") == "JOB_REVIEW" for x in jl.get("items", [])), "total=%s" % jl.get("total"))
ok(call("POST", "/api/user/admin/users/%s/status" % suid, AT, {"status": "DISABLED"}), "disable user")
ul = ok(call("GET", "/api/analytics/admin/audit-logs?type=USER_STATUS&page=1&pageSize=5", AT), "user status logs")
hitl = [x for x in ul.get("items", []) if str(x.get("targetId")) == str(suid)]
rec("D3 禁用用户→USER_STATUS 日志写入", bool(hitl) and "禁用" in (hitl[0].get("summary") or ""), "summary=%s" % (hitl[0].get("summary") if hitl else None))
ok(call("POST", "/api/user/admin/users/%s/status" % suid, AT, {"status": "ACTIVE"}), "enable user")
tasks = ok(call("GET", "/api/hub/admin/tasks?page=1&pageSize=3", AT), "hub tasks")
rec("D4 中枢任务观测列表", len(tasks.get("items", [])) >= 1, "total=%s" % tasks.get("total"))
ft = ok(call("GET", "/api/hub/admin/tasks?status=FAILED&page=1&pageSize=5", AT), "hub failed")
rec("D5 中枢任务状态过滤", all(x.get("status") == "FAILED" for x in ft.get("items", [])), "total=%s" % ft.get("total"))
st, j = call("GET", "/api/hub/admin/tasks", ST); rec("D6 SEEKER 调任务观测→20003", j.get("code") == 20003, "code=%s" % j.get("code"))

# ---- 4. 网关调用 KG + 留存数据供 UI 检查
st, j = call("POST", "/api/ai/kg/recall", ST, {"targetType": "RESUME", "skills": ["Java", "MySQL"], "limit": 5})
rec("E1 网关带 token 调用 /api/ai/kg/recall", st == 200 and len(j.get("matches") or []) >= 1, "matches=%s" % [(m.get("sourceId"), m.get("score")) for m in (j.get("matches") or [])][:2])
st, j = call("POST", "/api/ai/kg/recall", body={"targetType": "RESUME", "skills": ["Java"]})
rec("E2 网关 /api/ai/kg 无 token→401", st == 401 and j.get("code") == 20001, "http=%s code=%s" % (st, j.get("code")))

out = {"suid": suid, "r1": r1["id"], "job": J, "phone": sphone, "marker": marker}
print("M4_IDS=" + str(out))
passed = sum(1 for _, o in R if o); failed = [n for n, o in R if not o]
print("\n===== M4 E2E 汇总：PASS %d / %d =====" % (passed, len(R)))
for n in failed: print("FAIL:", n)
sys.exit(0 if not failed else 1)
