# -*- coding: utf-8 -*-
"""智聘云图 M8 E2E：全量补齐验收（M8_CONTRACTS §13 场景 A–L）。

前置条件（运行前必须就绪，脚本不负责启动/重启任何服务）：
1. 本地通道接收端已启动（SMTP 127.0.0.1:1025 + HTTP 127.0.0.1:18081，JSONL=%TEMP%/zpy_m8_sink.jsonl）：
       ai-service/.venv/Scripts/python.exe scripts/e2e/m8_channel_sink.py
2. user-service / notify-service 已配置环境变量并重启生效：
       user-service  ：MAIL_HOST=127.0.0.1  MAIL_PORT=1025  SMS_WEBHOOK_URL=http://127.0.0.1:18081/sms
       notify-service：MAIL_HOST=127.0.0.1  MAIL_PORT=1025  NOTIFY_SMS_ENABLED=true  SMS_WEBHOOK_URL=http://127.0.0.1:18081/sms
3. ai-service：DEEPSEEK_API_KEY 已配置（流式问答 / 预测 / TTS / ASR）；本地 embedding 模型（bge-small-zh-v1.5）
   与 Milvus（127.0.0.1:19530）就绪（场景 K 向量召回）。
4. 网关 http://127.0.0.1:18080、全部业务服务（user/company/job/resume/application/notify/analytics/hub/ai）
   与 Redis 运行中；超级管理员 13800000000 / Admin@123456 可用。
5. 场景 G（网关限流）必须放在脚本最后执行：连续错误密码登录触发 HTTP 429/60002。脚本结束后请 leader
   清理 Redis 键 zpy:rl:*（或等待 60s 固定窗口过期）再复跑其他 E2E。

覆盖场景：
  A 个人中心（改资料/邮箱 21010/头像上传+公开访问/改手机号/注销）
  B 验证码与找回密码（EMAIL/SMS 通道、验证码复用 20009、60s 冷却 20010、20008、10002）
  C 企业主页（logo 上传+公开访问、homepage 更新、公开主页校验、成员/未认证拒绝）
  D 警告与审计日志（PLATFORM_WARNING 站内信、warn ADMIN 20003、USER_WARN / ADMIN_OP / 非法 type 10002）
  E 通知偏好（5 类默认 enabled、PUT 校验、关闭 SYSTEM 后警告不写站内信、恢复后到达）
  F 预测与导出（HR/平台 forecast、overview / audit-logs CSV、受限角色 20003）
  H 流式问答（SSE text/event-stream、delta≥2、done + [DONE]、非流式回归）
  I 渠道分发（PING/PUBLISH/OFFLINE 签名校验、事件列表、回传签名 20003/40016、不返回 secret、删除）
  J 录音回放（面试链路 → TTS WAV → transcribe → recordings / recording、权限 20003、10002 / 40051）
  K 向量召回（embed / recommend / NONE / city 过滤 / remove、reindex 后 seeker 推荐 VECTOR_MATCH）
  L 中枢配额快照（GET /api/hub/admin/quota）
  G 网关限流（最后执行：连续错误密码登录 → 429/60002）

运行：ai-service/.venv/Scripts/python.exe scripts/e2e/e2e_m8.py
"""
import base64
import datetime
import hashlib
import hmac
import json
import os
import re
import sys
import tempfile
import time
import traceback
import urllib.parse

import httpx

GW = "http://127.0.0.1:18080"
SINK_HTTP = "http://127.0.0.1:18081"
SINK_FILE = os.path.join(os.environ.get("TEMP") or tempfile.gettempdir(), "zpy_m8_sink.jsonl")
AI_DIRECT = "http://127.0.0.1:8200"
INTERNAL_TOKEN = "zpy-internal-dev-token"
SUPER_PHONE = "13800000000"
SUPER_PWD = "Admin@123456"
# 渠道签名密钥（固定值，8-64 位）；E2E 用它计算 HMAC-SHA256 对比 X-Zpy-Signature
CHANNEL_SECRET = "zpy-m8-e2e-channel-secret-2026"
TZ8 = datetime.timezone(datetime.timedelta(hours=8))

client = httpx.Client(timeout=180.0)
RESULTS = []
# 记录 G 场景之前出现的 429（用于断言正常请求未被限流误拦）
EARLY_429 = []

# 1x1 合法 PNG（与 e2e_m7 相同）
PNG = base64.b64decode(
    "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mP8z8BQDwAEhQGAhKmMIQAAAABJRU5ErkJggg==")
# 极小合法 WAV（44 字节 RIFF 头 + 空 data；TTS 不可用时的回退素材）
WAV_BYTES = (b"RIFF$\x00\x00\x00WAVEfmt \x10\x00\x00\x00\x01\x00\x01\x00\x80>\x00\x00\x00}\x00\x00\x02\x00\x10\x00"
             b"data\x00\x00\x00\x00")

# 认证敏感路径（网关 auth 限流 30 次/60s）：脚本内做 25 次/滚动 60s 自限，保证场景 G 之前不提前 429
AUTH_PATHS = ("/api/user/auth/login", "/api/user/auth/register",
              "/api/user/auth/code", "/api/user/auth/password/reset")
_AUTH_CALL_TIMES = []
AUTH_THROTTLE_ENABLED = True

TS = ""
BASE7 = 0


# ---------------------------------------------------------------------------
# 基础工具
# ---------------------------------------------------------------------------

def record(name, okv, info=""):
    RESULTS.append((name, bool(okv), info))
    print(("[PASS] " if okv else "[FAIL] ") + name + (" | " + str(info) if info else ""), flush=True)


rec = record


def _throttle_auth(path, base):
    if not AUTH_THROTTLE_ENABLED or base != GW:
        return
    if not any(path.startswith(p) for p in AUTH_PATHS):
        return
    now = time.time()
    _AUTH_CALL_TIMES[:] = [t for t in _AUTH_CALL_TIMES if now - t < 60.0]
    if len(_AUTH_CALL_TIMES) >= 25:
        wait = 60.0 - (now - _AUTH_CALL_TIMES[0]) + 0.5
        if wait > 0:
            print("  [throttle] 等待 %.1fs 避免提前触发网关 auth 限流（保证 G 之前正常请求不 429）" % wait, flush=True)
            time.sleep(wait)
        now = time.time()
        _AUTH_CALL_TIMES[:] = [t for t in _AUTH_CALL_TIMES if now - t < 60.0]
    _AUTH_CALL_TIMES.append(now)


def call(method, path, token=None, body=None, headers=None, base=GW, files=None, raw=False, content=None):
    h = dict(headers or {})
    if token:
        h["Authorization"] = "Bearer " + token
    _throttle_auth(path, base)
    kwargs = {"headers": h}
    if files is not None:
        kwargs["files"] = files
    elif content is not None:
        kwargs["content"] = content
    elif body is not None:
        kwargs["json"] = body
    r = client.request(method, base + path, **kwargs)
    if r.status_code == 429:
        EARLY_429.append("%s %s" % (method, path))
    if raw:
        return r
    try:
        return r.json()
    except Exception:
        return {"code": -1, "message": "non-json http=%s body=%s" % (r.status_code, r.text[:200]), "data": None}


def ai_internal(method, path, body=None, headers=None):
    """直连 AI 服务内部接口（携带 X-Internal-Token；业务服务 job/resume 即如此调用）。"""
    h = {"X-Internal-Token": INTERNAL_TOKEN, "Content-Type": "application/json"}
    if headers:
        h.update(headers)
    r = client.request(method, AI_DIRECT + path, json=body, headers=h)
    try:
        return r.json()
    except Exception:
        return {"code": -1, "message": "non-json status=%s" % r.status_code, "http": r.status_code}


def ok(resp, name):
    if not isinstance(resp, dict) or resp.get("code") != 0:
        raise AssertionError("%s 失败: code=%s message=%s" % (
            name, resp.get("code") if isinstance(resp, dict) else resp,
            resp.get("message") if isinstance(resp, dict) else ""))
    return resp.get("data")


def expect_code(resp, code, name):
    """抛异常型断言：期望 resp.code == code，不满足直接中断（用于流程关键前置）。"""
    actual = resp.get("code") if isinstance(resp, dict) else None
    msg = resp.get("message") if isinstance(resp, dict) else resp
    if actual != code:
        raise AssertionError("%s 期望 code=%s 实际 code=%s message=%s" % (name, code, actual, msg))
    return resp


def check_code(name, resp, code, contains=None):
    """记录型断言：不抛异常，期望 resp.code == code（可选校验 message 包含片段）。"""
    actual = resp.get("code") if isinstance(resp, dict) else None
    msg = str(resp.get("message") or "") if isinstance(resp, dict) else ""
    okv = actual == code and (contains is None or contains in msg)
    record(name, okv, "期望 code=%s 实际 code=%s message=%s" % (code, actual, msg))
    return okv


def poll(fn, timeout, interval, desc):
    start = time.time()
    last = None
    while time.time() - start < timeout:
        last = fn()
        if last:
            return last
        time.sleep(interval)
    raise AssertionError("轮询超时(%ss): %s" % (timeout, desc))


def mk_phone(prefix, idx):
    """11 位手机号：3 位前缀 + (ts7 + idx) 补足 8 位，全部测试数据带 ts 后缀避免冲突。"""
    return prefix + str((BASE7 + idx) % 100000000).zfill(8)


def mk_email(tag):
    return TS + "." + tag + "@example.com"


# ---------------------------------------------------------------------------
# sink（%TEMP%/zpy_m8_sink.jsonl）读取与等待
# ---------------------------------------------------------------------------

def sink_messages(kind=None):
    """读取 sink JSONL，按 type（EMAIL / SMS / CHANNEL）过滤；文件不存在返回 []。"""
    if not os.path.exists(SINK_FILE):
        return []
    out = []
    try:
        with open(SINK_FILE, "r", encoding="utf-8", errors="replace") as f:
            for line in f:
                line = line.strip()
                if not line:
                    continue
                try:
                    item = json.loads(line)
                except ValueError:
                    continue
                if kind and item.get("type") != kind:
                    continue
                out.append(item)
    except OSError:
        return []
    return out


def wait_sink(kind, pred, timeout=20.0, interval=0.3):
    """轮询 sink JSONL 直到出现满足 pred 的记录；超时返回 None（由调用方 rec 判失败）。"""
    deadline = time.time() + timeout
    while True:
        for m in sink_messages(kind):
            try:
                if pred(m):
                    return m
            except Exception:
                continue
        if time.time() >= deadline:
            return None
        time.sleep(interval)


_CODE_RE = re.compile(r"(?<!\d)(\d{6})(?!\d)")


def extract_code(raw):
    """从 EMAIL raw 中提取 6 位验证码（兼容 7bit / quoted-printable / base64 传输编码）。"""
    if not raw:
        return None
    text = str(raw).replace("\r\n", "\n")
    head, sep, body = text.partition("\n\n")
    if not sep:
        head, body = "", text
    encs = re.findall(r"(?im)^content-transfer-encoding:\s*([a-z0-9\-]+)", text)
    enc = encs[0].lower() if encs else ""
    candidates = []
    decoded_body = None
    if "base64" in enc:
        try:
            cleaned = re.sub(r"[^A-Za-z0-9+/=]", "", body)
            decoded_body = base64.b64decode(cleaned + "=" * (-len(cleaned) % 4)).decode("utf-8", "replace")
        except Exception:
            decoded_body = None
    elif "quoted-printable" in enc:
        try:
            import quopri
            decoded_body = quopri.decodestring(body.encode("latin-1", "replace")).decode("utf-8", "replace")
        except Exception:
            decoded_body = None
    if decoded_body is not None:
        candidates.append(decoded_body)
    candidates.append(body)
    candidates.append(text)
    for c in candidates:
        m = _CODE_RE.search(c)
        if m:
            return m.group(1)
    # 兜底：未声明编码但正文实际是 base64
    try:
        cleaned = re.sub(r"[^A-Za-z0-9+/=]", "", body)
        dec = base64.b64decode(cleaned + "=" * (-len(cleaned) % 4)).decode("utf-8", "replace")
        m = _CODE_RE.search(dec)
        if m:
            return m.group(1)
    except Exception:
        pass
    return None


def sms_body(m):
    b = (m or {}).get("body")
    if isinstance(b, dict):
        return b
    if isinstance(b, str):
        try:
            return json.loads(b)
        except ValueError:
            return {}
    return {}


# ---------------------------------------------------------------------------
# 渠道（CHANNEL）记录辅助
# ---------------------------------------------------------------------------

def parse_channel_body(m):
    try:
        return json.loads((m or {}).get("body") or "")
    except Exception:
        return None


def channel_event(m):
    b = parse_channel_body(m)
    return ((m or {}).get("headers") or {}).get("x-zpy-event") or (b or {}).get("event")


def channel_job_id(m):
    b = parse_channel_body(m) or {}
    job = b.get("job") or {}
    return job.get("id") if isinstance(job, dict) else None


def verify_channel_sig(m, secret):
    """HMAC-SHA256(secret, rawBody) 与 X-Zpy-Signature（sha256=<hex>）常量时间比较。"""
    headers = (m or {}).get("headers") or {}
    sig = str(headers.get("x-zpy-signature") or "")
    raw = (m or {}).get("body") or ""
    expect_sig = "sha256=" + hmac.new(secret.encode("utf-8"), raw.encode("utf-8"), hashlib.sha256).hexdigest()
    return hmac.compare_digest(sig, expect_sig), expect_sig, sig


def signed_callback(channel_id, payload, secret):
    raw = json.dumps(payload, ensure_ascii=False, separators=(",", ":")).encode("utf-8")
    sig = "sha256=" + hmac.new(secret.encode("utf-8"), raw, hashlib.sha256).hexdigest()
    return call("POST", "/api/job/channels/%s/callback" % channel_id,
                headers={"Content-Type": "application/json", "X-Zpy-Signature": sig},
                content=raw)


# ===========================================================================
# A 个人中心（ACC-04 / ACC-05）
# ===========================================================================

