# -*- coding: utf-8 -*-
import time, sys, subprocess, httpx
GW = "http://127.0.0.1:18080"
c = httpx.Client(base_url=GW, timeout=90)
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
        raise AssertionError(name + " 失败 st=%s %s" % (st, str(j)[:220]))
    return j.get("data")
def psql(sql):
    r = subprocess.run(["docker", "exec", "zpy-postgres", "psql", "-U", "zpy", "-d", "zpy", "-t", "-A", "-c", sql], capture_output=True, text=True, encoding="utf-8")
    return (r.stdout or "").strip()
def poll(fn, timeout, interval, desc):
    t0 = time.time()
    while time.time() - t0 < timeout:
        v = fn()
        if v: return v
        time.sleep(interval)
    raise AssertionError("poll timeout: " + desc)

ts = str(int(time.time()))[-7:]
adm = ok(call("POST", "/api/user/auth/login", body={"phone": "13800000000", "password": "Admin@123456"}), "admin"); AT = adm["token"]
hr1 = ok(call("POST", "/api/user/auth/login", body={"phone": "13977869741", "password": "Passw0rd!23"}), "hr1"); H1 = hr1["token"]
sk = ok(call("POST", "/api/user/auth/login", body={"phone": "13977880703", "password": "Passw0rd!23"}), "seeker"); ST = sk["token"]
mine = ok(call("GET", "/api/company/companies/mine", H1), "hr mine"); cid = mine["id"]
rec("A0 HR1 mine（company=%s frozen=%s）" % (cid, mine.get("frozen")), mine.get("myRole") == "OWNER" and mine.get("frozen") is False, "")
resumes = ok(call("GET", "/api/resume/resumes/mine", ST), "seeker resumes"); rid = resumes[0]["id"]

# 1) 新建职位 → 发布
jb = {"title": "M6联调职位-" + ts, "category": "技术研发", "city": "上海", "workType": "FULL_TIME", "salaryMin": 15000, "salaryMax": 25000, "experience": "1-3年", "education": "本科", "headcount": 1}
job = ok(call("POST", "/api/job/jobs", H1, jb), "create job A"); jid = job["id"]
jb.update({"description": "M6 联调职位：Java 后端开发，熟悉 Spring Boot。", "profile": {"skills": ["Java", "Spring Boot"], "dimensions": [{"name": "专业能力", "weight": 1.0, "requirement": "Java"}], "summary": "验收"}})
ok(call("PUT", "/api/job/jobs/%s" % jid, H1, jb), "PUT job A")
ok(call("POST", "/api/job/jobs/%s/submit" % jid, H1), "submit job A")
ok(call("POST", "/api/job/admin/reviews/%s/approve" % jid, AT), "approve job A")
poll(lambda: (lambda d: d if any(x["id"] == jid for x in d.get("items", [])) else None)(ok(call("GET", "/api/job/jobs/search?keyword=%s&pageSize=10" % ts), "search")), 20, 1, "job searchable")
rec("A1 新建职位发布并 ES 可搜", True, "jobId=%s" % jid)

# 2) 投递 → 匹配
app = ok(call("POST", "/api/application/applications", ST, {"jobId": jid, "resumeId": rid}), "apply"); appId = app["id"]
d = poll(lambda: (lambda x: x if x and x.get("matchStatus") == "DONE" and x.get("status") == "TO_REVIEW" else None)(ok(call("GET", "/api/application/applications/%s" % appId, H1), "app detail")), 90, 2, "match done")
rec("A2 投递→匹配评分→TO_REVIEW", True, "appId=%s score=%s" % (appId, d.get("matchScore")))

