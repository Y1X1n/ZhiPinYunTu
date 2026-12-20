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
        raise AssertionError(name + " 失败 st=%s %s" % (st, str(j)[:220]))
    return j.get("data")

ts = str(int(time.time()))[-7:]
adm = ok(call("POST", "/api/user/auth/login", body={"phone": "13800000000", "password": "Admin@123456"}), "admin"); AT = adm["token"]
hr1 = ok(call("POST", "/api/user/auth/login", body={"phone": "13977869741", "password": "Passw0rd!23"}), "hr1"); H1 = hr1["token"]
hr1mine = ok(call("GET", "/api/company/companies/mine", H1), "hr1 mine")
cid = hr1mine["id"]
rec("A0 HR1 企业 mine（OWNER）", hr1mine.get("myRole") == "OWNER", "companyId=%s myRole=%s" % (cid, hr1mine.get("myRole")))
# jobs of company
jm = ok(call("GET", "/api/job/jobs/mine?page=1&pageSize=50", H1), "hr1 jobs")
myjob = next((j for j in jm.get("items", []) if j.get("status") == "PUBLISHED"), None) or (jm.get("items") or [None])[0]
if not myjob: raise AssertionError("HR1 无职位")
JID = myjob["id"]
rec("A1 HR1 职位 mine 含职位", True, "jobId=%s status=%s" % (JID, myjob.get("status")))

# register HR2 / HR3
p2 = "139" + ts + "4"; p3 = "139" + ts + "5"
hr2 = ok(call("POST", "/api/user/auth/register", body={"phone": p2, "password": "Passw0rd!23", "role": "HR", "nickname": "HR2成员"}), "reg hr2"); H2 = hr2["token"]; u2 = hr2["user"]["id"]
hr3 = ok(call("POST", "/api/user/auth/register", body={"phone": p3, "password": "Passw0rd!23", "role": "HR", "nickname": "HR3外部"}), "reg hr3"); H3 = hr3["token"]
rec("A2 注册 HR2/HR3", True, "%s / %s" % (p2, p3))

# invite validation
st, j = call("POST", "/api/company/members", H1, {"phone": "13977880703"}); rec("B1 邀请 SEEKER 手机号→30012", j.get("code") == 30012, "code=%s" % j.get("code"))
m = ok(call("POST", "/api/company/members", H1, {"phone": p2}), "invite hr2")
rec("B2 邀请 HR2 成功（脱敏手机号）", m.get("userId") == u2 and "*" in str(m.get("phone")), "member=%s" % m)
st, j = call("POST", "/api/company/members", H1, {"phone": p2}); rec("B3 重复邀请→30010", j.get("code") == 30010, "code=%s" % j.get("code"))
ml = ok(call("GET", "/api/company/members", H1), "members list")
rec("B4 成员列表含 HR2、owner 视角", ml.get("myRole") == "OWNER" and any(x.get("userId") == u2 for x in ml.get("members", [])), "members=%s" % [(x.get("userId"), x.get("nickname")) for x in ml.get("members", [])])
# HR2 notification
ns = ok(call("GET", "/api/notify/notifications?pageSize=20", H2), "hr2 notif")
rec("B5 HR2 收到「已加入企业」站内信", any(n.get("type") == "COMPANY_MEMBER" or "已加入企业" in (n.get("title") or "") for n in ns.get("items", [])), "titles=%s" % [n.get("title") for n in ns.get("items", [])][:3])

# HR2 as member
m2 = ok(call("GET", "/api/company/companies/mine", H2), "hr2 mine(company)")
rec("C1 成员 HR2 /mine 返回同公司且 myRole=MEMBER", m2.get("id") == cid and m2.get("myRole") == "MEMBER", "companyId=%s myRole=%s" % (m2.get("id"), m2.get("myRole")))
jm2 = ok(call("GET", "/api/job/jobs/mine?page=1&pageSize=50", H2), "hr2 jobs")
rec("C2 成员可看同企业职位（job mine 共享）", any(j.get("id") == JID for j in jm2.get("items", [])), "total=%s" % jm2.get("total"))
mg = ok(call("GET", "/api/job/jobs/%s/manage" % JID, H2), "hr2 manage job")
rec("C3 成员可 manage 同企业职位", mg.get("id") == JID, "title=%s" % mg.get("title"))
# member can create job draft
nj = ok(call("POST", "/api/job/jobs", H2, {"title": "成员创建职位-" + ts, "category": "技术研发", "city": "上海", "workType": "FULL_TIME"}), "hr2 create job")
jm1b = ok(call("GET", "/api/job/jobs/mine?page=1&pageSize=50", H1), "hr1 jobs2")
rec("C4 成员新建职位进入企业共享列表", any(j.get("id") == nj["id"] for j in jm1b.get("items", [])), "newJob=%s" % nj["id"])
st, j = call("PUT", "/api/company/companies/mine", H2, {"name": "x"}); rec("C5 成员修改企业资料→20003", j.get("code") == 20003, "code=%s" % j.get("code"))
st, j = call("POST", "/api/company/companies/mine/submit", H2); rec("C6 成员提交认证→20003", j.get("code") == 20003, "code=%s" % j.get("code"))
st, j = call("POST", "/api/company/members", H2, {"phone": p3}); rec("C7 成员邀请他人→20003", j.get("code") == 20003, "code=%s" % j.get("code"))
st, j = call("DELETE", "/api/company/members/%s" % u2, H2); rec("C8 成员移除他人→20003", j.get("code") == 20003, "code=%s" % j.get("code"))
ml2 = ok(call("GET", "/api/company/members", H2), "hr2 members"); rec("C9 成员可读成员列表（myRole MEMBER）", ml2.get("myRole") == "MEMBER", "myRole=%s" % ml2.get("myRole"))
# HR3 external
st, j = call("GET", "/api/job/jobs/%s/manage" % JID, H3); rec("D1 外部 HR3 访问该职位→20003/40012", j.get("code") in (20003, 40012), "code=%s" % j.get("code"))