def section_a(state):
    ts = state["ts"]
    pwd = "Zpy@123456"
    pA = state["pA"]
    reg = ok(call("POST", "/api/user/auth/register",
                  body={"phone": pA, "password": pwd, "role": "SEEKER", "nickname": "M8求职者A" + ts}), "A 注册 seeker A")
    SA = reg["token"]
    uidA = reg["user"]["id"]
    state["SA"] = SA
    state["uidA"] = uidA
    me0 = ok(call("GET", "/api/user/me", SA), "A GET /me")
    record("A1 注册 seeker → GET /api/user/me 返回本人资料（email 初始 null、无 passwordHash）",
           me0.get("id") == uidA and me0.get("phone") == pA and me0.get("role") == "SEEKER"
           and me0.get("email") is None and "passwordhash" not in json.dumps(me0, ensure_ascii=False).lower(),
           "uid=%s phone=%s email=%s" % (uidA, me0.get("phone"), me0.get("email")))

    # A2 PUT /me：昵称 + 邮箱（去空白 / 小写 / 空串清空 / 仅传 email 不覆盖昵称）
    emA = mk_email("a")
    up = ok(call("PUT", "/api/user/me", SA, {"nickname": "M8昵称" + ts, "email": "  " + ts.upper() + ".A@Example.com  "}),
            "A PUT /me 改昵称+邮箱")
    record("A2 PUT /api/user/me 更新昵称+邮箱（邮箱去空白、转小写）",
           up.get("nickname") == "M8昵称" + ts and up.get("email") == emA and up.get("phone") == pA,
           "nickname=%s email=%s" % (up.get("nickname"), up.get("email")))
    check_code("A2a PUT /me 非法邮箱格式 → 10002",
               call("PUT", "/api/user/me", SA, {"email": "not-an-email"}), 10002)
    cleared = ok(call("PUT", "/api/user/me", SA, {"email": ""}), "A PUT /me 清空邮箱")
    record("A2b PUT /me email 空串 → 清空为 null（昵称保持不变）",
           cleared.get("email") is None and cleared.get("nickname") == "M8昵称" + ts,
           "email=%s nickname=%s" % (cleared.get("email"), cleared.get("nickname")))
    restored = ok(call("PUT", "/api/user/me", SA, {"email": emA}), "A PUT /me 恢复邮箱")
    record("A2c PUT /me 仅传 email → 覆盖邮箱且不覆盖昵称",
           restored.get("email") == emA and restored.get("nickname") == "M8昵称" + ts,
           "email=%s nickname=%s" % (restored.get("email"), restored.get("nickname")))
    me1 = ok(call("GET", "/api/user/me", SA), "A GET /me 回读")
    record("A2d GET /me 回读昵称与邮箱一致",
           me1.get("nickname") == "M8昵称" + ts and me1.get("email") == emA and me1.get("phone") == pA,
           "nickname=%s email=%s" % (me1.get("nickname"), me1.get("email")))

    # A3 头像上传 + 公开访问
    av = ok(call("POST", "/api/user/me/avatar", SA, files={"file": ("avatar.png", PNG, "image/png")}), "A 上传头像")
    avatar_url = av.get("avatarUrl") or ""
    prefix = "/api/user/files/public/user/avatar/%s/" % uidA
    record("A3 POST /api/user/me/avatar 小 PNG → avatarUrl 以 /api/user/files/public/user/avatar/{uid}/ 开头且 .png",
           avatar_url.startswith(prefix) and avatar_url.endswith(".png")
           and av.get("nickname") == "M8昵称" + ts and av.get("email") == emA,
           "avatarUrl=%s" % avatar_url)
    r_av = call("GET", avatar_url, raw=True)
    record("A3a 公开 GET 头像（无 token）→ 200 image/png 字节与上传一致 + Cache-Control max-age=86400",
           r_av.status_code == 200 and r_av.headers.get("content-type", "").startswith("image/png")
           and r_av.content == PNG and "max-age=86400" in (r_av.headers.get("cache-control") or ""),
           "http=%s ct=%s bytes=%s cc=%s" % (r_av.status_code, r_av.headers.get("content-type"),
                                             len(r_av.content), r_av.headers.get("cache-control")))
    check_code("A3b 头像上传非法类型（txt）→ 60001",
               call("POST", "/api/user/me/avatar", SA, files={"file": ("a.txt", b"hello", "text/plain")}), 60001)
    check_code("A3c 公开文件非 user/avatar/ 前缀 → 10002",
               call("GET", "/api/user/files/public/user/other/evil.png"), 10002)

    # A4 改手机号
    pA2 = state["pA2"]
    check_code("A4 PUT /api/user/me/phone 密码错误 → 20004",
               call("PUT", "/api/user/me/phone", SA, {"newPhone": pA2, "password": "Wrong@123456"}), 20004)
    res = ok(call("PUT", "/api/user/me/phone", SA, {"newPhone": pA2, "password": pwd}), "A PUT /me/phone")
    record("A4a 改手机号成功（密码正确）→ 返回新手机号且其余字段不变",
           res.get("phone") == pA2 and res.get("nickname") == "M8昵称" + ts and res.get("id") == uidA,
           "phone=%s" % res.get("phone"))
    check_code("A4b 改手机号与当前相同 → 10002",
               call("PUT", "/api/user/me/phone", SA, {"newPhone": pA2, "password": pwd}), 10002)
    check_code("A4c 改手机号格式非法 → 10002",
               call("PUT", "/api/user/me/phone", SA, {"newPhone": "12345", "password": pwd}), 10002)
    check_code("A4d 旧手机号登录 → 20004",
               call("POST", "/api/user/auth/login", body={"phone": pA, "password": pwd}), 20004)
    lg = ok(call("POST", "/api/user/auth/login", body={"phone": pA2, "password": pwd}), "A 新手机号登录")
    record("A4e 新手机号登录成功（token 有效、uid 不变）",
           bool(lg.get("token")) and lg["user"]["id"] == uidA and lg["user"]["phone"] == pA2,
           "uid=%s phone=%s" % (lg["user"]["id"], lg["user"]["phone"]))

    # A5 邮箱重复 21010（另一账号绑定已被占用邮箱，大小写不敏感）
    regB = ok(call("POST", "/api/user/auth/register",
                   body={"phone": state["pB"], "password": pwd, "role": "SEEKER", "nickname": "M8求职者B" + ts}),
              "A 注册 seeker B")
    state["SB"] = regB["token"]
    state["uidB"] = regB["user"]["id"]
    check_code("A5 另一账号绑定已被占用邮箱（大写形式）→ 21010",
               call("PUT", "/api/user/me", state["SB"], {"email": emA.upper()}), 21010)

    # A6 注销小号
    pC = state["pC"]
    regC = ok(call("POST", "/api/user/auth/register",
                   body={"phone": pC, "password": pwd, "role": "SEEKER", "nickname": "M8注销小号" + ts}),
              "A 注册注销测试小号 C")
    SC = regC["token"]
    check_code("A6 POST /api/user/me/deactivate 密码错误 → 20004",
               call("POST", "/api/user/me/deactivate", SC, {"password": "Wrong@123456"}), 20004)
    d = call("POST", "/api/user/me/deactivate", SC, {"password": pwd})
    record("A6a 注销成功（code 0 且 data=null）",
           isinstance(d, dict) and d.get("code") == 0 and d.get("data") is None,
           "code=%s data=%s" % (d.get("code"), d.get("data")))
    check_code("A6b 注销后旧手机号登录 → 20004",
               call("POST", "/api/user/auth/login", body={"phone": pC, "password": pwd}), 20004)
    check_code("A6c 注销后旧 token 调 /api/user/me → 20005",
               call("GET", "/api/user/me", SC), 20005)
    # 注销后旧 token 写操作同样被拒（20005）
    check_code("A6d 注销后旧 token 调 PUT /api/user/me → 20005",
               call("PUT", "/api/user/me", SC, {"nickname": "x"}), 20005)


# ===========================================================================
# B 验证码与找回密码（ACC-02 / ACC-06）
# ===========================================================================

def section_b(state):
    ts = state["ts"]
    pwd = "Zpy@123456"

    # ---- 邮箱通道找回密码 ----
    pMail = state["pMail"]
    reg = ok(call("POST", "/api/user/auth/register",
                  body={"phone": pMail, "password": pwd, "role": "SEEKER", "nickname": "M8邮箱用户" + ts}),
             "B 注册邮箱找回账号")
    SM = reg["token"]
    uidM = reg["user"]["id"]
    em1 = mk_email("e1")
    ok(call("PUT", "/api/user/me", SM, {"email": em1}), "B 绑定邮箱 em1")
    sc = call("POST", "/api/user/auth/code", body={"scene": "RESET_PASSWORD", "account": em1})
    sd = ok(sc, "B 邮箱发送验证码")
    record("B1 POST /api/user/auth/code {RESET_PASSWORD, 邮箱} → channel=EMAIL / expiresInSeconds=600 / cooldownSeconds=60",
           sd.get("channel") == "EMAIL" and sd.get("expiresInSeconds") == 600 and sd.get("cooldownSeconds") == 60,
           "resp=%s" % sd)
    mail = wait_sink("EMAIL", lambda m: em1.lower() in str(m.get("to") or "").lower(), timeout=15)
    code1 = extract_code((mail or {}).get("raw") or "") if mail else None
    record("B2 sink 收到 EMAIL（SMTP 1025）且 raw 可提取 6 位验证码",
           bool(mail and code1),
           "to=%s code=%s rawLen=%s" % ((mail or {}).get("to"), code1, len((mail or {}).get("raw") or "")))
    if not code1:
        raise AssertionError("未能从 EMAIL sink 提取验证码（检查 user-service MAIL_HOST/MAIL_PORT 与 sink 是否启动）")
    wrong = "000000" if code1 != "000000" else "111111"
    expect_code(call("POST", "/api/user/auth/password/reset",
                     body={"account": em1, "code": wrong, "newPassword": "NewPass@123"}), 20009, "B3 错误验证码 reset")
    record("B3 错误验证码 reset → 20009", True, "wrongCode=%s" % wrong)
    rr = call("POST", "/api/user/auth/password/reset", body={"account": em1, "code": code1, "newPassword": "NewPass@123"})
    record("B4 正确邮箱验证码 reset 成功（code 0 且 data=null）",
           isinstance(rr, dict) and rr.get("code") == 0 and rr.get("data") is None,
           "code=%s message=%s" % (rr.get("code"), rr.get("message")))
    check_code("B5 旧密码登录 → 20004",
               call("POST", "/api/user/auth/login", body={"phone": pMail, "password": pwd}), 20004)
    lg = ok(call("POST", "/api/user/auth/login", body={"phone": pMail, "password": "NewPass@123"}), "B 新密码登录")
    record("B5a 新密码登录成功（uid 一致）", bool(lg.get("token")) and lg["user"]["id"] == uidM,
           "uid=%s" % lg["user"]["id"])
    check_code("B6 验证码复用（再次 reset 同一 code，account 大写归一）→ 20009",
               call("POST", "/api/user/auth/password/reset",
                    body={"account": em1.upper(), "code": code1, "newPassword": "Another@123"}), 20009)

    # ---- 60s 冷却 20010（第二个账号立即重发触发）----
    reg2 = ok(call("POST", "/api/user/auth/register",
                   body={"phone": state["pMail2"], "password": pwd, "role": "SEEKER", "nickname": "M8冷却账号" + ts}),
              "B 注册冷却测试账号")
    em2 = mk_email("e2")
    ok(call("PUT", "/api/user/me", reg2["token"], {"email": em2}), "B 绑定邮箱 em2")
    c1 = ok(call("POST", "/api/user/auth/code", body={"scene": "RESET_PASSWORD", "account": em2}), "B 账号2 首次发码")
    record("B7 账号2 首次发码 → channel=EMAIL", c1.get("channel") == "EMAIL", "resp=%s" % c1)
    check_code("B7a 账号2 60s 内立即重发 → 20010",
               call("POST", "/api/user/auth/code", body={"scene": "RESET_PASSWORD", "account": em2}), 20010)
    mail2 = wait_sink("EMAIL", lambda m: em2.lower() in str(m.get("to") or "").lower(), timeout=15)
    record("B7b 账号2 EMAIL 到达 sink 且可提取验证码",
           bool(mail2 and extract_code(mail2.get("raw") or "")),
           "to=%s" % ((mail2 or {}).get("to"),))

    # ---- 手机号走 SMS 通道 ----
    pSms = state["pSms"]
    regSms = ok(call("POST", "/api/user/auth/register",
                     body={"phone": pSms, "password": pwd, "role": "SEEKER", "nickname": "M8短信用户" + ts}),
                "B 注册短信用户")
    cs = ok(call("POST", "/api/user/auth/code", body={"scene": "RESET_PASSWORD", "account": pSms}), "B 手机号发码")
    record("B8 手机号 RESET_PASSWORD 发码 → channel=SMS（expiresInSeconds=600 / cooldownSeconds=60）",
           cs.get("channel") == "SMS" and cs.get("expiresInSeconds") == 600 and cs.get("cooldownSeconds") == 60,
           "resp=%s" % cs)
    sms = wait_sink("SMS", lambda m: sms_body(m).get("type") == "CODE"
                    and sms_body(m).get("phone") == pSms and sms_body(m).get("scene") == "RESET_PASSWORD", timeout=15)
    code_sms = str(sms_body(sms).get("code") or "")
    record("B9 sink 收到 SMS（POST /sms）且 body={type:CODE, phone, code(6位), scene:RESET_PASSWORD}",
           bool(sms and re.fullmatch(r"\d{6}", code_sms)),
           "auth=%s body=%s" % ((sms or {}).get("auth"), (sms or {}).get("body")))
    if not re.fullmatch(r"\d{6}", code_sms):
        raise AssertionError("未能从 SMS sink 取得 6 位验证码（检查 user-service SMS_WEBHOOK_URL 与 sink 是否启动）")
    rs = call("POST", "/api/user/auth/password/reset",
              body={"account": pSms, "code": code_sms, "newPassword": "SmsPass@123"})
    record("B10 SMS 验证码 reset 成功（code 0 且 data=null）",
           isinstance(rs, dict) and rs.get("code") == 0 and rs.get("data") is None,
           "code=%s message=%s" % (rs.get("code"), rs.get("message")))
    lgs = ok(call("POST", "/api/user/auth/login", body={"phone": pSms, "password": "SmsPass@123"}), "B SMS reset 后新密码登录")
    record("B10a SMS reset 后新密码登录成功", bool(lgs.get("token")) and lgs["user"]["id"] == regSms["user"]["id"],
           "uid=%s" % lgs["user"]["id"])

    # ---- 不存在账号 / 非法 scene / REGISTER 场景 / register-require-code=false 回归 ----
    check_code("B11 不存在邮箱账号发码（RESET_PASSWORD）→ 20008",
               call("POST", "/api/user/auth/code",
                    body={"scene": "RESET_PASSWORD", "account": "nobody.%s@example.com" % ts}), 20008)
    check_code("B12 非法 scene → 10002",
               call("POST", "/api/user/auth/code", body={"scene": "BOGUS", "account": state["pA2"]}), 10002)
    pReg2 = state["pReg2"]
    cr = ok(call("POST", "/api/user/auth/code", body={"scene": "REGISTER", "account": pReg2}), "B REGISTER 场景发码")
    record("B13 REGISTER 场景未注册手机号 → channel=SMS", cr.get("channel") == "SMS", "resp=%s" % cr)
    sms2 = wait_sink("SMS", lambda m: sms_body(m).get("type") == "CODE"
                     and sms_body(m).get("phone") == pReg2 and sms_body(m).get("scene") == "REGISTER", timeout=15)
    record("B14 sink 收到 REGISTER 场景 SMS 验证码（scene=REGISTER）",
           bool(sms2 and re.fullmatch(r"\d{6}", str(sms_body(sms2).get("code") or ""))),
           "body=%s" % ((sms2 or {}).get("body"),))
    reg_no_code = call("POST", "/api/user/auth/register",
                       body={"phone": state["pReg"], "password": "Reg@123456", "role": "SEEKER",
                             "nickname": "M8免验证码注册" + ts})
    reg_data = reg_no_code.get("data") if isinstance(reg_no_code, dict) else None
    record("B15 register-require-code 默认 false：注册无需验证码（未带 code）成功",
           isinstance(reg_no_code, dict) and reg_no_code.get("code") == 0
           and isinstance(reg_data, dict) and bool(reg_data.get("token")),
           "code=%s uid=%s" % (reg_no_code.get("code"), ((reg_data or {}).get("user") or {}).get("id")))
    check_code("B16 REGISTER 场景已注册手机号 → 20006",
               call("POST", "/api/user/auth/code", body={"scene": "REGISTER", "account": state["pReg"]}), 20006)

    # ---- 验证码错误 5 次后失效（尝试次数需独立事务提交，不能随 reset 事务回滚）----
    pBrute = state["pBrute"]
    regB = ok(call("POST", "/api/user/auth/register",
                   body={"phone": pBrute, "password": pwd, "role": "SEEKER", "nickname": "M8验证码次数" + ts}),
              "B 注册验证码次数账号")
    em3 = mk_email("e3")
    ok(call("PUT", "/api/user/me", regB["token"], {"email": em3}), "B 绑定邮箱 em3")
    ok(call("POST", "/api/user/auth/code", body={"scene": "RESET_PASSWORD", "account": em3}), "B 账号3 发码")
    mail3 = wait_sink("EMAIL", lambda m: em3.lower() in str(m.get("to") or "").lower(), timeout=15)
    code3 = extract_code((mail3 or {}).get("raw") or "") if mail3 else None
    if not code3:
        raise AssertionError("未能从 EMAIL sink 提取账号3 验证码")
    wrong3 = "000000" if code3 != "000000" else "111111"
    wrong_codes = []
    for _ in range(5):
        r_ = call("POST", "/api/user/auth/password/reset",
                  body={"account": em3, "code": wrong3, "newPassword": "Brute@12345"})
        wrong_codes.append(r_.get("code") if isinstance(r_, dict) else r_)
    record("B17 连续 5 次错误验证码 → 均 20009", wrong_codes == [20009] * 5, "codes=%s" % wrong_codes)
    exhausted = call("POST", "/api/user/auth/password/reset",
                     body={"account": em3, "code": code3, "newPassword": "Brute@12345"})
    check_code("B18 错 5 次后即使正确验证码也失效 → 20009（尝试计数已持久化）", exhausted, 20009)
    print("[SKIP] B19 邮件/短信未配置断言（21008 / 21009）：当前环境已配置通道（sink 已收到 EMAIL/SMS），按契约跳过。",
          flush=True)