# 3) 邀约 + 撤回
inv = ok(call("POST", "/api/application/applications/%s/interview-invites" % appId, H1, {"focus": "撤回测试", "note": "请按时参加"}), "create invite"); invId = inv["id"]
rec("B1 创建邀约（PENDING）", inv.get("status") == "PENDING", "inviteId=%s" % invId)
wd = ok(call("POST", "/api/application/interview-invites/%s/withdraw" % invId, H1), "withdraw")
rec("B2 撤回→WITHDRAWN", wd.get("status") == "WITHDRAWN", "status=%s" % wd.get("status"))
d2 = ok(call("GET", "/api/application/applications/%s" % appId, H1), "detail2")
tl = d2.get("timeline") or []
rec("B3 投递退回 CHATTING + 时间线含撤回", d2.get("status") == "CHATTING" and any("撤回" in str(t.get("remark") or "") for t in tl), "status=%s last=%s" % (d2.get("status"), [t.get("remark") for t in tl][-1:]))
st, j = call("POST", "/api/application/interview-invites/%s/withdraw" % invId, H1)
rec("B4 已撤回再撤→40041", j.get("code") == 40041, "code=%s" % j.get("code"))

# 4) 冻结/解冻
fz = ok(call("POST", "/api/company/admin/companies/%s/freeze" % cid, AT, {"reason": "M6 验收冻结"}), "freeze")
rec("C1 冻结成功", fz.get("frozen") is True, "frozen=%s" % fz.get("frozen"))
st, j = call("GET", "/api/company/companies/%s" % cid); rec("C2 冻结后公开主页→30003", j.get("code") == 30003, "code=%s" % j.get("code"))
m2 = ok(call("GET", "/api/company/companies/mine", H1), "mine frozen"); rec("C3 mine frozen=true", m2.get("frozen") is True, "")
jb2 = {"title": "M6冻结提交测试-" + ts, "category": "技术研发", "city": "上海", "workType": "FULL_TIME", "description": "x", "profile": {"skills": ["Java"], "dimensions": [], "summary": "x"}}
nj = ok(call("POST", "/api/job/jobs", H1, jb2), "create job B")
st, j = call("POST", "/api/job/jobs/%s/submit" % nj["id"], H1); rec("C4 冻结企业 submit→30013", j.get("code") == 30013, "code=%s" % j.get("code"))
uf = ok(call("POST", "/api/company/admin/companies/%s/unfreeze" % cid, AT), "unfreeze")
rec("C5 解冻成功", uf.get("frozen") is False, "")
st, j = call("GET", "/api/company/companies/%s" % cid); rec("C6 解冻后公开主页恢复", st == 200 and j.get("code") == 0, "code=%s" % j.get("code"))

# 5) 到期自动过期
psql("UPDATE job_svc.jobs SET deadline = CURRENT_DATE - 1 WHERE id = %s" % int(jid))
res = ok(call("POST", "/api/job/admin/jobs/expire-scan", AT), "expire-scan")
rec("D1 expire-scan 过期该职位", jid in (res.get("jobIds") or []) and res.get("expired", 0) >= 1, "expired=%s jobIds=%s" % (res.get("expired"), res.get("jobIds")))
st, j = call("GET", "/api/job/jobs/%s" % jid); rec("D2 过期后详情→40002", j.get("code") == 40002, "code=%s" % j.get("code"))
sr2 = ok(call("GET", "/api/job/jobs/search?keyword=%s&pageSize=10" % ts), "search after")
rec("D3 过期后搜索不含", all(x["id"] != jid for x in sr2.get("items", [])), "total=%s" % sr2.get("total"))
qm = ok(call("GET", "/api/job/jobs/%s/manage" % jid, H1), "manage"); rec("D4 HR manage 状态 EXPIRED", qm.get("status") == "EXPIRED", "status=%s" % qm.get("status"))
st, j = call("POST", "/api/job/admin/jobs/expire-scan", H1); rec("D5 HR 调 expire-scan→20003", j.get("code") == 20003, "code=%s" % j.get("code"))

# 6) 为 UI 检查留一条 PENDING 邀约
inv2 = ok(call("POST", "/api/application/applications/%s/interview-invites" % appId, H1, {"focus": "UI检查", "note": "待撤回"}), "invite ui")
print("M6_IDS=" + str({"inviteUI": inv2["id"], "appId": appId, "cid": cid}))

passed = sum(1 for _, o in R if o); failed = [n for n, o in R if not o]
print("\n===== M6 E2E 汇总：PASS %d / %d =====" % (passed, len(R)))
for n in failed: print("FAIL:", n)
sys.exit(0 if not failed else 1)