# recommend candidates
sk = ok(call("POST", "/api/user/auth/login", body={"phone": "13977880703", "password": "Passw0rd!23"}), "seeker login"); ST = sk["token"]
mine = ok(call("GET", "/api/resume/resumes/mine", ST), "seeker resumes")
opened = None
for r in mine:
    if r.get("visibility") == "OPEN_TO_RECOMMEND":
        opened = r; break
if not opened:
    r0 = mine[0]; ok(call("PUT", "/api/resume/resumes/%s/visibility" % r0["id"], ST, {"visibility": "OPEN_TO_RECOMMEND"}), "open"); opened = r0
skills = list(dict.fromkeys((opened.get("skills") or []) + ["Java", "Spring Boot"]))
body = {k: opened.get(k) for k in ["basic", "intent", "educations", "experiences", "projects", "skills", "selfEvaluation"]}
body["skills"] = skills
ok(call("PUT", "/api/resume/resumes/%s" % opened["id"], ST, body), "update resume skills")
rc = ok(call("GET", "/api/resume/talent/recommend?jobId=%s&limit=5" % JID, H1), "recommend")
hit = [x for x in rc.get("items", []) if x.get("resumeId") == opened["id"]]
rec("E1 按职位推荐候选人命中开放简历（脱敏+匹配技能）", len(hit) == 1 and hit[0].get("matchCount", 0) >= 1 and "*" in str(hit[0].get("name")) and len(hit[0].get("matchedSkills") or []) >= 1, "jobTitle=%s keywords=%s hit=%s" % (rc.get("jobTitle"), (rc.get("keywords") or [])[:6], (hit[0].get("matchedSkills") if hit else None)))
st, j = call("GET", "/api/resume/talent/recommend?jobId=%s" % JID, ST); rec("E2 SEEKER 调推荐→20003", j.get("code") == 20003, "code=%s" % j.get("code"))
st, j = call("GET", "/api/resume/talent/recommend?jobId=99999999", H1); rec("E3 职位不存在→40010", j.get("code") == 40010, "code=%s" % j.get("code"))

# remove member
rm = ok(call("DELETE", "/api/company/members/%s" % u2, H1), "remove hr2")
rec("F1 移除成员成功", rm.get("removed") is True, "resp=%s" % rm)
st, j = call("DELETE", "/api/company/members/%s" % u2, H1); rec("F2 再次移除→30011", j.get("code") == 30011, "code=%s" % j.get("code"))
c2 = ok(call("GET", "/api/company/companies/mine", H2), "hr2 mine after remove")
rec("F3 移除后成员公司归属消失", c2 is None, "mine=%s" % c2)
st, j = call("GET", "/api/job/jobs/mine", H2); rec("F4 移除后成员看职位→空/40012", (j.get("code") == 0 and (j.get("data") or {}).get("total", 0) == 0) or j.get("code") == 40012, "code=%s total=%s" % (j.get("code"), ((j.get("data") or {}).get("total"))))
# regression
apps = ok(call("GET", "/api/application/applications?page=1&pageSize=5", H1), "hr1 applications")
rec("G1 回归：HR1 候选人列表可用", True, "total=%s" % apps.get("total"))

passed = sum(1 for _, o in R if o); failed = [n for n, o in R if not o]
print("\n===== M5 E2E 汇总：PASS %d / %d =====" % (passed, len(R)))
for n in failed: print("FAIL:", n)
sys.exit(0 if not failed else 1)