# ===========================================================================
# C 企业主页（HR-ENT-04）
# ===========================================================================

def section_c(state):
    ts = state["ts"]
    AT = state["AT"]
    pwd = "Passw0rd!23"
    pHr = state["pHr"]
    hr = ok(call("POST", "/api/user/auth/register",
                 body={"phone": pHr, "password": pwd, "role": "HR", "nickname": "M8HR" + ts}), "C 注册 HR")
    HT = hr["token"]
    state["HT"] = HT
    state["uidHr"] = hr["user"]["id"]
    cname = "M8主页验收科技有限公司-" + ts
    co = {"name": cname, "creditCode": "91310000M8T" + ts, "industry": "互联网", "scale": "100-499人",
          "city": "上海", "address": "上海市浦东新区张江路 8 号", "description": "M8 E2E 验收企业"}
    draft = ok(call("PUT", "/api/company/companies/mine", HT, co), "C PUT 企业资料（DRAFT）")
    cid = draft["id"]
    state["cid"] = cid
    check_code("C1 未认证 HR（DRAFT）PUT homepage → 30005",
               call("PUT", "/api/company/companies/mine/homepage", HT, {"description": "未认证不可改"}), 30005)
    up = ok(call("POST", "/api/company/files", HT, files={"file": ("lic.png", PNG, "image/png")}), "C 上传资质 PNG")
    co["qualFiles"] = [{"fileKey": up["fileKey"], "fileName": up["fileName"]}]
    ok(call("PUT", "/api/company/companies/mine", HT, co), "C PUT 企业资质")
    comp = ok(call("POST", "/api/company/companies/mine/submit", HT), "C 企业提交认证")
    record("C2 HR 注册 → 企业入驻（PUT mine / 上传 PNG / 提交）→ REVIEWING",
           comp.get("certStatus") == "REVIEWING" and comp.get("id") == cid,
           "companyId=%s certStatus=%s" % (cid, comp.get("certStatus")))
    ok(call("POST", "/api/company/admin/audits/%s/approve" % cid, AT), "C admin 审核通过")
    mine = ok(call("GET", "/api/company/companies/mine", HT), "C GET 企业 mine")
    record("C3 admin 审核通过 → certStatus=APPROVED",
           mine.get("id") == cid and mine.get("certStatus") == "APPROVED",
           "companyId=%s certStatus=%s" % (mine.get("id"), mine.get("certStatus")))

    # Logo 上传 + 公开访问
    logo = ok(call("POST", "/api/company/files/logo", HT, files={"file": ("logo.png", PNG, "image/png")}),
              "C 上传企业 Logo")
    logo_url = logo.get("logoUrl") or ""
    record("C4 POST /api/company/files/logo → logoUrl=/api/company/files/public/company/logo/*.png",
           logo_url.startswith("/api/company/files/public/company/logo/") and logo_url.endswith(".png"),
           "logoUrl=%s" % logo_url)
    r_logo = call("GET", logo_url, raw=True)
    record("C4a 公开 GET 企业 Logo（无 token）→ 200 image/png 字节一致 + Cache-Control max-age=86400",
           r_logo.status_code == 200 and r_logo.headers.get("content-type", "").startswith("image/png")
           and r_logo.content == PNG and "max-age=86400" in (r_logo.headers.get("cache-control") or ""),
           "http=%s ct=%s bytes=%s cc=%s" % (r_logo.status_code, r_logo.headers.get("content-type"),
                                             len(r_logo.content), r_logo.headers.get("cache-control")))
    check_code("C4b Logo 上传非法类型（txt）→ 60001",
               call("POST", "/api/company/files/logo", HT, files={"file": ("x.txt", b"x", "text/plain")}), 60001)
    check_code("C4c 公开文件非 company/logo/ 前缀 → 10002",
               call("GET", "/api/company/files/public/company/other/x.png"), 10002)

    # homepage 更新 + 公开主页字段校验
    hp = {"description": "M8 企业主页简介 %s：专注企业级云原生与 AI 招聘。" % ts, "logoUrl": logo_url,
          "address": "上海市浦东新区张江路 88 号 M8", "scale": "500-999人", "industry": "人工智能", "city": "北京"}
    upd = ok(call("PUT", "/api/company/companies/mine/homepage", HT, hp), "C PUT homepage")
    record("C5 PUT /companies/mine/homepage 返回更新后的 description/logoUrl/address/scale/industry/city（name 不变）",
           all(upd.get(k) == hp[k] for k in ("description", "logoUrl", "address", "scale", "industry", "city"))
           and upd.get("name") == cname,
           "industry=%s scale=%s city=%s address=%s descLen=%s" % (
               upd.get("industry"), upd.get("scale"), upd.get("city"), upd.get("address"),
               len(upd.get("description") or "")))
    pub = ok(call("GET", "/api/company/companies/%s" % cid), "C 公开 GET 公司主页")
    record("C6 公开 GET /api/company/companies/{id} 字段一致（description/logoUrl/address/scale/industry/city + name）",
           all(pub.get(k) == hp[k] for k in ("description", "logoUrl", "address", "scale", "industry", "city"))
           and pub.get("name") == cname and pub.get("id") == cid,
           "public=%s" % {k: pub.get(k) for k in ("name", "industry", "scale", "city", "address", "logoUrl")})
    check_code("C7 homepage description 超 2000 字 → 10002",
               call("PUT", "/api/company/companies/mine/homepage", HT, {"description": "长" * 2001}), 10002)
    upd2 = ok(call("PUT", "/api/company/companies/mine/homepage", HT, {"city": "上海"}), "C PUT homepage 仅更新 city")
    record("C8 homepage 仅传 city → 覆盖 city，其余字段保持原值（description/logoUrl/industry 不变）",
           upd2.get("city") == "上海" and upd2.get("description") == hp["description"]
           and upd2.get("logoUrl") == logo_url and upd2.get("industry") == "人工智能"
           and upd2.get("address") == hp["address"],
           "city=%s industry=%s address=%s" % (upd2.get("city"), upd2.get("industry"), upd2.get("address")))

    # 同企业成员（MEMBER，非 owner）调 homepage → 20003
    pMember = state["pMember"]
    mem = ok(call("POST", "/api/user/auth/register",
                  body={"phone": pMember, "password": pwd, "role": "HR", "nickname": "M8成员HR" + ts}), "C 注册成员 HR")
    MT = mem["token"]
    uidMem = mem["user"]["id"]
    state["uidMem"] = uidMem
    inv_m = ok(call("POST", "/api/company/members", HT, {"phone": pMember}), "C 邀请成员")
    state["member_invited"] = True
    record("C9 邀请 HR 为企业成员（MEMBER）", inv_m.get("userId") == uidMem,
           "memberUserId=%s" % inv_m.get("userId"))
    check_code("C9a 同企业成员（MEMBER）PUT homepage → 20003",
               call("PUT", "/api/company/companies/mine/homepage", MT, {"description": "成员不可改"}), 20003)
    mine_m = ok(call("GET", "/api/company/companies/mine", MT), "C 成员 GET mine")
    record("C9b 成员 GET mine 返回同公司且 myRole=MEMBER",
           mine_m.get("id") == cid and mine_m.get("myRole") == "MEMBER",
           "companyId=%s myRole=%s" % (mine_m.get("id"), mine_m.get("myRole")))
    rm = call("DELETE", "/api/company/members/%s" % uidMem, HT)
    if isinstance(rm, dict) and rm.get("code") == 0:
        state["member_invited"] = False
    record("C9c 清理成员（移除成功）", isinstance(rm, dict) and rm.get("code") == 0,
           "code=%s message=%s" % (rm.get("code") if isinstance(rm, dict) else rm,
                                   rm.get("message") if isinstance(rm, dict) else ""))

    # 无企业归属的未认证 HR 调 homepage → 30003
    regD = ok(call("POST", "/api/user/auth/register",
                   body={"phone": state["pDraftHr"], "password": pwd, "role": "HR", "nickname": "M8未认证HR" + ts}),
              "C 注册未认证 HR")
    r_un = call("PUT", "/api/company/companies/mine/homepage", regD["token"], {"description": "无企业"})
    record("C10 未认证 HR（无企业归属）PUT homepage → 30003/30005",
           isinstance(r_un, dict) and r_un.get("code") in (30003, 30005),
           "code=%s message=%s" % (r_un.get("code") if isinstance(r_un, dict) else r_un,
                                   r_un.get("message") if isinstance(r_un, dict) else ""))


# ===========================================================================
# D 警告与日志（ADM-SYS-03 扩展）
# ===========================================================================

def section_d(state):
    ts = state["ts"]
    AT = state["AT"]
    uidA = state["uidA"]
    SA = state["SA"]

    reason = "M8警告测试：" + ts + " 发布违规内容"
    state["warn_reason"] = reason
    w = call("POST", "/api/user/admin/users/%s/warn" % uidA, AT, {"reason": reason})
    record("D1 admin POST /users/{id}/warn → code 0 且 data=null",
           isinstance(w, dict) and w.get("code") == 0 and w.get("data") is None,
           "code=%s message=%s" % (w.get("code") if isinstance(w, dict) else w,
                                   w.get("message") if isinstance(w, dict) else ""))

    def find_warn_notif():
        page = ok(call("GET", "/api/notify/notifications?page=1&pageSize=50", SA), "D 目标站内信")
        for n in (page.get("items") or []):
            if n.get("type") == "PLATFORM_WARNING" and reason in str(n.get("content") or ""):
                return n
        return None

    notif = poll(find_warn_notif, 25, 1, "目标收到 PLATFORM_WARNING 站内信")
    record("D2 目标用户收到 PLATFORM_WARNING 站内信（标题含「违规警告」、正文含原因）",
           notif.get("type") == "PLATFORM_WARNING" and "违规警告" in str(notif.get("title") or "")
           and reason in str(notif.get("content") or ""),
           "title=%s content=%s" % (notif.get("title"), str(notif.get("content") or "")[:70]))
    check_code("D3 admin 警告 ADMIN 账号（id=1）→ 20003",
               call("POST", "/api/user/admin/users/1/warn", AT, {"reason": "x"}), 20003)
    check_code("D3a warn 不存在用户 → 21001",
               call("POST", "/api/user/admin/users/999999999/warn", AT, {"reason": "x"}), 21001)
    check_code("D3b warn 空 reason（全空白）→ 10002",
               call("POST", "/api/user/admin/users/%s/warn" % uidA, AT, {"reason": "   "}), 10002)
    check_code("D3c SEEKER 调 warn → 20003",
               call("POST", "/api/user/admin/users/%s/warn" % uidA, SA, {"reason": "x"}), 20003)

    # 触发若干 M7 管理操作，用于 ADMIN_OP 审计（同时为 F 场景准备受限角色/管理员）
    role_code = "M8LIM_" + ts
    role = ok(call("POST", "/api/user/admin/roles", AT, {
        "code": role_code, "name": "M8受限角色" + ts, "description": "M8 E2E 仅 dashboard:view",
        "permissions": ["dashboard:view"]}), "D 创建受限角色")
    state["role_id"] = role["id"]
    adm_phone = state["pAdmin"]
    acc = ok(call("POST", "/api/user/admin/admins", AT, {
        "phone": adm_phone, "nickname": "M8受限管理员" + ts, "password": "Lim@123456", "roleId": role["id"]}),
        "D 创建受限管理员账号")
    state["admin_id"] = acc["id"]
    d_item = ok(call("POST", "/api/user/admin/system/dicts", AT, {"type": "city", "label": "M8测试城" + ts}), "D 新增字典项")
    state["dict_id"] = d_item["id"]
    ann = ok(call("POST", "/api/user/admin/system/announcements", AT, {
        "title": "M8公告" + ts, "content": "M8 E2E 审计用公告", "type": "NOTICE", "enabled": False, "sortOrder": 0}),
        "D 新建公告（未生效）")
    state["ann_ids"].append(ann["id"])
    sw_word = "M8审计敏感词" + ts
    sw = ok(call("POST", "/api/user/admin/system/sensitive-words", AT, {
        "word": sw_word, "category": "违禁词", "level": "LOW"}), "D 新增敏感词")
    state["sw_ids"].append(sw["id"])
    ok(call("PUT", "/api/user/admin/system/risk-config", AT, {"sensitiveEnabled": True, "blockOnHigh": False}),
       "D 更新风控配置（保持默认值）")
    record("D4 触发 M7 管理操作：创建角色 / 创建管理员 / 新增字典项 / 新建公告 / 新增敏感词 / 更新风控配置", True,
           "roleId=%s adminId=%s dictId=%s annId=%s swId=%s" % (role["id"], acc["id"], d_item["id"], ann["id"], sw["id"]))

    ul = ok(call("GET", "/api/analytics/admin/audit-logs?type=USER_WARN&page=1&pageSize=30", AT), "D audit-logs USER_WARN")
    uitems = ul.get("items") or []
    hit_w = next((x for x in uitems if x.get("logType") == "USER_WARN" and x.get("targetId") == uidA
                  and reason in str(x.get("detail") or "")), None)
    record("D5 audit-logs?type=USER_WARN 含本次警告（logType=USER_WARN / targetType=USER / summary=用户警告 / detail=原因 / actorId=super admin）",
           hit_w is not None and len(uitems) > 0 and all(x.get("logType") == "USER_WARN" for x in uitems)
           and hit_w.get("targetType") == "USER" and hit_w.get("summary") == "用户警告"
           and hit_w.get("actorId") == state["super_uid"],
           "found=%s item=%s" % (hit_w is not None, {
               k: hit_w.get(k) for k in ("id", "logType", "actorId", "targetType", "targetId", "summary", "detail")}
                                  if hit_w else None))

    al = ok(call("GET", "/api/analytics/admin/audit-logs?type=ADMIN_OP&page=1&pageSize=50", AT), "D audit-logs ADMIN_OP")
    aitems = al.get("items") or []
    summaries = [str(x.get("summary") or "") for x in aitems]
    need = ["角色权限：新建角色", "管理员账号：创建", "数据字典：新增", "公告管理：新建",
            "敏感词库：新增", "风控规则：更新配置"]
    missing = [s for s in need if not any(s in x for x in summaries)]
    record("D6 audit-logs?type=ADMIN_OP 含本轮 角色/管理员/字典/公告/敏感词/风控 摘要（logType=ADMIN_OP、targetType=SYSTEM）",
           len(aitems) > 0 and all(x.get("logType") == "ADMIN_OP" and x.get("targetType") == "SYSTEM" for x in aitems)
           and not missing,
           "total=%s missing=%s summaries=%s" % (al.get("total"), missing, summaries[:8]))
    check_code("D7 audit-logs 非法 type → 10002",
               call("GET", "/api/analytics/admin/audit-logs?type=BOGUS", AT), 10002)


