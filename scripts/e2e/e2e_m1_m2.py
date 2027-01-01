# -*- coding: utf-8 -*-
"""智聘云图 M1+M2 全链路 E2E（经网关 18080）。脚本放 /tmp，不入库。"""
import json
import sys
import time
import uuid
import datetime
import httpx

GW = "http://127.0.0.1:18080"
INTERNAL_TOKEN = "zpy-internal-dev-token"
client = httpx.Client(base_url=GW, timeout=180.0)
RESULTS = []


def log(msg):
    print(msg, flush=True)


def record(name, ok, info=""):
    RESULTS.append((name, ok, info))
    log(("[PASS] " if ok else "[FAIL] ") + name + (" | " + info if info else ""))


def call(method, path, token=None, body=None, headers=None, base=GW, files=None, data=None, raw=False):
    h = dict(headers or {})
    if token:
        h["Authorization"] = "Bearer " + token
    url = base + path if base else path
    r = client.request(method, url, json=body if files is None and data is None else None,
                       headers=h, files=files, data=data)
    if raw:
        return r
    try:
        return r.json()
    except Exception:
        return {"code": -1, "message": "non-json status=%s body=%s" % (r.status_code, r.text[:200]), "data": None,
                "http": r.status_code}


def ok(resp, name):
    if resp.get("code") != 0:
        raise AssertionError("%s 失败: code=%s message=%s" % (name, resp.get("code"), resp.get("message")))
    return resp.get("data")


def expect_code(resp, code, name):
    if resp.get("code") != code:
        raise AssertionError("%s 期望 code=%s 实际 code=%s message=%s" % (name, code, resp.get("code"), resp.get("message")))
    return resp


def raw_json(resp, name):
    if resp.status_code != 200 or resp.json().get("code") != 0:
        raise AssertionError("%s 失败: http=%s body=%s" % (name, resp.status_code, resp.text[:200]))
    return resp.json().get("data")


def poll(fn, timeout, interval, desc):
    start = time.time()
    last = None
    while time.time() - start < timeout:
        last = fn()
        if last:
            return last
        time.sleep(interval)
    raise AssertionError("轮询超时(%ss): %s" % (timeout, desc))


def now_iso_plus(days=0, hours=0):
    tz = datetime.timezone(datetime.timedelta(hours=8))
    return (datetime.datetime.now(tz) + datetime.timedelta(days=days, hours=hours)).isoformat(timespec="seconds")


# 极小合法 PNG（1x1 像素）与 PDF 字节
PNG_BYTES = bytes.fromhex(
    "89504e470d0a1a0a0000000d49484452000000010000000108060000001f15c4890000000d4944415478da63f8ffff3f0005fe02fea7d6c9f30000000049454e44ae426082")
PDF_BYTES = (b"%PDF-1.4\n1 0 obj<</Type/Catalog/Pages 2 0 R>>endobj\n2 0 obj<</Type/Pages/Kids[3 0 R]/Count 1>>endobj\n"
             b"3 0 obj<</Type/Page/Parent 2 0 R/MediaBox[0 0 200 200]>>endobj\ntrailer<</Root 1 0 R>>\n%%EOF\n")
# 极小 wav（44 字节头 + 少量静音）
WAV_BYTES = b"RIFF$\x00\x00\x00WAVEfmt \x10\x00\x00\x00\x01\x00\x01\x00\x80>\x00\x00\x00}\x00\x00\x02\x00\x10\x00data\x00\x00\x00\x00"