# ===========================================================================
# E 通知偏好（NTF-06）
# ===========================================================================

def section_e(state):
    ts = state["ts"]
    AT = state["AT"]
    pwd = "Zpy@123456"
    pE = state["pE"]
    reg = ok(call("POST", "/api/user/auth/register",
                  body={"phone": pE, "password": pwd, "role": "SEEKER", "nickname": "M8偏好用户" + ts}),
             "E 注册偏好测试 seeker")
    SE = reg["token"]
    uidE = reg["user"]["id"]
    state["SE"] = SE
    state["uidE"] = uidE

    prefs = ok(call("GET", "/api/notify/preferences", SE), "E GET 通知偏好")
    cats = [p.get("category") for p in (prefs or [])]
    record("E1 GET /api/notify/preferences 返回 5 类（顺序固定 APPLICATION/OFFER/MESSAGE/COMPANY/SYSTEM）且默认 enabled=true",
           cats == ["APPLICATION", "OFFER", "MESSAGE", "COMPANY", "SYSTEM"]
           and all(p.get("enabled") is True and p.get("name") and p.get("description") for p in (prefs or [])),
           "cats=%s enabled=%s" % (cats, [p.get("enabled") for p in (prefs or [])]))
    check_code("E1a PUT preferences 非法 category → 10002",
               call("PUT", "/api/notify/preferences", SE, {"items": [{"category": "BOGUS", "enabled": False}]}), 10002)
    p1 = ok(call("PUT", "/api/notify/preferences", SE, {"items": [{"category": "APPLICATION", "enabled": False}]}),
            "E PUT 关闭 APPLICATION")
    record("E2 PUT 关闭 APPLICATION → 该分类 enabled=false、其余保持 true",
           any(p.get("category") == "APPLICATION" and p.get("enabled") is False for p in (p1 or []))
           and all(p.get("enabled") is True for p in (p1 or []) if p.get("category") != "APPLICATION"),
           "state=%s" % [(p.get("category"), p.get("enabled")) for p in (p1 or [])])
    p2 = ok(call("PUT", "/api/notify/preferences", SE, {
        "items": [{"category": "APPLICATION", "enabled": True}, {"category": "SYSTEM", "enabled": False}]}),
        "E 恢复 APPLICATION 并关闭 SYSTEM")
    record("E3 PUT 恢复 APPLICATION=true 且关闭 SYSTEM=false（保存生效）",
           any(p.get("category") == "SYSTEM" and p.get("enabled") is False for p in (p2 or []))
           and all(p.get("enabled") is True for p in (p2 or []) if p.get("category") != "SYSTEM"),
           "state=%s" % [(p.get("category"), p.get("enabled")) for p in (p2 or [])])

    # 关闭 SYSTEM：admin 警告（PLATFORM_WARNING 归 SYSTEM）→ 不应写站内信
    r1 = "M8偏好关闭-SYSTEM-" + ts + "-警告"
    ok(call("POST", "/api/user/admin/users/%s/warn" % uidE, AT, {"reason": r1}), "E 关闭偏好期间 warn")
    time.sleep(8)
    page1 = ok(call("GET", "/api/notify/notifications?page=1&pageSize=50", SE), "E 关闭偏好期间站内信")
    items1 = page1.get("items") or []
    hit1 = [n for n in items1 if r1 in str(n.get("content") or "")]
    record("E4 SYSTEM 偏好关闭时 admin 警告 → 不写站内信（未出现含该原因的 PLATFORM_WARNING）",
           len(hit1) == 0,
           "total=%s matched=%s types=%s" % (page1.get("total"), len(hit1),
                                             [n.get("type") for n in items1][:5]))

    # 恢复开启 SYSTEM → 再警告 → 站内信到达
    p3 = ok(call("PUT", "/api/notify/preferences", SE, {"items": [{"category": "SYSTEM", "enabled": True}]}),
            "E 恢复开启 SYSTEM")
    record("E5 恢复开启 SYSTEM（PUT 后 5 类全部 enabled=true）",
           all(p.get("enabled") is True for p in (p3 or [])) and len(p3 or []) == 5,
           "state=%s" % [(p.get("category"), p.get("enabled")) for p in (p3 or [])])
    r2 = "M8偏好开启-SYSTEM-" + ts + "-警告"
    ok(call("POST", "/api/user/admin/users/%s/warn" % uidE, AT, {"reason": r2}), "E 开启偏好后 warn")

    def find_r2():
        page = ok(call("GET", "/api/notify/notifications?page=1&pageSize=50", SE), "E 站内信")
        for n in (page.get("items") or []):
            if n.get("type") == "PLATFORM_WARNING" and r2 in str(n.get("content") or ""):
                return n
        return None

    n2 = poll(find_r2, 25, 1, "偏好开启后 PLATFORM_WARNING 站内信到达")
    record("E6 恢复开启 SYSTEM 后再警告 → 站内信到达（PLATFORM_WARNING，标题含「违规警告」、正文含原因）",
           n2.get("type") == "PLATFORM_WARNING" and r2 in str(n2.get("content") or "")
           and "违规警告" in str(n2.get("title") or ""),
           "title=%s content=%s" % (n2.get("title"), str(n2.get("content") or "")[:70]))
    page2 = ok(call("GET", "/api/notify/notifications?page=1&pageSize=50", SE), "E 最终站内信列表")
    items2 = page2.get("items") or []
    record("E7 最终列表含开启后的通知、不含关闭期间那条（PLATFORM_WARNING 仅 1 条）",
           any(r2 in str(n.get("content") or "") for n in items2)
           and all(r1 not in str(n.get("content") or "") for n in items2)
           and sum(1 for n in items2 if n.get("type") == "PLATFORM_WARNING") == 1,
           "total=%s platformWarningCount=%s" % (page2.get("total"),
                                                 sum(1 for n in items2 if n.get("type") == "PLATFORM_WARNING")))


# ===========================================================================
# F 预测与导出（AI-ANL-02 / HR-ANA-03 / ADM-ANA-03）
# ===========================================================================

def _is_int(v):
    return isinstance(v, int) and not isinstance(v, bool)


def validate_forecast(fc):
    """校验 AI 预测结构（M8_CONTRACTS §4.2 / §10.2）；返回问题列表（空=通过）。"""
    if not isinstance(fc, dict):
        return ["data 非对象: %r" % type(fc)]
    problems = []
    if not isinstance(fc.get("summary"), str) or not fc["summary"].strip():
        problems.append("summary 为空")
    dt = fc.get("demandTrend")
    if not isinstance(dt, dict):
        problems.append("demandTrend 缺失")
    else:
        if dt.get("level") not in ("RISING", "STABLE", "FALLING"):
            problems.append("demandTrend.level=%r" % (dt.get("level"),))
        if not (_is_int(dt.get("score")) and 0 <= dt["score"] <= 100):
            problems.append("demandTrend.score=%r" % (dt.get("score"),))
        rs = dt.get("reasons")
        if not (isinstance(rs, list) and 2 <= len(rs) <= 4 and all(isinstance(x, str) and x.strip() for x in rs)):
            problems.append("demandTrend.reasons=%r" % (rs,))
    rd = fc.get("recruitmentDifficulty")
    if not isinstance(rd, dict):
        problems.append("recruitmentDifficulty 缺失")
    else:
        if rd.get("level") not in ("LOW", "MEDIUM", "HIGH"):
            problems.append("recruitmentDifficulty.level=%r" % (rd.get("level"),))
        if not (_is_int(rd.get("score")) and 0 <= rd["score"] <= 100):
            problems.append("recruitmentDifficulty.score=%r" % (rd.get("score"),))
        rs = rd.get("reasons")
        if not (isinstance(rs, list) and 2 <= len(rs) <= 4 and all(isinstance(x, str) and x.strip() for x in rs)):
            problems.append("recruitmentDifficulty.reasons=%r" % (rs,))
    th = fc.get("timeToHire")
    if not isinstance(th, dict):
        problems.append("timeToHire 缺失")
    else:
        ed, rmin, rmax = th.get("estimatedDays"), th.get("rangeMin"), th.get("rangeMax")
        if not (_is_int(ed) and _is_int(rmin) and _is_int(rmax)):
            problems.append("timeToHire 非整数: %r" % (th,))
        else:
            if rmin < 1:
                problems.append("rangeMin<1")
            if rmax < rmin:
                problems.append("rangeMax<rangeMin")
            if not (rmin <= ed <= rmax):
                problems.append("estimatedDays 不在 [rangeMin, rangeMax]")
        if not (isinstance(th.get("basis"), str) and th["basis"].strip()):
            problems.append("timeToHire.basis 为空")
    sg = fc.get("supplyGap")
    if not isinstance(sg, dict):
        problems.append("supplyGap 缺失")
    else:
        ratio = sg.get("ratio")
        if not (ratio is None or (isinstance(ratio, (int, float)) and not isinstance(ratio, bool))):
            problems.append("supplyGap.ratio=%r" % (ratio,))
        if not (isinstance(sg.get("conclusion"), str) and sg["conclusion"].strip()):
            problems.append("supplyGap.conclusion 为空")
    risks = fc.get("risks")
    if not (isinstance(risks, list) and 2 <= len(risks) <= 5 and all(isinstance(x, str) and x.strip() for x in risks)):
        problems.append("risks=%r" % (risks,))
    acts = fc.get("actions")
    if not (isinstance(acts, list) and 2 <= len(acts) <= 5 and all(isinstance(x, str) and x.strip() for x in acts)):
        problems.append("actions=%r" % (acts,))
    return problems


def section_f(state):
    AT = state["AT"]
    HT = state["HT"]
    reason = state.get("warn_reason") or ""

    hres = call("POST", "/api/analytics/hr/forecast", HT)
    hdata = hres.get("data") if isinstance(hres, dict) else None
    hprob = validate_forecast(hdata) if (isinstance(hres, dict) and hres.get("code") == 0) \
        else ["code=%s message=%s" % (hres.get("code") if isinstance(hres, dict) else hres,
                                      hres.get("message") if isinstance(hres, dict) else "")]
    record("F1 HR POST /api/analytics/hr/forecast → 真实 AI 预测结构完整（summary/level/score/区间/reasons/risks/actions）",
           isinstance(hres, dict) and hres.get("code") == 0 and not hprob,
           "code=%s problems=%s summary=%s" % (
               hres.get("code") if isinstance(hres, dict) else hres, hprob,
               str((hdata or {}).get("summary") if isinstance(hdata, dict) else "")[:60]))

    ares = call("POST", "/api/analytics/admin/forecast", AT)
    adata = ares.get("data") if isinstance(ares, dict) else None
    aprob = validate_forecast(adata) if (isinstance(ares, dict) and ares.get("code") == 0) \
        else ["code=%s message=%s" % (ares.get("code") if isinstance(ares, dict) else ares,
                                      ares.get("message") if isinstance(ares, dict) else "")]
    record("F2 admin POST /api/analytics/admin/forecast → 真实 AI 平台预测结构完整",
           isinstance(ares, dict) and ares.get("code") == 0 and not aprob,
           "code=%s problems=%s summary=%s" % (
               ares.get("code") if isinstance(ares, dict) else ares, aprob,
               str((adata or {}).get("summary") if isinstance(adata, dict) else "")[:60]))

    # 导出：overview
    r = call("GET", "/api/analytics/admin/export?type=overview", AT, raw=True)
    ct = r.headers.get("content-type") or ""
    cd = r.headers.get("content-disposition") or ""
    has_bom = r.content[:3] == b"\xef\xbb\xbf"
    text = r.content.decode("utf-8-sig", "replace") if r.status_code == 200 else ""
    lines = text.splitlines()
    record("F3 GET export?type=overview → 200 text/csv + UTF-8 BOM + Content-Disposition attachment zpy-overview-*.csv",
           r.status_code == 200 and ct.startswith("text/csv") and has_bom
           and "attachment" in cd and "zpy-overview-" in cd and ".csv" in cd,
           "http=%s ct=%s cd=%s bom=%s" % (r.status_code, ct, cd, has_bom))
    record("F4 overview CSV 表头「指标,数值」且含 users.seekers/hrs、companies.total、jobs.total、applications.total、hub、trend 行",
           len(lines) > 5 and lines[0].strip() == "指标,数值"
           and any(l.startswith("users.seekers,") for l in lines)
           and any(l.startswith("users.hrs,") for l in lines)
           and any(l.startswith("companies.total,") for l in lines)
           and any(l.startswith("jobs.total,") for l in lines)
           and any(l.startswith("applications.total,") for l in lines)
           and any(l.startswith("hub.done,") for l in lines)
           and any(l.startswith("trend.") for l in lines),
           "header=%r rows=%s sample=%s" % (lines[0] if lines else None, len(lines), lines[1:6]))

    # 导出：audit-logs（logType=USER_WARN 过滤）
    r2 = call("GET", "/api/analytics/admin/export?type=audit-logs&logType=USER_WARN", AT, raw=True)
    text2 = r2.content.decode("utf-8-sig", "replace") if r2.status_code == 200 else ""
    lines2 = text2.splitlines()
    record("F5 GET export?type=audit-logs&logType=USER_WARN → BOM + 表头「时间,类型,操作人ID,对象类型,对象ID,摘要,详情」+ 含本次警告行",
           r2.status_code == 200 and (r2.headers.get("content-type") or "").startswith("text/csv")
           and r2.content[:3] == b"\xef\xbb\xbf" and len(lines2) >= 2
           and lines2[0].strip() == "时间,类型,操作人ID,对象类型,对象ID,摘要,详情"
           and any("用户警告" in l and reason in l for l in lines2[1:])
           and "zpy-audit-logs-" in (r2.headers.get("content-disposition") or ""),
           "http=%s cd=%s header=%r rows=%s" % (
               r2.status_code, r2.headers.get("content-disposition"),
               lines2[0] if lines2 else None, len(lines2) - 1))
    # 导出：audit-logs 不带过滤 → 含多类型行
    r2b = call("GET", "/api/analytics/admin/export?type=audit-logs", AT, raw=True)
    text2b = r2b.content.decode("utf-8-sig", "replace") if r2b.status_code == 200 else ""
    lines2b = text2b.splitlines()
    record("F5a GET export?type=audit-logs（无 logType）→ 200 CSV 含表头且至少 1 行数据",
           r2b.status_code == 200 and len(lines2b) >= 2
           and lines2b[0].strip() == "时间,类型,操作人ID,对象类型,对象ID,摘要,详情",
           "http=%s rows=%s" % (r2b.status_code, len(lines2b) - 1))

    # 受限角色（仅 dashboard:view）：forecast / export → 20003
    login_lim = ok(call("POST", "/api/user/auth/login", body={"phone": state["pAdmin"], "password": "Lim@123456"}),
                   "F 受限管理员登录")
    LT = login_lim["token"]
    state["LT"] = LT
    check_code("F6 受限角色（仅 dashboard:view）POST /api/analytics/admin/forecast → 20003",
               call("POST", "/api/analytics/admin/forecast", LT), 20003)
    check_code("F7 受限角色 GET /api/analytics/admin/export?type=overview → 20003",
               call("GET", "/api/analytics/admin/export?type=overview", LT), 20003)
    check_code("F8 受限角色 GET /api/analytics/admin/export?type=audit-logs → 20003",
               call("GET", "/api/analytics/admin/export?type=audit-logs", LT), 20003)
    check_code("F8a 受限角色 GET /api/analytics/admin/audit-logs → 20003（需 log:view）",
               call("GET", "/api/analytics/admin/audit-logs?page=1&pageSize=1", LT), 20003)
    check_code("F9 export 非法 type → 10002",
               call("GET", "/api/analytics/admin/export?type=bogus", AT), 10002)
    check_code("F10 ADMIN 调 HR forecast → 20003（角色不符）",
               call("POST", "/api/analytics/hr/forecast", AT), 20003)
    check_code("F10a HR 调 admin forecast → 20003（角色不符）",
               call("POST", "/api/analytics/admin/forecast", HT), 20003)


# ===========================================================================
# H 流式问答（JS-QA-01 / AI-QA-01 流式）
# ===========================================================================

def section_h(state):
    token = state["SE"]
    body = {
        "messages": [{"role": "user", "content": "请用三句话说明：简历优化的关键点和面试准备的关键点分别是什么？"}],
        "context": {"page": "assistant"},
    }
    deltas = []
    frames = []
    done_flag_index = -1
    done_token_index = -1
    error_frames = []
    status = None
    ct = ""
    cc = ""
    xab = ""
    err_body = ""
    t0 = time.time()
    with client.stream("POST", GW + "/api/ai/qa/chat/stream",
                       headers={"Authorization": "Bearer " + token, "Content-Type": "application/json"},
                       json=body) as r:
        status = r.status_code
        ct = r.headers.get("content-type", "")
        cc = r.headers.get("cache-control", "")
        xab = r.headers.get("x-accel-buffering", "")
        if status == 200:
            for line in r.iter_lines():
                s = (line or "").strip()
                if not s.startswith("data:"):
                    continue
                payload = s[5:].strip()
                frames.append(payload)
                if payload == "[DONE]":
                    done_token_index = len(frames) - 1
                    continue
                try:
                    obj = json.loads(payload)
                except ValueError:
                    continue
                if isinstance(obj, dict):
                    if isinstance(obj.get("delta"), str) and obj["delta"] != "":
                        deltas.append(obj["delta"])
                    if obj.get("done") is True:
                        done_flag_index = len(frames) - 1
                    if obj.get("error"):
                        error_frames.append(obj.get("error"))
        else:
            try:
                err_body = r.read().decode("utf-8", "replace")[:200]
            except Exception:
                err_body = ""
    elapsed = time.time() - t0
    text = "".join(deltas)
    record("H1 POST /api/ai/qa/chat/stream（seeker token）→ 200 text/event-stream（Cache-Control:no-cache / X-Accel-Buffering:no）",
           status == 200 and ct.startswith("text/event-stream") and "no-cache" in cc.lower() and xab.lower() == "no",
           "http=%s ct=%s cache-control=%s x-accel-buffering=%s%s" % (
               status, ct, cc, xab, (" body=" + err_body) if status != 200 else ""))
    record("H2 流式收到多个 delta 帧（≥2）且拼接文本非空",
           len(deltas) >= 2 and len(text.strip()) > 0,
           "deltaFrames=%s chars=%s text=%s" % (len(deltas), len(text), text.strip().replace("\n", " ")[:60]))
    record("H3 流以 done:true 与 [DONE] 结束（done 在 [DONE] 之前、[DONE] 为最后一帧、无 error 帧）",
           done_flag_index >= 0 and done_token_index >= 0 and done_flag_index < done_token_index
           and done_token_index == len(frames) - 1 and not error_frames,
           "frames=%s doneIdx=%s doneTokenIdx=%s errors=%s elapsed=%.1fs" % (
               len(frames), done_flag_index, done_token_index, error_frames, elapsed))

    ns = call("POST", "/api/ai/qa/chat", token, {"messages": [{"role": "user", "content": "你好，请用一句话回复。"}],
                                                 "context": {"page": "assistant"}})
    # AI 服务成功响应为直出 JSON（{reply, suggestions}，无 code 字段）；错误体带 code 字符串
    reply = ns.get("reply") if isinstance(ns, dict) and "code" not in ns else None
    record("H4 非流式 POST /api/ai/qa/chat 仍可用（直出 reply 非空）",
           isinstance(ns, dict) and "code" not in ns and bool(reply and str(reply).strip()),
           "reply=%s err=%s" % (str(reply or "")[:40], ns.get("message") if isinstance(ns, dict) and "code" in ns else "-"))


# ===========================================================================
# I 渠道分发（CHN-01 / CHN-02）
# ===========================================================================

def section_i(state):
    ts = state["ts"]
    AT = state["AT"]
    HT = state["HT"]
    cid = state["cid"]
    secret = CHANNEL_SECRET

    # sink 健康检查（必须已启动）
    try:
        h = client.get(SINK_HTTP + "/health", timeout=5)
        sink_ok = h.status_code == 200 and h.json().get("ok") is True
    except Exception as ex:
        raise AssertionError("通道接收端 sink 不可达（GET %s/health: %s）：请先运行 scripts/e2e/m8_channel_sink.py" % (SINK_HTTP, ex))
    if not sink_ok:
        raise AssertionError("通道接收端 sink 健康检查失败：http=%s" % h.status_code)
    record("I0 sink 健康检查 GET %s/health → 200 {\"ok\": true}" % SINK_HTTP, True, "http=%s" % h.status_code)

    webhook = SINK_HTTP + "/channel"
    check_code("I0a POST channels secret 过短（<8）→ 10002",
               call("POST", "/api/job/admin/channels", AT,
                    {"name": "M8短密钥" + ts, "webhookUrl": webhook, "secret": "short"}), 10002)
    check_code("I0b POST channels webhookUrl 非 http(s) → 10002",
               call("POST", "/api/job/admin/channels", AT,
                    {"name": "M8坏地址" + ts, "webhookUrl": "ftp://127.0.0.1/x", "secret": secret}), 10002)

    ch = ok(call("POST", "/api/job/admin/channels", AT, {
        "name": "M8渠道" + ts, "webhookUrl": webhook, "secret": secret, "enabled": True}), "I 创建渠道")
    ch_id = ch["id"]
    state["channel_id"] = ch_id
    record("I1 admin 创建渠道（返回 id/name/webhookUrl/enabled/createdAt/updatedAt，响应不含 secret）",
           ch.get("id") is not None and ch.get("name") == "M8渠道" + ts and ch.get("webhookUrl") == webhook
           and ch.get("enabled") is True and ch.get("createdAt")
           and "secret" not in ch and secret not in json.dumps(ch, ensure_ascii=False),
           "resp=%s" % {k: v for k, v in ch.items() if k != "secret"})
    ch_name = "M8渠道改名" + ts
    u1 = ok(call("PUT", "/api/job/admin/channels/%s" % ch_id, AT, {"name": ch_name, "enabled": False}),
            "I PUT 渠道改名+停用")
    record("I1a PUT 渠道 → name 更新且 enabled=false（secret 缺省不变、响应不含 secret）",
           u1.get("name") == ch_name and u1.get("enabled") is False and "secret" not in u1,
           "name=%s enabled=%s" % (u1.get("name"), u1.get("enabled")))
    u2 = ok(call("PUT", "/api/job/admin/channels/%s" % ch_id, AT, {"enabled": True, "secret": ""}),
            "I PUT 渠道启用（secret 空串=不改）")
    record("I1b PUT 渠道 enabled=true + secret 空串（不改）→ 恢复启用", u2.get("enabled") is True,
           "enabled=%s" % u2.get("enabled"))

    # 测试推送 PING
    tr = ok(call("POST", "/api/job/admin/channels/%s/test" % ch_id, AT), "I 测试推送")
    record("I2 POST channels/{id}/test → {status:SUCCESS, httpStatus:200}",
           tr.get("status") == "SUCCESS" and tr.get("httpStatus") == 200,
           "resp=%s" % tr)
    ping = wait_sink("CHANNEL", lambda m: channel_event(m) == "PING", timeout=15)
    ping_sig_ok, ping_expect, ping_actual = verify_channel_sig(ping, secret)
    ping_body = parse_channel_body(ping) or {}
    ping_headers = (ping or {}).get("headers") or {}
    record("I3 sink 收到 PING 且 HMAC-SHA256(secret, rawBody) 与 X-Zpy-Signature（sha256=<hex>）一致；payload {event:PING, occurredAt, job:null}",
           bool(ping) and ping_sig_ok and ping_headers.get("x-zpy-event") == "PING"
           and bool(ping_headers.get("x-zpy-delivery"))
           and ping_body.get("event") == "PING" and ping_body.get("job") is None
           and bool(ping_body.get("occurredAt")),
           "sigOk=%s event=%s delivery=%s body=%s" % (ping_sig_ok, ping_headers.get("x-zpy-event"),
                                                      ping_headers.get("x-zpy-delivery"), str(ping_body)[:140]))

    # HR 发布职位 → PUBLISH 推送
    jt = "M8 Java后端开发工程师-" + ts
    jb = {"title": jt, "category": "技术", "city": "上海", "workType": "FULL_TIME",
          "salaryMin": 20000, "salaryMax": 35000, "salaryNegotiable": False,
          "experience": "3-5年", "education": "本科", "headcount": 2}
    job = ok(call("POST", "/api/job/jobs", HT, jb), "I 创建职位")
    jid = job["id"]
    state["job_id"] = jid
    jb.update({
        "description": "M8 渠道分发与向量召回验收职位：负责 Java 后端服务设计与开发，熟悉 Spring Boot、MySQL、Redis 与微服务架构，参与高并发系统设计。",
        "profile": {"skills": ["Java", "Spring Boot", "MySQL"],
                    "dimensions": [{"name": "专业能力", "weight": 1.0, "requirement": "熟悉Java"}],
                    "summary": "Java 后端开发"},
    })
    ok(call("PUT", "/api/job/jobs/%s" % jid, HT, jb), "I 更新职位")
    ok(call("POST", "/api/job/jobs/%s/submit" % jid, HT), "I 提交审核")
    ok(call("POST", "/api/job/admin/reviews/%s/approve" % jid, AT), "I 审核通过")
    pub = ok(call("GET", "/api/job/jobs/%s" % jid), "I 公开职位详情")
    record("I4 HR 创建职位 → 提交审核 → admin 审核通过 → PUBLISHED",
           pub.get("id") == jid and pub.get("status") == "PUBLISHED",
           "jobId=%s status=%s" % (jid, pub.get("status")))

    pubmsg = wait_sink("CHANNEL", lambda m: channel_event(m) == "PUBLISH" and channel_job_id(m) == jid, timeout=25)
    pub_sig_ok, _, _ = verify_channel_sig(pubmsg, secret)
    pb = parse_channel_body(pubmsg) or {}
    pjob = pb.get("job") or {}
    pub_headers = (pubmsg or {}).get("headers") or {}
    record("I5 sink 收到 PUBLISH（job.id 匹配、签名正确、payload 字段完整：title/companyId/city/category/salaryMin/companyName）",
           bool(pubmsg) and pub_sig_ok and pub_headers.get("x-zpy-event") == "PUBLISH"
           and bool(pub_headers.get("x-zpy-delivery"))
           and pjob.get("id") == jid and pjob.get("title") == jt and pjob.get("companyId") == cid
           and pjob.get("city") == "上海" and pjob.get("category") == "技术"
           and pjob.get("salaryMin") == 20000 and pjob.get("salaryMax") == 35000
           and bool(pjob.get("companyName")) and bool(pb.get("occurredAt")),
           "sigOk=%s job=%s headers=%s" % (pub_sig_ok, {k: pjob.get(k) for k in (
               "id", "title", "companyId", "companyName", "city", "category", "salaryMin", "salaryMax")},
                                           pub_headers))

    # 渠道事件列表含 DELIVERY SUCCESS
    ev = ok(call("GET", "/api/job/admin/channels/%s/events?page=1&pageSize=50" % ch_id, AT), "I 渠道事件")
    eitems = ev.get("items") or []
    ev_ping = next((x for x in eitems if x.get("kind") == "DELIVERY" and x.get("event") == "PING"), None)
    ev_pub = next((x for x in eitems if x.get("kind") == "DELIVERY" and x.get("event") == "PUBLISH"
                   and x.get("jobId") == jid), None)
    record("I6 GET channels/{id}/events 含 DELIVERY（PING 与 PUBLISH：status=SUCCESS、httpStatus=200、jobId 匹配）",
           ev_ping is not None and ev_ping.get("status") == "SUCCESS"
           and ev_pub is not None and ev_pub.get("status") == "SUCCESS" and ev_pub.get("httpStatus") == 200,
           "total=%s pub=%s" % (ev.get("total"), {k: (ev_pub or {}).get(k) for k in (
               "kind", "event", "jobId", "status", "httpStatus")}))

    # HR 下线职位 → OFFLINE 推送
    off = ok(call("POST", "/api/job/jobs/%s/offline" % jid, HT), "I HR 下线职位")
    record("I7 HR 下线职位 → status=OFFLINE", off.get("status") == "OFFLINE", "status=%s" % off.get("status"))
    offmsg = wait_sink("CHANNEL", lambda m: channel_event(m) == "OFFLINE" and channel_job_id(m) == jid, timeout=25)
    off_sig_ok, _, _ = verify_channel_sig(offmsg, secret)
    ob = parse_channel_body(offmsg) or {}
    off_headers = (offmsg or {}).get("headers") or {}
    record("I8 sink 收到 OFFLINE（job.id 匹配、签名正确、事件头 X-Zpy-Event=OFFLINE）",
           bool(offmsg) and off_sig_ok and off_headers.get("x-zpy-event") == "OFFLINE"
           and ob.get("event") == "OFFLINE" and ((ob.get("job") or {}).get("id") == jid),
           "sigOk=%s event=%s jobId=%s" % (off_sig_ok, off_headers.get("x-zpy-event"),
                                           (ob.get("job") or {}).get("id")))

    # 渠道回传（callback）
    cb1 = signed_callback(ch_id, {"jobId": jid, "event": "VIEW", "count": 2}, secret)
    record("I9 POST /api/job/channels/{id}/callback 合法签名 {jobId, event:VIEW, count:2} → 200 code 0 {received:true}",
           isinstance(cb1, dict) and cb1.get("code") == 0 and isinstance(cb1.get("data"), dict)
           and cb1["data"].get("received") is True,
           "code=%s data=%s" % (cb1.get("code") if isinstance(cb1, dict) else cb1,
                                cb1.get("data") if isinstance(cb1, dict) else ""))
    cb2 = signed_callback(ch_id, {"jobId": jid, "event": "CLICK", "count": 1, "externalRef": "m8ref-" + ts}, secret)
    record("I9a callback event=CLICK + externalRef → code 0",
           isinstance(cb2, dict) and cb2.get("code") == 0,
           "code=%s data=%s" % (cb2.get("code") if isinstance(cb2, dict) else cb2,
                                cb2.get("data") if isinstance(cb2, dict) else ""))
    cb_bad = signed_callback(ch_id, {"jobId": jid, "event": "VIEW", "count": 2}, "wrong-secret-" + ts)
    record("I10 非法签名 callback → 20003",
           isinstance(cb_bad, dict) and cb_bad.get("code") == 20003,
           "期望 code=20003 实际 code=%s message=%s" % (
               cb_bad.get("code") if isinstance(cb_bad, dict) else cb_bad,
               cb_bad.get("message") if isinstance(cb_bad, dict) else ""))
    cb_bad_evt = signed_callback(ch_id, {"jobId": jid, "event": "HACK"}, secret)
    record("I10a callback 非法 event → 10002",
           isinstance(cb_bad_evt, dict) and cb_bad_evt.get("code") == 10002,
           "code=%s message=%s" % (cb_bad_evt.get("code") if isinstance(cb_bad_evt, dict) else cb_bad_evt,
                                   cb_bad_evt.get("message") if isinstance(cb_bad_evt, dict) else ""))
    cb_missing = signed_callback(999999999, {"jobId": jid, "event": "VIEW"}, secret)
    record("I11 callback 不存在渠道 → 40016",
           isinstance(cb_missing, dict) and cb_missing.get("code") == 40016,
           "code=%s message=%s" % (cb_missing.get("code") if isinstance(cb_missing, dict) else cb_missing,
                                   cb_missing.get("message") if isinstance(cb_missing, dict) else ""))

    # 渠道列表 stats 与不返回 secret
    cl = call("GET", "/api/job/admin/channels", AT)
    citems = cl.get("data") if isinstance(cl, dict) and cl.get("code") == 0 else []
    citems = citems if isinstance(citems, list) else []
    citem = next((x for x in citems if x.get("id") == ch_id), None)
    stats = (citem or {}).get("stats") or {}
    record("I12 GET channels 列表含该渠道且 stats：deliveries≥3 / success≥3 / failed=0 / callbacks≥2",
           citem is not None and stats.get("deliveries", 0) >= 3 and stats.get("success", 0) >= 3
           and stats.get("failed", 0) == 0 and stats.get("callbacks", 0) >= 2,
           "stats=%s" % stats)
    raw_cl = json.dumps(cl, ensure_ascii=False)
    record("I13 渠道列表不返回 secret（列表项无 secret 字段且响应不含密钥明文）",
           citem is not None and "secret" not in citem and secret not in raw_cl,
           "keys=%s containsSecretWord=%s" % (sorted((citem or {}).keys()), "secret" in raw_cl.lower()))

    # 事件列表含 CALLBACK 记录
    ev2 = ok(call("GET", "/api/job/admin/channels/%s/events?page=1&pageSize=50" % ch_id, AT), "I 渠道事件2")
    e2items = ev2.get("items") or []
    cb_view = next((x for x in e2items if x.get("kind") == "CALLBACK" and x.get("event") == "VIEW"
                    and x.get("jobId") == jid), None)
    cb_click = next((x for x in e2items if x.get("kind") == "CALLBACK" and x.get("event") == "CLICK"
                     and x.get("jobId") == jid), None)
    record("I14 events 含 CALLBACK 记录（VIEW 与 CLICK，CLICK.detail=externalRef）",
           cb_view is not None and cb_click is not None and (cb_click.get("detail") == "m8ref-" + ts),
           "view=%s click=%s" % ({k: (cb_view or {}).get(k) for k in ("kind", "event", "jobId", "detail")},
                                 {k: (cb_click or {}).get(k) for k in ("kind", "event", "jobId", "detail")}))

    # 删除渠道
    dl = call("DELETE", "/api/job/admin/channels/%s" % ch_id, AT)
    if isinstance(dl, dict) and dl.get("code") == 0:
        state["channel_id"] = None
    cl2 = ok(call("GET", "/api/job/admin/channels", AT), "I 渠道列表2")
    cl2_ids = [x.get("id") for x in (cl2 or [])]
    record("I15 DELETE 渠道成功（data=null）→ 列表消失",
           isinstance(dl, dict) and dl.get("code") == 0 and dl.get("data") is None and ch_id not in cl2_ids,
           "code=%s remaining=%s" % (dl.get("code") if isinstance(dl, dict) else dl, cl2_ids))
    check_code("I15a 再次 DELETE 同渠道 → 40016", call("DELETE", "/api/job/admin/channels/%s" % ch_id, AT), 40016)
    cb_after = signed_callback(ch_id, {"jobId": jid, "event": "VIEW"}, secret)
    record("I15b 删除后 callback → 40016（级联删除渠道/回传）",
           isinstance(cb_after, dict) and cb_after.get("code") == 40016,
           "code=%s" % (cb_after.get("code") if isinstance(cb_after, dict) else cb_after))