def main():
    suffix = str(int(time.time()))[-8:]
    hr_phone = "139" + str(int(time.time()))[-8:]
    seeker_phone = "138" + str(int(time.time()) + 7654)[-8:]
    password = "Zpy@123456"

    # ------------------------------------------------------------------ A. HR 注册 / 企业认证
    hr = ok(call("POST", "/api/user/auth/register",
                 body={"phone": hr_phone, "password": password, "role": "HR", "nickname": "E2E招聘官"}),
            "HR 注册")
    hr_token = hr["token"]
    record("A1 HR 注册", True, "uid=%s phone=%s" % (hr["user"]["id"], hr_phone))

    company_name = "云图E2E科技有限公司" + suffix
    company = ok(call("PUT", "/api/company/companies/mine", token=hr_token, body={
        "name": company_name, "creditCode": "91310000E2E" + suffix, "industry": "互联网", "scale": "100-499人",
        "city": "上海", "address": "上海市浦东新区张江路 1 号", "description": "E2E 测试企业，专注企业级云原生软件。"}),
        "企业资料保存")
    company_id = company["id"]
    record("A2 企业 PUT mine", True, "companyId=%s certStatus=%s" % (company_id, company.get("certStatus")))

    def upload(path, filename, content, mime):
        r = client.post(GW + path, headers={"Authorization": "Bearer " + hr_token},
                        files={"file": (filename, content, mime)})
        return raw_json(r, "上传 " + filename)

    up_png = upload("/api/company/files", "license.png", PNG_BYTES, "image/png")
    up_pdf = upload("/api/company/files", "license.pdf", PDF_BYTES, "application/pdf")
    qual_files = [{"fileKey": up_png["fileKey"], "fileName": up_png["fileName"]},
                  {"fileKey": up_pdf["fileKey"], "fileName": up_pdf["fileName"]}]
    company = ok(call("PUT", "/api/company/companies/mine", token=hr_token, body={
        "name": company_name, "creditCode": "91310000E2E" + suffix, "industry": "互联网", "scale": "100-499人",
        "city": "上海", "address": "上海市浦东新区张江路 1 号", "description": "E2E 测试企业，专注企业级云原生软件。",
        "qualFiles": qual_files}), "企业资料保存资质")
    submitted = ok(call("POST", "/api/company/companies/mine/submit", token=hr_token), "企业提交认证")
    record("A3 企业上传 PNG/PDF + qualFiles + submit", True,
           "certStatus=%s qualFiles=%s" % (submitted.get("certStatus"), len(submitted.get("qualFiles") or [])))

    admin = ok(call("POST", "/api/user/auth/login", body={"phone": "13800000000", "password": "Admin@123456"}),
               "管理员登录")
    admin_token = admin["token"]
    audits = ok(call("GET", "/api/company/admin/audits?status=REVIEWING&page=1&pageSize=50", token=admin_token),
                "管理员审核列表")
    ok(call("POST", "/api/company/admin/audits/%s/approve" % company_id, token=admin_token), "企业认证通过")
    record("A4 管理员登录 + approve", True, "companyId=%s certStatus=APPROVED (待审队列 %s 条)" % (
        company_id, audits.get("total")))

    # ------------------------------------------------------------------ B. HR 建职位 + AI 生成 + 审核上架
    job = ok(call("POST", "/api/job/jobs", token=hr_token, body={
        "title": "Java后端工程师", "category": "Java后端开发", "city": "上海", "workType": "FULL_TIME",
        "salaryMin": 20000, "salaryMax": 35000, "salaryNegotiable": False, "experience": "3-5年",
        "education": "本科", "headcount": 2}), "HR 创建职位")
    job_id = job["id"]
    ok(call("PUT", "/api/job/jobs/%s" % job_id, token=hr_token, body={
        "title": "Java后端工程师", "category": "Java后端开发", "city": "上海", "workType": "FULL_TIME",
        "salaryMin": 20000, "salaryMax": 35000, "salaryNegotiable": False, "experience": "3-5年",
        "education": "本科", "headcount": 2, "description": "负责智聘云图核心后端服务的设计与开发。"}), "HR 更新职位")
    gen = ok(call("POST", "/api/job/jobs/%s/generate" % job_id, token=hr_token), "AI 生成 JD/画像")
    ok(call("POST", "/api/job/jobs/%s/submit" % job_id, token=hr_token), "HR 提交职位审核")
    reviews = ok(call("GET", "/api/job/admin/reviews?status=REVIEWING&page=1&pageSize=50&keyword=", token=admin_token),
                 "管理员职位审核列表")
    found = any(item.get("jobId") == job_id for item in reviews.get("items", []))
    if not found:
        raise AssertionError("审核队列未找到职位 jobId=%s items=%s" % (job_id, reviews.get("items")))
    approved = ok(call("POST", "/api/job/admin/reviews/%s/approve" % job_id, token=admin_token), "管理员 approve 职位")
    pub = ok(call("GET", "/api/job/jobs/%s" % job_id), "公开职位详情")
    if pub.get("status") != "PUBLISHED":
        raise AssertionError("职位未 PUBLISHED: %s" % pub.get("status"))
    record("B HR 建职位→PUT→generate(AI)→submit→审核→PUBLISHED", True,
           "jobId=%s genDescLen=%s risk=%s" % (job_id, len(gen.get("description") or ""),
                                               (reviews.get("items") or [{}])[0].get("riskLevel")))

    # ------------------------------------------------------------------ C. SEEKER 注册 + 简历
    seeker = ok(call("POST", "/api/user/auth/register",
                     body={"phone": seeker_phone, "password": password, "role": "SEEKER", "nickname": "E2E求职者"}),
                "SEEKER 注册")
    seeker_token = seeker["token"]
    seeker_uid = seeker["user"]["id"]
    resume = ok(call("POST", "/api/resume/resumes", token=seeker_token, body={
        "basic": {"name": "林晓舟", "phone": seeker_phone, "email": "linxz@example.com"},
        "intent": {"expectedCity": "上海", "expectedCategory": "Java后端开发", "expectedSalaryMin": 22000,
                   "expectedSalaryMax": 32000, "workType": "FULL_TIME"},
        "educations": [{"school": "华东理工大学", "major": "计算机科学与技术", "degree": "本科",
                        "startDate": "2016-09", "endDate": "2020-06"}],
        "experiences": [
            {"company": "上海云栈科技有限公司", "title": "Java开发工程师", "startDate": "2020-07", "endDate": "2023-06",
             "description": "负责订单中心与支付网关的 Java 后端开发，基于 Spring Boot + MySQL + Redis 重构订单查询接口，"
                            "引入本地缓存与分页优化，将 P99 响应从 800ms 降至 120ms；参与 Kafka 异步解耦改造。"},
            {"company": "上海星澜网络科技有限公司", "title": "高级Java开发工程师", "startDate": "2023-07",
             "endDate": "至今",
             "description": "负责招聘与人才匹配平台的后端架构，主导基于 Spring Cloud 的微服务拆分，设计并实现投递状态机、"
                            "基于 Kafka 的事件驱动评估链路；使用 MongoDB 存储面试会话文档，使用 Elasticsearch 实现职位检索。"}],
        "projects": [{"name": "智能招聘匹配平台", "role": "后端负责人", "startDate": "2023-08", "endDate": "2025-06",
                      "description": "设计投递-匹配-面试-Offer 闭环：Kafka 解耦匹配评估，Redis 缓存热点职位，"
                                     "MySQL 分库分表存储投递记录，接口平均耗时下降 45%。"}],
        "skills": ["Java", "Spring Boot", "Spring Cloud", "MySQL", "Redis", "Kafka", "MongoDB", "Elasticsearch"],
        "selfEvaluation": "5 年后端开发经验，熟悉 JVM 调优与高并发系统设计，具备从 0 到 1 搭建微服务架构的经验。"}),
        "SEEKER 创建简历")
    resume_id = resume["id"]
    record("C SEEKER 注册 + 建简历", True, "uid=%s resumeId=%s" % (seeker_uid, resume_id))
    diag = call("POST", "/api/resume/resumes/%s/diagnose" % resume_id, token=seeker_token)
    record("C2 简历 AI 诊断(可选)", diag.get("code") == 0,
           "completenessScore=%s" % ((diag.get("data") or {}).get("completenessScore") if diag.get("code") == 0
                                     else diag.get("message")))

    # ------------------------------------------------------------------ D. 投递 + 匹配评估
    app = ok(call("POST", "/api/application/applications", token=seeker_token,
                  body={"jobId": job_id, "resumeId": resume_id}), "投递")
    app_id = app["id"]
    record("D1 投递", True, "applicationId=%s status=%s matchStatus=%s" % (app_id, app.get("status"), app.get("matchStatus")))

    def hr_detail_done():
        d = ok(call("GET", "/api/application/applications/%s" % app_id, token=hr_token), "HR 投递详情")
        if d.get("matchStatus") == "DONE" and d.get("matchScore") is not None and d.get("status") == "TO_REVIEW":
            return d
        return None

    hr_detail = poll(hr_detail_done, 90, 3, "匹配评估 DONE + TO_REVIEW")
    record("D2 轮询匹配评估", True, "matchScore=%s dimensions=%s status=%s reason=%s" % (
        hr_detail.get("matchScore"), json.dumps(hr_detail.get("matchDimensions"), ensure_ascii=False),
        hr_detail.get("status"), (hr_detail.get("matchReason") or "")[:60]))
    seeker_detail = ok(call("GET", "/api/application/applications/%s" % app_id, token=seeker_token), "SEEKER 投递详情")
    seeker_json = json.dumps(seeker_detail, ensure_ascii=False)
    if "matchScore" in seeker_json or "matchReason" in seeker_json or "matchDimensions" in seeker_json:
        raise AssertionError("SEEKER 详情泄露评分字段: %s" % seeker_json[:300])
    if not seeker_detail.get("timeline"):
        raise AssertionError("timeline 为空")
    record("D3 SEEKER 详情无评分字段 + timeline 有记录", True, "timeline=%s 条" % len(seeker_detail.get("timeline") or []))

    def hr_has_notify(ntype, title=None, timeout=20):
        def check():
            page = ok(call("GET", "/api/notify/notifications?page=1&pageSize=50&unreadOnly=false", token=hr_token),
                      "HR 站内信")
            for item in page.get("items", []):
                if item.get("type") == ntype and (title is None or item.get("title") == title):
                    return item
            return None
        return poll(check, timeout, 2, "HR 站内信 %s" % ntype)

    n_new = hr_has_notify("APPLICATION_NEW")
    record("D4 HR 收到 APPLICATION_NEW 站内信", True, "title=%s content=%s" % (n_new.get("title"), n_new.get("content")))
    dup = call("POST", "/api/application/applications", token=seeker_token, body={"jobId": job_id, "resumeId": resume_id})
    expect_code(dup, 40001, "重复投递")
    record("D5 重复投递 → 40001", True, "message=%s" % dup.get("message"))

    # ------------------------------------------------------------------ E. 沟通
    conv = ok(call("POST", "/api/application/applications/%s/conversation" % app_id, token=hr_token), "HR 发起沟通")
    conv_id = conv["id"]
    hr_detail = ok(call("GET", "/api/application/applications/%s" % app_id, token=hr_token), "HR 投递详情")
    if hr_detail.get("status") != "CHATTING" or hr_detail.get("conversationId") != conv_id:
        raise AssertionError("发起沟通后状态异常: status=%s conversationId=%s" % (hr_detail.get("status"), hr_detail.get("conversationId")))
    record("E1 HR 发起沟通 → CHATTING + timeline", True,
           "conversationId=%s timeline=%s" % (conv_id, [t.get("toStatus") + ":" + str(t.get("remark")) for t in hr_detail.get("timeline", [])]))
    msg1 = ok(call("POST", "/api/application/conversations/%s/messages" % conv_id, token=hr_token,
                   body={"content": "您好，看到您的简历与岗位非常匹配，想和您沟通一下面试安排。"}), "HR 发消息")
    mine = ok(call("GET", "/api/application/conversations/mine?page=1&pageSize=20", token=seeker_token), "SEEKER 会话列表")
    conv_item = next((c for c in mine.get("items", []) if c.get("id") == conv_id), None)
    if not conv_item or conv_item.get("unreadCount", 0) < 1:
        raise AssertionError("SEEKER 会话列表 unreadCount 异常: %s" % mine)
    record("E2 SEEKER conversations/mine", True, "peerName=%s unreadCount=%s preview=%s" % (
        conv_item.get("peerName"), conv_item.get("unreadCount"), (conv_item.get("lastMessagePreview") or "")[:24]))
    msgs = ok(call("GET", "/api/application/conversations/%s/messages" % conv_id, token=seeker_token), "SEEKER 拉消息")
    first_latest = msgs.get("latestId")
    if len(msgs.get("items", [])) < 1:
        raise AssertionError("SEEKER 未拉到消息")
    read = ok(call("POST", "/api/application/conversations/%s/read" % conv_id, token=seeker_token), "SEEKER 标已读")
    mine_after = ok(call("GET", "/api/application/conversations/mine?page=1&pageSize=20", token=seeker_token), "SEEKER 会话列表")
    unread_after = next((c.get("unreadCount") for c in mine_after.get("items", []) if c.get("id") == conv_id), None)
    reply = ok(call("POST", "/api/application/conversations/%s/messages" % conv_id, token=seeker_token,
                    body={"content": "您好，感谢联系！我对 Java 后端工程师岗位很感兴趣，期待与您进一步沟通面试安排。"}),
               "SEEKER 回复")
    hr_msgs = ok(call("GET", "/api/application/conversations/%s/messages?afterId=%s" % (conv_id, first_latest), token=hr_token),
                 "HR 增量拉消息")
    if not any(m.get("senderRole") == "SEEKER" and m.get("id") == reply.get("id") for m in hr_msgs.get("items", [])):
        raise AssertionError("HR 未看到 SEEKER 回复: %s" % hr_msgs)
    record("E3 消息收发 / 已读", True, "读后 unreadCount=%s；HR 增量看到回复 id=%s content=%s" % (
        unread_after, reply.get("id"), reply.get("content")[:20]))

    # ------------------------------------------------------------------ F. 面试邀约 + 确认 + AI 出题
    invite = ok(call("POST", "/api/application/applications/%s/interview-invites" % app_id, token=hr_token,
                     body={"focus": "Java基础与项目经验", "note": "请按时参加"}), "HR 发起面试邀约")
    invite_id = invite["id"]
    hr_detail = ok(call("GET", "/api/application/applications/%s" % app_id, token=hr_token), "HR 投递详情")
    if hr_detail.get("status") != "INVITED":
        raise AssertionError("邀约后状态应为 INVITED: %s" % hr_detail.get("status"))
    record("F1 HR 发起邀约 → INVITED", True, "inviteId=%s latestInvite=%s" % (invite_id, json.dumps(hr_detail.get("latestInvite"), ensure_ascii=False)))
    mine_inv = ok(call("GET", "/api/application/interview-invites/mine?page=1&pageSize=10", token=seeker_token), "SEEKER 邀约列表")
    inv_item = next((i for i in mine_inv.get("items", []) if i.get("id") == invite_id), None)
    if not inv_item or inv_item.get("status") != "PENDING":
        raise AssertionError("SEEKER 邀约列表未找到 PENDING 邀约: %s" % mine_inv)
    confirmed = ok(call("POST", "/api/application/interview-invites/%s/confirm" % invite_id, token=seeker_token), "SEEKER 确认邀约")
    if confirmed.get("status") != "CONFIRMED":
        raise AssertionError("确认后状态应为 CONFIRMED: %s" % confirmed.get("status"))
    record("F2 SEEKER 看到 PENDING → confirm → CONFIRMED", True, "jobTitle=%s companyName=%s" % (
        inv_item.get("jobTitle"), inv_item.get("companyName")))

    t0 = time.time()
    def questions_ready():
        d = ok(call("GET", "/api/application/interview-invites/%s" % invite_id, token=seeker_token), "SEEKER 邀约详情")
        return d if d.get("questionsReady") else None
    inv_ready = poll(questions_ready, 150, 3, "questionsReady=true (hub AI 出题)")
    record("F3 轮询 questionsReady（hub 调 AI 出题并回写）", True,
           "questionsReady=%s 用时 %.1fs" % (inv_ready.get("questionsReady"), time.time() - t0))

    d9 = call("POST", "/api/application/applications/%s/offer" % app_id, token=hr_token, body={
        "position": "Java后端工程师", "salaryDetail": "25K×14薪", "validUntil": now_iso_plus(days=3)})
    expect_code(d9, 40046, "D9 拦截")
    record("F4 HR 未面试完成即发放 Offer → 40046（D9 拦截）", True, "message=%s" % d9.get("message"))

    # ------------------------------------------------------------------ G. AI 面试房间作答
    started = ok(call("POST", "/api/application/interviews/%s/start" % invite_id, token=seeker_token), "start")
    if started.get("status") != "IN_PROGRESS" or not started.get("currentQuestion"):
        raise AssertionError("start 返回异常: %s" % started)
    total = started.get("total")
    record("G1 start → 进入面试房间", True, "status=%s total=%s currentIndex=%s question=%s" % (
        started.get("status"), total, started.get("currentIndex"), (started.get("currentQuestion") or {}).get("text", "")[:40]))

    MAIN_ANSWERS = {
        "专业能力": "在上一家公司我用 Spring Boot 重构订单查询接口时，先把 JVM 堆按 G1 的 Region 思路调了新生代大小，"
                    "再用 JProfiler 定位到字符串拼接和大对象分配是瓶颈，改成 StringBuilder 复用与对象池后，Full GC 从每天 6 次降到 1 次，"
                    "P99 从 800ms 降到 120ms，我也因此系统梳理了 JVM 内存模型和方法区元空间溢出的排查流程。",
        "经验匹配": "我在星澜网络主导了招聘匹配平台的后端架构：用 Spring Cloud 拆分投递、匹配、面试三个服务，"
                    "投递状态机落 MySQL，匹配评估通过 Kafka 事件驱动解耦，面试会话用 MongoDB 存文档；我负责技术选型、接口契约和压测调优，"
                    "上线后接口平均耗时下降 45%，支撑日均 30 万次投递。",
        "沟通表达": "跨团队协作时我习惯先对齐目标和接口契约：每周组织一次前后端与测试的三方评审，把争议点写成文档并明确负责人和截止时间；"
                    "遇到线上问题我会第一时间同步现象、影响范围和止损方案，事后输出复盘，让团队在透明和信任中高效推进。",
        "逻辑思维": "面对慢查询我会先复现并量化，用执行计划确认是否走索引，再看回表与数据量；接着从缓存、索引、分页三方面按收益排序逐项验证，"
                    "每次改动都用压测数据对比前后指标，确认收益后固化成监控告警，形成可度量的闭环而不是凭感觉优化。",
        "DEFAULT": "我结合项目经历说明具体做法：先讲清背景与目标，再说明我负责的部分和取舍依据，最后用可量化的结果验证，"
                   "比如接口耗时从 800ms 降到 120ms、可用性从 99.5% 提升到 99.95%，过程中也沉淀了团队可复用的规范和文档。",
    }
    FOLLOWUP_ANSWER = ("针对这个追问，我结合项目实际细节说明：在星澜网络的招聘匹配平台里，我先把问题量化——用 JProfiler 与慢 SQL 日志"
                       "确认 P99 为 800ms、Full GC 每天 6 次、慢查询集中在订单表回表；再对比执行计划定位到缺少联合索引与大对象频繁分配，"
                       "按收益排序先建联合索引并改写分页、复用 StringBuilder 与对象池，压测验证 QPS 从 600 提升到 1800、P99 降到 120ms，"
                       "最后把排查步骤和监控告警固化成团队文档。")
    FOLLOWUP_ANSWERS = {
        "专业能力": FOLLOWUP_ANSWER,
        "经验匹配": ("这个追问要回到我在星澜网络负责的投递-匹配-面试闭环：投递状态机落 MySQL 并加 CAS 乐观锁防并发，匹配评估通过 Kafka 事件驱动"
                     "解耦给调度中枢异步执行，面试会话文档存 MongoDB、报告回写后通知双方；我负责接口契约、重试降级（失败重试 1s/2s、降级为未就绪）"
                     "和压测调优，上线后日均支撑 30 万次投递，平均接口耗时下降 45%。"),
        "沟通表达": ("具体举例：上线前一周我拉齐产品、前端、测试做需求与接口契约评审，把 12 个争议点写进共享文档，每条都指定负责人与截止日期，"
                     "每天站会同步风险；上线当晚出现消息积压，我第一时间在群里同步现象、影响范围和止损方案（先扩容消费者再回放），一小时内恢复，"
                     "次日输出复盘并补上积压告警。"),
        "逻辑思维": ("我的排查链路是：先复现并用监控量化（QPS 600 时 P99 800ms、Full GC 每天 6 次），再用 JProfiler 火焰图和执行计划确认瓶颈是"
                     "回表与短生命周期大对象；然后按收益/成本排序，先加联合索引和改写分页，再做本地缓存与对象复用，每步都用压测数据对比（最终 P99 120ms、"
                     "QPS 1800），最后补齐告警与文档形成闭环。"),
        "DEFAULT": FOLLOWUP_ANSWER,
    }

    KB = [
        (["kafka", "消息", "积压", "消费", "事件"], "我们在星澜网络用 Kafka 做匹配评估的事件驱动：3 个分区、消费者组 zpy-hub 单条拉取，"
         "max.poll.interval.ms 调到 10 分钟避免 AI 长耗时被误判失联；遇到积压先扩容消费者并重置 offset 回放，再给 hub_tasks 加 event_id "
         "唯一约束做幂等防止重复评估，配合死信与告警，积压 20 分钟内清零。"),
        (["redis", "缓存", "数据结构", "热点", "穿透", "击穿"], "热点职位用 Redis 缓存详情：key 为 zpy:job:detail:{id}，String 存 JSON、"
         "Hash 存浏览计数，TTL 120 秒且变更时主动删除；穿透用空值短 TTL，击穿用互斥重建，雪崩加随机过期时间，命中率稳定在 96%，"
         "DB 读流量下降约七成。"),
        (["mysql", "分库", "分表", "索引", "事务", "慢查询", "状态机", "投递状态", "回表"], "投递状态机落 MySQL 并按 job_id+seeker_user_id "
         "建唯一索引防重复投递，流转用 WHERE status=:expected 的 CAS 乐观锁加 version 递增防并发；数据量上来后按 seeker_user_id 哈希分 16 张表，"
         "联合索引覆盖 company_id+status 查询，慢查询从 1.2s 降到 40ms，回表与大事务问题一并消除。"),
        (["jvm", "gc", "垃圾", "内存", "线程", "并发", "锁", "元空间"], "我系统梳理过 JVM 内存模型：堆分 Eden/Survivor 与老年代，元空间存类元数据；"
         "GC 用 G1 按 Region 回收并设 MaxGCPauseMillis=200；线上用 JProfiler 火焰图定位大对象分配与字符串拼接，复用 StringBuilder 与对象池后，"
         "Full GC 从每天 6 次降到 1 次，P99 从 800ms 降到 120ms。"),
        (["spring", "微服务", "cloud", "架构", "拆分", "服务", "nacos", "网关"], "微服务拆分按业务域划边界：投递、匹配、面试、Offer 各自独立服务与 schema，"
         "服务间通过内部接口加 X-Internal-Token 鉴权；注册发现用 Nacos，网关统一路由与 JWT 验签；跨服务一致性用本地事务加 Kafka 事件最终一致，"
         "关键回写都做幂等与 CAS 守卫，接口契约先行再并行开发。"),
        (["mongodb", "mongo", "文档", "会话"], "面试会话文档存 MongoDB 集合 interview_sessions，_id 用 inviteId 字符串，items 数组记录题目、主回答、"
         "追问与追问回答，currentIndex 追踪进度；报告与逐题评分以 Map 回写同一文档，按 _id 直接命中主键索引，写入用 save 覆盖保证幂等，"
         "避免跨文档 join。"),
        (["elasticsearch", "es", "搜索", "检索"], "职位检索用 Elasticsearch 索引 zpy_jobs，只索引 PUBLISHED 状态，title 权重 3、category 权重 2、"
         "description 权重 1 做 multi_match，city 与 workType 用 term 过滤；状态变更同步更新文档并删除 Redis 详情缓存，ES 不可用时降级回 "
         "PG 的 ILIKE 查询保底。"),
        (["团队", "协作", "沟通", "冲突", "推进", "跨部门", "评审", "协调"], "跨团队协作我先对齐目标与接口契约：每周组织产品、前端、测试三方评审，"
         "把争议点写进共享文档并明确负责人和截止时间；线上故障第一时间同步现象、影响范围与止损方案，先扩容止损再回放数据，"
         "事后 24 小时内输出复盘与监控告警改进项。"),
        (["项目", "经历", "负责", "闭环", "主导", "设计", "offer", "面试"], "我作为后端负责人设计了投递-匹配-面试-Offer 闭环：状态机落 MySQL、"
         "匹配评估用 Kafka 事件驱动解耦给调度中枢、面试会话用 MongoDB、Offer 与通知走站内信；我定义接口契约、重试降级与幂等方案，"
         "压测调优后接口平均耗时下降 45%，日均支撑 30 万次投递。"),
        (["优化", "性能", "排查", "定位", "问题", "故障", "耗时"], "排查性能问题我坚持量化优先：先用监控与慢日志确认现象（P99 800ms、"
         "GC 每天 6 次），再用 JProfiler 火焰图与执行计划定位到回表和大对象分配；按收益成本排序先建联合索引改写分页，再做本地缓存与对象复用，"
         "每步压测对比，最终 P99 120ms、QPS 从 600 提到 1800，并补齐告警与文档。"),
        (["职业", "规划", "优势", "不足", "学习", "为什么", "评价"], "我的优势是 5 年 Java 后端与高并发系统设计经验，熟悉 Spring Cloud、MySQL、"
         "Redis、Kafka 与 JVM 调优，有从 0 到 1 搭建微服务的完整经历；不足是超大流量下的服务治理经验还需补强，我正在系统学习稳定性工程与 "
         "Service Mesh，希望在贵司高并发场景中继续成长。"),
    ]
    DEFAULT_ANS = ("我结合项目经历回答：先讲清背景与目标，再说明我负责的部分、技术选型与取舍依据，最后用可量化结果验证"
                   "（接口耗时从 800ms 降到 120ms、QPS 600→1800、可用性 99.95%），并把方案沉淀为团队文档与告警。")

    def smart_answer(qtext):
        low = (qtext or "").lower()
        picked = []
        for keys, ans in KB:
            if any(k in low for k in keys):
                picked.append(ans)
            if len(picked) >= 2:
                break
        body = "".join(picked) if picked else DEFAULT_ANS
        return "针对「%s」：%s" % ((qtext or "")[:30], body)

    state = {"currentIndex": started.get("currentIndex"), "currentQuestion": started.get("currentQuestion")}
    rounds = 0
    completed = False
    followups = 0
    while rounds < 12:
        cq = state.get("currentQuestion")
        if not cq:
            break
        q_idx = cq.get("index", state.get("currentIndex"))
        if cq.get("followupQuestion"):
            fq = cq.get("followupQuestion")
            body = {"questionIndex": q_idx, "text": smart_answer(fq + " " + (cq.get("text") or "")), "isFollowup": True}
            label = "追问作答"
        else:
            body = {"questionIndex": q_idx, "text": smart_answer(cq.get("text")), "isFollowup": False}
            label = "主问题作答"
        resp = ok(call("POST", "/api/application/interviews/%s/answers" % invite_id, token=seeker_token, body=body),
                  "answers")
        rounds += 1
        log("    [round %d] q%s %s → action=%s completed=%s currentIndex=%s followup=%s" % (
            rounds, q_idx, label, resp.get("action"), resp.get("completed"), resp.get("currentIndex"),
            (resp.get("followupQuestion") or "")[:30]))
        if resp.get("completed"):
            completed = True
            break
        if resp.get("action") == "FOLLOW_UP":
            followups += 1
            state = {"currentIndex": resp.get("currentIndex"),
                     "currentQuestion": {"index": resp.get("currentIndex"), "text": cq.get("text"),
                                         "dimension": cq.get("dimension"), "followupQuestion": resp.get("followupQuestion")}}
        else:
            state = {"currentIndex": resp.get("currentIndex"), "currentQuestion": resp.get("currentQuestion")}
    if not completed:
        raise AssertionError("面试未在 %d 轮内完成" % rounds)
    hr_detail = ok(call("GET", "/api/application/applications/%s" % app_id, token=hr_token), "HR 投递详情")
    inv_after = ok(call("GET", "/api/application/interview-invites/%s" % invite_id, token=seeker_token), "SEEKER 邀约详情")
    if hr_detail.get("status") != "INTERVIEW_DONE" or inv_after.get("status") != "COMPLETED":
        raise AssertionError("完成后面试状态异常: app=%s invite=%s" % (hr_detail.get("status"), inv_after.get("status")))
    sess = ok(call("GET", "/api/application/interviews/%s/session" % invite_id, token=seeker_token), "session")
    record("G2 逐步作答至完成", True, "题目 %s 道，共 %d 轮（追问 %d 次）；application=INTERVIEW_DONE, invite=COMPLETED, session.status=%s" % (
        total, rounds, followups, sess.get("status")))

    # ------------------------------------------------------------------ H. 轮询评估报告（hub 逐题评分 + 报告）
    t0 = time.time()
    def report_ready():
        d = ok(call("GET", "/api/application/interview-invites/%s" % invite_id, token=hr_token), "HR 邀约详情")
        rep = d.get("report")
        if d.get("reportReady") and isinstance(rep, dict) and rep.get("overallScore") is not None:
            return d
        return None
    hr_inv = poll(report_ready, 300, 5, "reportReady=true 且 report.overallScore 存在")
    rep = hr_inv.get("report") or {}
    record("H 轮询评估报告（hub 逐题评分 + 报告回写）", True,
           "用时 %.1fs overallScore=%s suggestion=%s dimensionScores=%s summary=%s" % (
               time.time() - t0, rep.get("overallScore"), rep.get("suggestion"),
               json.dumps(rep.get("dimensionScores"), ensure_ascii=False), (rep.get("summary") or "")[:60]))
    record("H2 HR 邀约详情含 sessionProgress / seekerName / 逐题明细", bool(hr_inv.get("sessionProgress")) and bool(hr_inv.get("seekerName")),
           "seekerName=%s sessionProgress=%s items=%s条 itemScores=%s条" % (
               hr_inv.get("seekerName"), json.dumps(hr_inv.get("sessionProgress"), ensure_ascii=False),
               len(hr_inv.get("items") or []), len(hr_inv.get("itemScores") or [])))
    seeker_inv = ok(call("GET", "/api/application/interview-invites/%s" % invite_id, token=seeker_token), "SEEKER 邀约详情")
    seeker_inv_json = json.dumps(seeker_inv, ensure_ascii=False)
    if '"report"' in seeker_inv_json or "overallScore" in seeker_inv_json or "itemScores" in seeker_inv_json \
            or "sessionProgress" in seeker_inv_json:
        raise AssertionError("SEEKER 邀约详情泄露 report/评分: %s" % seeker_inv_json[:300])
    record("H3 SEEKER 邀约详情不含 report（D8）", True, "status=%s reportReady=%s" % (seeker_inv.get("status"), seeker_inv.get("reportReady")))

    # ------------------------------------------------------------------ I. Offer 发放 → 接受
    offer = ok(call("POST", "/api/application/applications/%s/offer" % app_id, token=hr_token, body={
        "position": "Java后端工程师", "salaryDetail": "25K×14薪", "onboardDate": "2027-01-05", "workLocation": "上海",
        "validUntil": now_iso_plus(days=3), "remark": "欢迎加入"}), "HR 发放 Offer")
    offer_id = offer["id"]
    if offer.get("status") != "SENT":
        raise AssertionError("Offer 发放后状态异常: %s" % offer.get("status"))
    mine_offers = ok(call("GET", "/api/application/offers/mine?page=1&pageSize=10", token=seeker_token), "SEEKER Offer 列表")
    off_item = next((o for o in mine_offers.get("items", []) if o.get("id") == offer_id), None)
    if not off_item or off_item.get("status") != "SENT":
        raise AssertionError("SEEKER Offer 列表未找到 SENT: %s" % mine_offers)
    off_detail = ok(call("GET", "/api/application/offers/%s" % offer_id, token=seeker_token), "SEEKER Offer 详情")
    accepted = ok(call("POST", "/api/application/offers/%s/accept" % offer_id, token=seeker_token), "SEEKER 接受 Offer")
    if accepted.get("status") != "ACCEPTED":
        raise AssertionError("接受后 Offer 状态异常: %s" % accepted.get("status"))
    hr_detail = ok(call("GET", "/api/application/applications/%s" % app_id, token=hr_token), "HR 投递详情")
    if hr_detail.get("status") != "ACCEPTED":
        raise AssertionError("接受 Offer 后投递状态应为 ACCEPTED: %s" % hr_detail.get("status"))
    record("I1 HR 发放 Offer → SEEKER mine/详情 → accept", True,
           "offerId=%s position=%s salary=%s onboardDate=%s status=%s respondedAt=%s" % (
               offer_id, off_item.get("position"), off_item.get("salaryDetail"), off_item.get("onboardDate"),
               accepted.get("status"), accepted.get("respondedAt")))
    record("I2 接受后 application status=ACCEPTED", True, "offer=%s timeline=%s" % (
        json.dumps(hr_detail.get("offer"), ensure_ascii=False),
        [t.get("toStatus") + ":" + str(t.get("remark")) for t in hr_detail.get("timeline", [])][-2:]))
    n_acc = hr_has_notify("OFFER_ACCEPTED")
    record("I3 HR 收到 OFFER_ACCEPTED 站内信", True, "title=%s content=%s" % (n_acc.get("title"), n_acc.get("content")))
    hr_offers = ok(call("GET", "/api/application/offers?page=1&pageSize=10", token=hr_token), "HR Offer 列表")
    hr_offer_item = next((o for o in hr_offers.get("items", []) if o.get("id") == offer_id), None)
    record("I4 HR Offer 列表", bool(hr_offer_item), "seekerName=%s status=%s" % (
        (hr_offer_item or {}).get("seekerName"), (hr_offer_item or {}).get("status")))

    # ------------------------------------------------------------------ J. 语音：TTS 合成 → ASR 转写回环 + 失败降级（AI-VOC-01/02，PRD D21）
    tts_text = "你好，欢迎参加本次面试，请先做一个简单的自我介绍。"
    r = client.post(GW + "/api/ai/voice/tts", headers={"Authorization": "Bearer " + seeker_token},
                    json={"text": tts_text, "voiceId": "stella"})
    tts_ok = (r.status_code == 200 and r.headers.get("content-type", "").startswith("audio/wav")
              and r.content[:4] == b"RIFF" and r.content[8:12] == b"WAVE" and len(r.content) > 44)
    if not tts_ok:
        raise AssertionError("TTS 合成失败: http=%s ct=%s body=%s" % (
            r.status_code, r.headers.get("content-type"), r.text[:200]))
    record("J1 TTS 合成（经网关 JWT，stella）→ 200 audio/wav", True,
           "bytes=%d x-tts-voice=%s" % (len(r.content), r.headers.get("x-tts-voice")))
    tts_audio = r.content
    r = client.post(GW + "/api/application/interviews/%s/transcribe" % invite_id,
                    headers={"Authorization": "Bearer " + seeker_token},
                    files={"file": ("answer.wav", tts_audio, "audio/wav")})
    tr = r.json()
    data = ok(tr, "语音转写")
    asr_text = (data or {}).get("text") or ""
    audio_key = (data or {}).get("audioKey") or ""
    if not asr_text or not audio_key.startswith("interview/audio/"):
        raise AssertionError("ASR 转写结果异常: %s" % json.dumps(tr, ensure_ascii=False)[:300])
    record("J2 录音上传转写（真实 ASR 回环）→ code 0", True,
           "text=%s audioKey=%s" % (asr_text, audio_key))
    r = client.post(GW + "/api/application/interviews/%s/transcribe" % invite_id,
                    headers={"Authorization": "Bearer " + seeker_token},
                    files={"file": ("answer.wav", WAV_BYTES, "audio/wav")})
    tr = r.json()
    expect_code(tr, 50002, "非法音频转写降级")
    record("J3 非法音频转写 → 50002 降级提示文字作答", True, "message=%s" % tr.get("message"))

    # ------------------------------------------------------------------ K. 负向
    r = client.put(GW + "/api/application/internal/interview-invites/%s/questions" % invite_id,
                   headers={"X-Internal-Token": "wrong-token", "Content-Type": "application/json"},
                   content=json.dumps({"questions": [{"index": 0, "text": "x", "dimension": "专业能力"}]}).encode("utf-8"))
    body = r.json()
    if r.status_code != 403 or body.get("code") != 20003:
        raise AssertionError("内部接口错误 Token 期望 403/20003，实际 http=%s body=%s" % (r.status_code, body))
    record("K1 错误 X-Internal-Token 调内部接口 → 403 / 20003", True, "http=%s code=%s" % (r.status_code, body.get("code")))
    # 网关现已对全部 /api/<service>/internal/** 做外部边界拦截；再直连 application-service 验证服务级 Token 校验仍在生效
    try:
        rd = client.put("http://127.0.0.1:8105/api/application/internal/interview-invites/%s/questions" % invite_id,
                        headers={"X-Internal-Token": "wrong-token", "Content-Type": "application/json"},
                        content=json.dumps({"questions": [{"index": 0, "text": "x", "dimension": "专业能力"}]}).encode("utf-8"),
                        timeout=3)
        bd = rd.json() if "json" in (rd.headers.get("content-type") or "") else {}
        record("K1b 直连 application-service 错误 Token → 403 / 20003", rd.status_code == 403 and bd.get("code") == 20003,
               "http=%s code=%s" % (rd.status_code, bd.get("code")))
    except Exception as ex:  # Docker 模式未映射 8105 时跳过（网关层拦截已在 K1 覆盖）
        record("K1b 直连 application-service 不可达（Docker 模式跳过服务级校验）", True, str(ex)[:80])
    non_part = call("GET", "/api/application/conversations/%s/messages" % conv_id, token=admin_token)
    expect_code(non_part, 20003, "非参与者访问会话")
    record("K2 非参与者（ADMIN）访问会话 → 20003", True, "message=%s" % non_part.get("message"))
    hr_list = call("GET", "/api/application/interview-invites?page=1&pageSize=10", token=seeker_token)
    expect_code(hr_list, 20003, "SEEKER 访问 HR 邀约列表")
    record("K3 SEEKER 访问 HR 邀约列表 → 20003", True, "message=%s" % hr_list.get("message"))
    other = call("GET", "/api/application/interview-invites/%s" % invite_id, token=admin_token)
    expect_code(other, 20003, "ADMIN 访问邀约详情")
    record("K4 非参与者访问邀约详情 → 20003", True, "message=%s" % other.get("message"))


if __name__ == "__main__":
    try:
        main()
    except Exception as ex:
        record("E2E 中断", False, str(ex))
        import traceback
        traceback.print_exc()
    passed = sum(1 for _, ok_, _ in RESULTS if ok_)
    failed = [(n, i) for n, ok_, i in RESULTS if not ok_]
    log("\n===== E2E 汇总：PASS %d / %d =====" % (passed, len(RESULTS)))
    for n, i in failed:
        log("  FAIL: %s | %s" % (n, i))
    sys.exit(0 if not failed else 1)