# ===========================================================================
# J 录音回放（HR-INT-03）
# ===========================================================================

def section_j(state):
    ts = state["ts"]
    AT = state["AT"]
    HT = state["HT"]
    pwd = "Passw0rd!23"

    # 发布面试用职位（含唯一语义 token，保证在向量召回中稳定排前）
    vectok = "车载语音召回" + ts
    state["vectok"] = vectok
    jt = "M8 录音验收 Java 后端工程师-" + ts
    jb = {"title": jt, "category": "技术", "city": "上海", "workType": "FULL_TIME",
          "salaryMin": 20000, "salaryMax": 35000, "salaryNegotiable": False,
          "experience": "3-5年", "education": "本科", "headcount": 2}
    job = ok(call("POST", "/api/job/jobs", HT, jb), "J 创建职位")
    jid = job["id"]
    state["job2_id"] = jid
    state["job2_title"] = jt
    jb.update({
        "description": "M8 录音回放与向量召回验收职位：Java 后端开发工程师，负责 Spring Boot 微服务、MySQL、Redis 高并发系统设计与开发。专属方向：" + vectok + "。",
        "profile": {"skills": ["Java", "Spring Boot", "MySQL", vectok],
                    "dimensions": [{"name": "专业能力", "weight": 1.0, "requirement": "熟悉Java"}],
                    "summary": "Java 后端开发"},
    })
    ok(call("PUT", "/api/job/jobs/%s" % jid, HT, jb), "J 更新职位")
    ok(call("POST", "/api/job/jobs/%s/submit" % jid, HT), "J 提交审核")
    ok(call("POST", "/api/job/admin/reviews/%s/approve" % jid, AT), "J 审核通过")
    pub = ok(call("GET", "/api/job/jobs/%s" % jid), "J 公开职位详情")
    record("J0 发布 Java 后端职位（PUBLISHED，供投递/面试/向量召回）",
           pub.get("status") == "PUBLISHED" and pub.get("id") == jid,
           "jobId=%s title=%s" % (jid, jt))

    # seeker 注册 + 简历（含 Java 技能，设为默认）
    pJ = state["pJ"]
    sk = ok(call("POST", "/api/user/auth/register",
                 body={"phone": pJ, "password": "Zpy@123456", "role": "SEEKER", "nickname": "M8面试者" + ts}),
            "J 注册 seeker")
    SJ = sk["token"]
    uidJ = sk["user"]["id"]
    state["SJ"] = SJ
    state["uidJ"] = uidJ
    emailJ = mk_email("j")
    resume_body = {
        "basic": {"name": "陈一鸣", "phone": pJ, "email": emailJ},
        "intent": {"expectedCity": "上海", "expectedCategory": "Java后端开发",
                   "expectedSalaryMin": 22000, "expectedSalaryMax": 35000, "workType": "FULL_TIME"},
        "educations": [{"school": "华东理工大学", "major": "计算机科学与技术", "degree": "本科",
                        "startDate": "2016-09", "endDate": "2020-06"}],
        "experiences": [
            {"company": "上海云栈科技有限公司", "title": "Java开发工程师", "startDate": "2020-07", "endDate": "2023-06",
             "description": "负责订单中心 Java 后端开发，基于 Spring Boot + MySQL + Redis 重构订单查询接口，"
                            "接口 P99 从 800ms 降至 120ms。"},
            {"company": "上海星澜网络科技有限公司", "title": "高级Java开发工程师", "startDate": "2023-07", "endDate": "至今",
             "description": "负责招聘平台后端架构，主导 Spring Cloud 微服务拆分与 Kafka 事件驱动评估链路，"
                            "使用 MongoDB 存储面试会话。"},
        ],
        "projects": [{"name": "智能招聘匹配平台", "role": "后端负责人", "startDate": "2023-08", "endDate": "2025-06",
                      "description": "设计投递-匹配-面试-Offer 闭环，Kafka 解耦匹配评估，Redis 缓存热点职位，MySQL 存储投递记录。"}],
        "skills": ["Java", "Spring Boot", "MySQL", "Redis", state["vectok"]],
        "selfEvaluation": "5 年 Java 后端开发经验，熟悉 Spring Boot 微服务、MySQL、Redis 与高并发系统设计。近期专注"
                          + state["vectok"] + "方向。",
    }
    resume = ok(call("POST", "/api/resume/resumes", SJ, resume_body), "J 创建简历")
    rid = resume["id"]
    state["resume_id"] = rid
    ok(call("POST", "/api/resume/resumes/%s/default" % rid, SJ), "J 设为默认简历")
    mine_r = ok(call("GET", "/api/resume/resumes/mine", SJ), "J 简历列表")
    rlist = mine_r if isinstance(mine_r, list) else ((mine_r or {}).get("items") or [])
    rdef = next((x for x in rlist if x.get("id") == rid), None)
    record("J1 seeker 注册 + 创建简历（skills 含 Java/Spring Boot/MySQL）+ 设为默认简历",
           rdef is not None and rdef.get("isDefault") is True and "Java" in (rdef.get("skills") or []),
           "resumeId=%s isDefault=%s skills=%s" % (rid, (rdef or {}).get("isDefault"), (rdef or {}).get("skills")))

    # 投递 → 等待匹配评估完成（TO_REVIEW）→ HR 邀约 → 确认 → 出题就绪 → start
    app = ok(call("POST", "/api/application/applications", SJ, {"jobId": jid, "resumeId": rid}), "J 投递")
    app_id = app["id"]
    state["app_id"] = app_id

    def app_ready():
        d = ok(call("GET", "/api/application/applications/%s" % app_id, HT), "J 投递详情")
        if isinstance(d, dict) and d.get("status") == "TO_REVIEW":
            return d
        return None

    detail = poll(app_ready, 150, 3, "投递进入 TO_REVIEW（匹配评估完成）")
    record("J2 seeker 投递 → 匹配评估完成 → TO_REVIEW",
           detail.get("status") == "TO_REVIEW",
           "applicationId=%s matchStatus=%s matchScore=%s" % (app_id, detail.get("matchStatus"), detail.get("matchScore")))

    inv = ok(call("POST", "/api/application/applications/%s/interview-invites" % app_id, HT,
                  {"focus": "Java 基础与项目经验", "note": "M8 录音回放验收"}), "J HR 发起邀约")
    inv_id = inv["id"]
    state["invite_id"] = inv_id
    conf = ok(call("POST", "/api/application/interview-invites/%s/confirm" % inv_id, SJ), "J seeker 确认邀约")
    record("J3 HR 发起邀约 → seeker confirm → CONFIRMED",
           conf.get("status") == "CONFIRMED", "inviteId=%s status=%s" % (inv_id, conf.get("status")))

    def questions_ready():
        d = ok(call("GET", "/api/application/interview-invites/%s" % inv_id, SJ), "J 邀约详情")
        return d if (isinstance(d, dict) and d.get("questionsReady")) else None

    t0 = time.time()
    inv_ready = poll(questions_ready, 180, 3, "questionsReady=true（hub AI 出题）")
    record("J4 轮询 questionsReady=true（hub 调 AI 出题并回写）", bool(inv_ready.get("questionsReady")),
           "用时 %.1fs" % (time.time() - t0))

    started = ok(call("POST", "/api/application/interviews/%s/start" % inv_id, SJ), "J start 面试")
    record("J5 seeker start → 会话 IN_PROGRESS（currentQuestion 非空）",
           started.get("status") == "IN_PROGRESS" and bool(started.get("currentQuestion")),
           "status=%s total=%s currentIndex=%s" % (started.get("status"), started.get("total"), started.get("currentIndex")))

    # 录音素材：优先真实 TTS（stella）生成 WAV；失败回退内置极简 WAV（转写失败无妨，只要 audioKey 留存）
    wav = None
    tts_ok = False
    tts_info = ""
    try:
        rt = client.post(GW + "/api/ai/voice/tts",
                         headers={"Authorization": "Bearer " + SJ, "Content-Type": "application/json"},
                         json={"text": "我熟悉 Java 后端开发，使用 Spring Boot 与 MySQL 构建高并发服务。", "voiceId": "stella"})
        if rt.status_code == 200 and (rt.headers.get("content-type") or "").startswith("audio/wav") \
                and rt.content[:4] == b"RIFF":
            wav = rt.content
            tts_ok = True
            tts_info = "bytes=%d" % len(wav)
        else:
            tts_info = "http=%s ct=%s" % (rt.status_code, rt.headers.get("content-type"))
    except Exception as ex:
        tts_info = "exception=%s" % ex
    if wav is None:
        wav = WAV_BYTES
    record("J6 录音素材就绪（TTS 合成真实 WAV 优先，失败回退内置 WAV）",
           len(wav) >= 44 and wav[:4] == b"RIFF" and wav[8:12] == b"WAVE",
           "tts=%s %s usedBytes=%s" % (tts_ok, tts_info, len(wav)))

    tr_resp = call("POST", "/api/application/interviews/%s/transcribe" % inv_id, SJ,
                   files={"file": ("answer.wav", wav, "audio/wav")})
    tr_ok = isinstance(tr_resp, dict) and tr_resp.get("code") == 0
    tr_data = tr_resp.get("data") if tr_ok else None
    resp_key = tr_data.get("audioKey") if isinstance(tr_data, dict) else None
    record("J7 SEEKER 面试进行中上传录音 transcribe → code 0 且 audioKey 以 interview/audio/{inviteId}/ 开头",
           tr_ok and bool(resp_key) and str(resp_key).startswith("interview/audio/%s/" % inv_id),
           "code=%s message=%s audioKey=%s text=%s" % (
               tr_resp.get("code") if isinstance(tr_resp, dict) else tr_resp,
               tr_resp.get("message") if isinstance(tr_resp, dict) else "",
               resp_key, str((tr_data or {}).get("text") if isinstance(tr_data, dict) else "")[:30]))

    # HR 录音列表 / 回放
    recs = ok(call("GET", "/api/application/interviews/%s/recordings" % inv_id, HT), "J HR 录音列表")
    ritems = recs.get("items") or []
    all_recs = []
    for it in ritems:
        for rk in (it.get("recordings") or []):
            all_recs.append((it, rk))
    keys = [rk.get("key") for _, rk in all_recs]
    key = resp_key if resp_key in keys else (keys[0] if keys else None)
    record("J8 HR GET recordings → {inviteId, items:[{index, questionIndex, question, recordings}]} 含该题录音 key（contentType=audio/wav、fileName=key 末段）",
           recs.get("inviteId") == inv_id and len(ritems) >= 1 and key is not None
           and all(str(k).startswith("interview/audio/%s/" % inv_id) for k in keys)
           and any(rk.get("key") == key and rk.get("contentType") == "audio/wav"
                   and rk.get("fileName") == str(key).split("/")[-1]
                   and it.get("questionIndex") == it.get("index")
                   for it, rk in all_recs),
           "items=%s keys=%s" % (len(ritems), keys))
    if not key:
        raise AssertionError("HR recordings 未返回任何录音 key（transcribe 需在会话 IN_PROGRESS 时上传且 S3 留存成功）")
    state["audio_key"] = key

    quoted_key = urllib.parse.quote(key, safe="")
    rk_resp = call("GET", "/api/application/interviews/%s/recording?key=%s" % (inv_id, quoted_key), HT, raw=True)
    record("J9 HR GET recording?key=... → 200 audio/wav 非空字节且与上传一致 + Content-Disposition inline filename",
           rk_resp.status_code == 200 and (rk_resp.headers.get("content-type") or "").startswith("audio/wav")
           and len(rk_resp.content) > 44 and rk_resp.content == wav
           and "inline" in (rk_resp.headers.get("content-disposition") or "")
           and "filename=" in (rk_resp.headers.get("content-disposition") or ""),
           "http=%s ct=%s bytes=%s cd=%s" % (rk_resp.status_code, rk_resp.headers.get("content-type"),
                                             len(rk_resp.content), rk_resp.headers.get("content-disposition")))

    check_code("J10 SEEKER 调 recordings → 20003",
               call("GET", "/api/application/interviews/%s/recordings" % inv_id, SJ), 20003)
    check_code("J10a SEEKER 调 recording → 20003",
               call("GET", "/api/application/interviews/%s/recording?key=%s" % (inv_id, quoted_key), SJ), 20003)

    # 跨企业 HR（新注册、无所属企业）：20003
    regO = ok(call("POST", "/api/user/auth/register",
                   body={"phone": state["pOtherHr"], "password": pwd, "role": "HR", "nickname": "M8外部HR" + ts}),
              "J 注册外部 HR")
    OT = regO["token"]
    check_code("J11 跨企业 HR 调 recordings → 20003",
               call("GET", "/api/application/interviews/%s/recordings" % inv_id, OT), 20003)
    check_code("J11a 跨企业 HR 调 recording → 20003",
               call("GET", "/api/application/interviews/%s/recording?key=%s" % (inv_id, quoted_key), OT), 20003)

    check_code("J12 错误 key 前缀（非本邀约目录）→ 10002",
               call("GET", "/api/application/interviews/%s/recording?key=%s" % (
                   inv_id, urllib.parse.quote("interview/audio/999999999/evil.wav", safe="")), HT), 10002)
    check_code("J13 同前缀不存在 key → 40051",
               call("GET", "/api/application/interviews/%s/recording?key=%s" % (
                   inv_id, urllib.parse.quote("interview/audio/%s/not-exist-%s.wav" % (inv_id, ts), safe="")), HT), 40051)
    check_code("J14 不存在邀约 recordings → 40040",
               call("GET", "/api/application/interviews/999999999/recordings", HT), 40040)


# ===========================================================================
# K 向量召回（AI-MTC-01 / AI-MTC-03）
# ===========================================================================

def section_k(state):
    ts = state["ts"]
    AT = state["AT"]
    SJ = state["SJ"]
    jid = state["job2_id"]
    vts = "m8vec" + ts
    vec = {
        "jobJava": vts + "-job-java",
        "jobDesign": vts + "-job-design",
        "resumeJava": vts + "-resume-java",
        "resumeDesign": vts + "-resume-design",
    }
    state["vec_ids"] = vec

    # 合成语料：java 简历/职位共享罕见领域短语「车载语音唤醒平台」，确保在其余真实 Java 职位中仍可稳定排首位；
    # 设计职位使用唯一城市（m8city），使 city 过滤断言确定且不受存量数据影响。
    m8city = "M8城" + ts
    state["m8city"] = m8city

    # K0 鉴权：向量写/召回路由必须携带内部 Token（仅网关 JWT 不够）
    gw_embed = client.post(GW + "/api/ai/matching/embed",
                           headers={"Authorization": "Bearer " + AT, "Content-Type": "application/json"},
                           json={"items": [{"id": vts + "-deny", "type": "JOB", "text": "越权测试"}]})
    gw_embed_body = gw_embed.json() if "json" in (gw_embed.headers.get("content-type") or "") else {}
    record("K0a 经网关（仅 JWT，无内部 Token）调 /api/ai/matching/embed → 403 FORBIDDEN",
           gw_embed.status_code == 403 and gw_embed_body.get("code") == "FORBIDDEN",
           "http=%s body=%s" % (gw_embed.status_code, str(gw_embed_body)[:120]))
    gw_rec = client.post(GW + "/api/ai/matching/recommend",
                         headers={"Authorization": "Bearer " + AT, "Content-Type": "application/json"},
                         json={"sourceType": "RESUME", "queryText": "Java", "targetType": "JOB", "topK": 1})
    gw_rec_body = gw_rec.json() if "json" in (gw_rec.headers.get("content-type") or "") else {}
    record("K0b 经网关（仅 JWT，无内部 Token）调 /api/ai/matching/recommend → 403 FORBIDDEN",
           gw_rec.status_code == 403 and gw_rec_body.get("code") == "FORBIDDEN",
           "http=%s body=%s" % (gw_rec.status_code, str(gw_rec_body)[:120]))
    wrong_tok = client.post(AI_DIRECT + "/api/ai/matching/embed/remove",
                            headers={"X-Internal-Token": "wrong-token", "Content-Type": "application/json"},
                            json={"type": "JOB", "ids": [vts + "-deny"]})
    wrong_body = wrong_tok.json() if "json" in (wrong_tok.headers.get("content-type") or "") else {}
    record("K0c 直连 AI 错误 X-Internal-Token 调 embed/remove → 403 FORBIDDEN",
           wrong_tok.status_code == 403 and wrong_body.get("code") == "FORBIDDEN",
           "http=%s body=%s" % (wrong_tok.status_code, str(wrong_body)[:120]))
    e1 = ai_internal("POST", "/api/ai/matching/embed", {"items": [
        {"id": vec["jobJava"], "type": "JOB",
         "text": "Java 后端开发工程师，负责车载语音唤醒平台的 Spring Boot 微服务、MySQL 数据库、Redis 缓存与高并发分布式系统设计开发。",
         "city": "上海", "category": "技术", "status": "PUBLISHED"},
        {"id": vec["jobDesign"], "type": "JOB",
         "text": "平面设计师，负责品牌视觉、海报排版、Logo 设计与 Photoshop 创意设计。",
         "city": m8city, "category": "设计", "status": "PUBLISHED"},
    ]})
    d1 = e1 if isinstance(e1, dict) and "code" not in e1 else {}
    d1 = d1 if isinstance(d1, dict) else {}
    record("K1 POST /api/ai/matching/embed（2 职位）→ provider=local / model=bge-small-zh-v1.5 / dimension=512 / count=2 / ids 匹配",
           isinstance(e1, dict) and "code" not in e1 and d1.get("provider") == "local"
           and d1.get("model") == "bge-small-zh-v1.5" and d1.get("dimension") == 512
           and d1.get("count") == 2 and set(d1.get("ids") or []) == {vec["jobJava"], vec["jobDesign"]},
           "code=%s data=%s" % (e1.get("code") if isinstance(e1, dict) else e1,
                                {k: d1.get(k) for k in ("provider", "model", "dimension", "count", "ids")}))
    e2 = ai_internal("POST", "/api/ai/matching/embed", {"items": [
        {"id": vec["resumeJava"], "type": "RESUME",
         "text": "Java 后端开发工程师，具备车载语音唤醒平台开发经验，熟悉 Spring Boot、MySQL、Redis 与微服务架构，负责高并发分布式系统设计。",
         "city": "上海", "category": "Java后端开发", "visibility": "OPEN_TO_RECOMMEND"},
        {"id": vec["resumeDesign"], "type": "RESUME",
         "text": "平面设计师，擅长品牌视觉、海报排版、Logo 设计与 Photoshop 创意设计。",
         "city": m8city, "category": "设计", "visibility": "OPEN_TO_RECOMMEND"},
    ]})
    d2 = e2 if isinstance(e2, dict) and "code" not in e2 else {}
    d2 = d2 if isinstance(d2, dict) else {}
    record("K2 POST /api/ai/matching/embed（2 简历）→ count=2 / dimension=512 / ids 匹配",
           isinstance(e2, dict) and "code" not in e2 and d2.get("provider") == "local"
           and d2.get("dimension") == 512 and d2.get("count") == 2
           and set(d2.get("ids") or []) == {vec["resumeJava"], vec["resumeDesign"]},
           "code=%s data=%s" % (e2.get("code") if isinstance(e2, dict) else e2,
                                {k: d2.get(k) for k in ("provider", "dimension", "count", "ids")}))

    # queryId：首位 java 职位且 score 高于设计职位
    r1 = ai_internal("POST", "/api/ai/matching/recommend", {
        "sourceType": "RESUME", "queryId": vec["resumeJava"], "targetType": "JOB", "topK": 5})
    rd1 = r1 if isinstance(r1, dict) and "code" not in r1 else {}
    rd1 = rd1 if isinstance(rd1, dict) else {}
    it1 = rd1.get("items") or []
    scores1 = {it.get("id"): it.get("score") for it in it1}
    top1 = it1[0] if it1 else {}
    java_score = scores1.get(vec["jobJava"])
    design_score = scores1.get(vec["jobDesign"])
    record("K3 recommend {queryId: resumeJava} → queryMode=ID、首位为 java 职位且 score 高于设计职位",
           isinstance(r1, dict) and "code" not in r1 and rd1.get("targetType") == "JOB"
           and rd1.get("queryMode") == "ID" and top1.get("id") == vec["jobJava"]
           and isinstance(top1.get("score"), (int, float))
           and (design_score is None or top1.get("score") > design_score),
           "queryMode=%s top=%s javaScore=%s designScore=%s items=%s" % (
               rd1.get("queryMode"), top1.get("id"), java_score, design_score,
               [(it.get("id"), it.get("score")) for it in it1[:5]]))

    # queryText 版
    r2 = ai_internal("POST", "/api/ai/matching/recommend", {
        "sourceType": "RESUME", "queryText": "Java 后端开发 Spring Boot MySQL Redis 微服务 车载语音唤醒 高并发",
        "targetType": "JOB", "topK": 5})
    rd2 = r2 if isinstance(r2, dict) and "code" not in r2 else {}
    rd2 = rd2 if isinstance(rd2, dict) else {}
    it2 = rd2.get("items") or []
    record("K4 recommend {queryText: Java 后端...} → queryMode=TEXT、首位为 java 职位",
           isinstance(r2, dict) and "code" not in r2 and rd2.get("queryMode") == "TEXT"
           and len(it2) >= 1 and it2[0].get("id") == vec["jobJava"],
           "queryMode=%s top=%s score=%s" % (rd2.get("queryMode"), (it2[0] if it2 else {}).get("id"),
                                             (it2[0] if it2 else {}).get("score")))

    # city 过滤（使用合成设计职位的唯一城市，结果确定）
    r3 = ai_internal("POST", "/api/ai/matching/recommend", {
        "sourceType": "RESUME", "queryId": vec["resumeJava"], "targetType": "JOB", "topK": 10, "city": m8city})
    rd3 = r3 if isinstance(r3, dict) and "code" not in r3 else {}
    rd3 = rd3 if isinstance(rd3, dict) else {}
    it3 = rd3.get("items") or []
    ids3 = [it.get("id") for it in it3]
    record("K5 recommend city=%s 过滤 → 返回项均 city 一致、不含 java 职位（上海）、含设计职位" % m8city,
           isinstance(r3, dict) and "code" not in r3 and len(it3) >= 1
           and all(it.get("city") == m8city for it in it3)
           and vec["jobJava"] not in ids3 and vec["jobDesign"] in ids3,
           "items=%s" % [(it.get("id"), it.get("city"), it.get("score")) for it in it3[:6]])

    # 不存在 queryId 且无 queryText → NONE
    r4 = ai_internal("POST", "/api/ai/matching/recommend", {
        "sourceType": "RESUME", "queryId": vts + "-no-such", "targetType": "JOB", "topK": 5})
    rd4 = r4 if isinstance(r4, dict) and "code" not in r4 else {}
    rd4 = rd4 if isinstance(rd4, dict) else {}
    record("K6 recommend 不存在 queryId 且无 queryText → queryMode=NONE 且 items=[]",
           isinstance(r4, dict) and "code" not in r4 and rd4.get("queryMode") == "NONE"
           and (rd4.get("items") or []) == [],
           "queryMode=%s items=%s" % (rd4.get("queryMode"), rd4.get("items")))

    # remove 后不再命中
    rm = ai_internal("POST", "/api/ai/matching/embed/remove", {"type": "JOB", "ids": [vec["jobJava"]]})
    rmd = rm if isinstance(rm, dict) and "code" not in rm else {}
    rmd = rmd if isinstance(rmd, dict) else {}
    record("K7 POST embed/remove JOB java 职位 → deleted≥1",
           isinstance(rm, dict) and "code" not in rm and isinstance(rmd.get("deleted"), int)
           and rmd.get("deleted") >= 1,
           "deleted=%s" % rmd.get("deleted"))
    r5 = ai_internal("POST", "/api/ai/matching/recommend", {
        "sourceType": "RESUME", "queryId": vec["resumeJava"], "targetType": "JOB", "topK": 5})
    rd5 = r5 if isinstance(r5, dict) and "code" not in r5 else {}
    rd5 = rd5 if isinstance(rd5, dict) else {}
    it5 = rd5.get("items") or []
    record("K7a remove 后 recommend 不再命中 java 职位",
           isinstance(r5, dict) and "code" not in r5 and all(it.get("id") != vec["jobJava"] for it in it5),
           "ids=%s" % [it.get("id") for it in it5])

    # 业务链路：reindex → seeker 默认简历推荐 strategy=VECTOR_MATCH 且含本次发布职位
    ri = call("POST", "/api/job/admin/vectors/reindex", AT)
    rid_ = ri.get("data") if isinstance(ri, dict) and ri.get("code") == 0 else {}
    rid_ = rid_ if isinstance(rid_, dict) else {}
    record("K8 admin POST /api/job/admin/vectors/reindex → {total, embedded, failed}：total≥1 / embedded≥1 / failed=0",
           isinstance(ri, dict) and ri.get("code") == 0 and _is_int(rid_.get("total")) and rid_.get("total", 0) >= 1
           and _is_int(rid_.get("embedded")) and rid_.get("embedded", 0) >= 1 and rid_.get("failed") == 0,
           "resp=%s" % rid_)

    last_rec = {"info": "", "ids": [], "strategy": None, "code": None}

    def rec_ready():
        rr = call("GET", "/api/job/jobs/recommend?limit=10", SJ)
        dd = rr.get("data") if isinstance(rr, dict) and rr.get("code") == 0 else {}
        dd = dd if isinstance(dd, dict) else {}
        ids = [x.get("id") for x in (dd.get("items") or [])]
        last_rec["code"] = rr.get("code") if isinstance(rr, dict) else rr
        last_rec["strategy"] = dd.get("strategy")
        last_rec["ids"] = ids
        last_rec["info"] = "code=%s strategy=%s items=%s" % (
            last_rec["code"], dd.get("strategy"),
            [(x.get("id"), x.get("title")) for x in (dd.get("items") or [])][:10])
        if dd.get("strategy") == "VECTOR_MATCH" and dd.get("items"):
            return dd
        return None

    try:
        dd = poll(rec_ready, 20, 1.5, "recommend strategy=VECTOR_MATCH 且 items 非空")
    except AssertionError:
        dd = {}
    record("K9 seeker 默认简历（含 Java 技能）GET /api/job/jobs/recommend?limit=10 → strategy=VECTOR_MATCH 且 items 非空",
           isinstance(dd, dict) and dd.get("strategy") == "VECTOR_MATCH" and bool(dd.get("items")),
           "strategy=%s items=%s code=%s" % (last_rec["strategy"], last_rec["ids"], last_rec["code"]))
    record("K9a 推荐结果 items 含本次发布职位（job2 id=%s）" % jid,
           isinstance(dd, dict) and any(x.get("id") == jid for x in (dd.get("items") or [])),
           last_rec["info"])


# ===========================================================================
# L 中枢配额快照（HUB-06）
# ===========================================================================

def section_l(state):
    AT = state["AT"]
    r = call("GET", "/api/hub/admin/quota", AT)
    d = r.get("data") if isinstance(r, dict) and r.get("code") == 0 else None
    keys = ("maxTotal", "maxBatch", "activeTotal", "activeBatch", "waitingHigh", "waitingLow")
    okv = (isinstance(r, dict) and r.get("code") == 0 and isinstance(d, dict)
           and all(_is_int(d.get(k)) for k in keys)
           and d["maxTotal"] >= 1 and d["maxBatch"] >= 1
           and 0 <= d["activeTotal"] <= d["maxTotal"]
           and 0 <= d["activeBatch"] <= d["maxBatch"] and d["activeBatch"] <= d["activeTotal"]
           and d["waitingHigh"] >= 0 and d["waitingLow"] >= 0)
    record("L1 admin GET /api/hub/admin/quota → {maxTotal,maxBatch,activeTotal,activeBatch,waitingHigh,waitingLow} 数值类型与范围合理",
           okv, "code=%s data=%s" % (r.get("code") if isinstance(r, dict) else r, d))
    if state.get("LT"):
        check_code("L2 受限角色（无 log:view）GET /api/hub/admin/quota → 20003",
                   call("GET", "/api/hub/admin/quota", state["LT"]), 20003)
    if state.get("HT"):
        check_code("L3 HR 调 /api/hub/admin/quota → 20003",
                   call("GET", "/api/hub/admin/quota", state["HT"]), 20003)


# ===========================================================================
# G 网关限流（最后执行；NFR-04）
# ===========================================================================

def section_g(state):
    global AUTH_THROTTLE_ENABLED
    AUTH_THROTTLE_ENABLED = False
    print("  [G] 网关限流：连续错误密码登录直至出现 429（G 为脚本最后一步，不再发送任何业务请求）", flush=True)
    statuses = []
    first_429 = None
    first_codes = []
    for i in range(35):
        try:
            r = client.post(GW + "/api/user/auth/login", json={"phone": SUPER_PHONE, "password": "Wrong@123456"})
        except Exception as ex:
            record("G2 连续错误密码登录 → 出现 HTTP 429 且 body code=60002", False,
                   "第 %d 次请求异常: %s" % (i + 1, ex))
            return
        statuses.append(r.status_code)
        try:
            j = r.json()
        except Exception:
            j = {}
        if r.status_code == 429:
            first_429 = (i + 1, j)
            break
        first_codes.append(j.get("code"))
    record("G1 此前正常请求未触发限流（A–L 全程未出现 HTTP 429）",
           len(EARLY_429) == 0, "early429=%s" % EARLY_429[:5])
    body429 = first_429[1] if first_429 else {}
    record("G2 连续错误密码登录 → 出现 HTTP 429 且 body code=60002（「请求过于频繁，请稍后再试」、data=null）",
           first_429 is not None and isinstance(body429, dict) and body429.get("code") == 60002
           and "频繁" in str(body429.get("message") or "") and body429.get("data") is None,
           "第 %s 次触发；statuses=%s；body=%s" % (
               first_429[0] if first_429 else None,
               (statuses[:6] + ["..."] + statuses[-3:]) if len(statuses) > 10 else statuses,
               body429))
    record("G3 限流触发前错误密码登录均返回 20004（正常校验未被误拦）",
           len(first_codes) > 0 and all(c == 20004 for c in first_codes),
           "未限流响应数=%s codes=%s" % (len(first_codes), first_codes[:6]))
    print("  [G] 限流已触发：请 leader 清理 Redis 键 zpy:rl:*（例如 redis-cli --scan --pattern \"zpy:rl:*\" "
          "后逐个 DEL / xargs redis-cli DEL；或等待 60s 固定窗口过期）再复跑其他 E2E。", flush=True)


# ===========================================================================
# 清理（finally 中 best-effort 执行）
# ===========================================================================

def cleanup(state):
    at = state.get("AT")

    def _try(desc, fn):
        try:
            fn()
        except Exception as ex:
            print("  [cleanup] %s 忽略异常: %s" % (desc, ex), flush=True)

    # 通知偏好恢复全部开启
    if state.get("SE"):
        _try("恢复通知偏好 5 类全部开启", lambda: call("PUT", "/api/notify/preferences", state["SE"], {
            "items": [{"category": c, "enabled": True}
                      for c in ("APPLICATION", "OFFER", "MESSAGE", "COMPANY", "SYSTEM")]}))
    # 删除渠道
    if state.get("channel_id") and at:
        _try("删除渠道 id=%s" % state["channel_id"],
             lambda: call("DELETE", "/api/job/admin/channels/%s" % state["channel_id"], at))
    # 下线遗留测试职位（场景 I/J 的职位若仍 PUBLISHED）
    if state.get("HT"):
        for key in ("job_id", "job2_id"):
            jid = state.get(key)
            if jid:
                _try("下线测试职位 id=%s" % jid,
                     lambda jid=jid: call("POST", "/api/job/jobs/%s/offline" % jid, state["HT"]))
    # 移除企业成员
    if state.get("member_invited") and state.get("uidMem") and state.get("HT"):
        _try("移除企业成员 uid=%s" % state["uidMem"],
             lambda: call("DELETE", "/api/company/members/%s" % state["uidMem"], state["HT"]))
    # 清理合成向量（幂等）
    vec = state.get("vec_ids")
    if vec and at:
        _try("remove 合成 JOB 向量", lambda: ai_internal("POST", "/api/ai/matching/embed/remove", {
            "type": "JOB", "ids": [vec.get("jobJava"), vec.get("jobDesign")]}))
        _try("remove 合成 RESUME 向量", lambda: ai_internal("POST", "/api/ai/matching/embed/remove", {
            "type": "RESUME", "ids": [vec.get("resumeJava"), vec.get("resumeDesign")]}))
    if not at:
        return
    # 恢复风控配置默认值
    _try("恢复 risk-config 默认值", lambda: call(
        "PUT", "/api/user/admin/system/risk-config", at, {"sensitiveEnabled": True, "blockOnHigh": False}))
    for sid in state.get("sw_ids") or []:
        _try("删除敏感词 id=%s" % sid,
             lambda sid=sid: call("DELETE", "/api/user/admin/system/sensitive-words/%s" % sid, at))
    if state.get("dict_id"):
        _try("删除字典项 id=%s" % state["dict_id"],
             lambda: call("DELETE", "/api/user/admin/system/dicts/%s" % state["dict_id"], at))
    for ann_id in state.get("ann_ids") or []:
        _try("删除公告 id=%s" % ann_id,
             lambda ann_id=ann_id: call("DELETE", "/api/user/admin/system/announcements/%s" % ann_id, at))
    # 受限管理员改绑内置 AUDITOR → 删除自定义角色
    if state.get("role_id"):
        def _fix_role():
            roles = ok(call("GET", "/api/user/admin/roles", at), "cleanup roles")
            auditor = next((x for x in (roles or []) if x.get("code") == "AUDITOR"), None)
            if state.get("admin_id") and auditor:
                call("POST", "/api/user/admin/admins/%s/role" % state["admin_id"], at, {"roleId": auditor["id"]})
            call("DELETE", "/api/user/admin/roles/%s" % state["role_id"], at)
        _try("改绑并删除自定义角色 id=%s" % state["role_id"], _fix_role)
    if state.get("admin_id"):
        _try("禁用测试管理员 id=%s" % state["admin_id"],
             lambda: call("POST", "/api/user/admin/admins/%s/status" % state["admin_id"], at, {"status": "DISABLED"}))


# ===========================================================================
# 主流程
# ===========================================================================

def main():
    global TS, BASE7
    now_epoch = int(time.time())
    ts = str(now_epoch)[-7:]
    TS = ts
    BASE7 = int(ts.lstrip("0") or "0")
    state = {
        "ts": ts,
        "AT": None, "super_uid": None,
        "HT": None, "cid": None, "uidHr": None,
        # 账号手机号（前缀 + ts 派生，全部唯一）
        "pA": mk_phone("138", 1), "pA2": mk_phone("138", 21),
        "pB": mk_phone("138", 2), "pC": mk_phone("138", 3),
        "pMail": mk_phone("139", 4), "pMail2": mk_phone("139", 5), "pSms": mk_phone("139", 6),
        "pBrute": mk_phone("139", 9),
        "pReg": mk_phone("139", 7), "pReg2": mk_phone("139", 8),
        "pHr": mk_phone("137", 9), "pMember": mk_phone("137", 10), "pDraftHr": mk_phone("137", 11),
        "pAdmin": mk_phone("136", 12), "pE": mk_phone("135", 13),
        "pJ": mk_phone("135", 14), "pOtherHr": mk_phone("137", 15),
        # 清理登记
        "role_id": None, "admin_id": None, "dict_id": None, "ann_ids": [], "sw_ids": [],
        "channel_id": None, "job_id": None, "job2_id": None,
        "member_invited": False, "uidMem": None, "vec_ids": None,
        "SE": None, "SJ": None, "LT": None, "warn_reason": None, "audio_key": None,
    }
    print("===== M8 E2E 开始 ts=%s AT=%s =====" % (ts, time.strftime("%H:%M:%S")), flush=True)
    try:
        adm = ok(call("POST", "/api/user/auth/login", body={"phone": SUPER_PHONE, "password": SUPER_PWD}),
                 "超级管理员登录")
        state["AT"] = adm["token"]
        state["super_uid"] = adm["user"]["id"]
        record("0 超级管理员登录（经网关 18080）", adm["user"].get("role") == "ADMIN",
               "uid=%s role=%s" % (state["super_uid"], adm["user"].get("role")))
        section_a(state)
        section_b(state)
        section_c(state)
        section_d(state)
        section_e(state)
        section_f(state)
        section_h(state)
        section_i(state)
        section_j(state)
        section_k(state)
        section_l(state)
        section_g(state)
    finally:
        cleanup(state)


if __name__ == "__main__":
    try:
        main()
    except Exception as ex:
        record("E2E 中断", False, str(ex))
        traceback.print_exc()
    passed = sum(1 for _, okv, _ in RESULTS if okv)
    failed = [(n, i) for n, okv, i in RESULTS if not okv]
    print("\n===== M8 E2E 汇总：PASS %d / %d =====" % (passed, len(RESULTS)), flush=True)
    for n, i in failed:
        print("  FAIL: %s | %s" % (n, i), flush=True)
    print("[提示] 场景 G 会触发网关限流：请 leader 清理 Redis 键 zpy:rl:*（或等待 60s 窗口过期）后再复跑其他 E2E。",
          flush=True)
    sys.exit(0 if not failed else 1)
