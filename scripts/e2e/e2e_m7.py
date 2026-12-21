# -*- coding: utf-8 -*-
"""智聘云图 M7 E2E：管理端「用户与系统」补全。

覆盖：管理员登录与权限点目录 / 角色 CRUD 与校验 / 管理员账号与 RBAC 跨服务生效 /
数据字典 / 公告管理 / 风控规则 + 敏感词库 + 职位提交联动（40015 与合并审核结果）。

- 业务接口统一经网关 http://127.0.0.1:18080；内部接口（X-Internal-Token）直连 user-service http://127.0.0.1:8101。
- 唯一后缀 ts = str(int(time.time()))[-7:]，全部测试数据带后缀，避免重复运行冲突。
- 运行：ai-service/.venv/Scripts/python.exe scripts/e2e/e2e_m7.py
"""
import base64
import datetime
import sys
import time
import traceback
from urllib.parse import quote

import httpx

GW = "http://127.0.0.1:18080"
USER_DIRECT = "http://127.0.0.1:8101"
INTERNAL_TOKEN = "zpy-internal-dev-token"
SUPER_PHONE = "13800000000"
SUPER_PWD = "Admin@123456"
client = httpx.Client(timeout=180.0)
RESULTS = []
TZ8 = datetime.timezone(datetime.timedelta(hours=8))

# 1x1 合法 PNG（与 e2e_m3 相同）
PNG = base64.b64decode(
    "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mP8z8BQDwAEhQGAhKmMIQAAAABJRU5ErkJggg==")


def record(name, okv, info=""):
    RESULTS.append((name, bool(okv), info))
    print(("[PASS] " if okv else "[FAIL] ") + name + (" | " + str(info) if info else ""), flush=True)


def call(method, path, token=None, body=None, headers=None, base=GW, files=None, raw=False):
    h = dict(headers or {})
    if token:
        h["Authorization"] = "Bearer " + token
    r = client.request(method, base + path, json=body if files is None else None, headers=h, files=files)
    if raw:
        return r
    try:
        return r.json()
    except Exception:
        return {"code": -1, "message": "non-json http=%s body=%s" % (r.status_code, r.text[:200]), "data": None}


def ok(resp, name):
    if not isinstance(resp, dict) or resp.get("code") != 0:
        raise AssertionError("%s 失败: code=%s message=%s" % (
            name, resp.get("code") if isinstance(resp, dict) else resp,
            resp.get("message") if isinstance(resp, dict) else ""))
    return resp.get("data")


def check_code(name, resp, code, contains=None):
    """记录型断言：不抛异常，期望 resp.code == code（可选校验 message 包含片段）。"""
    actual = resp.get("code") if isinstance(resp, dict) else None
    msg = str(resp.get("message") or "") if isinstance(resp, dict) else ""
    okv = actual == code and (contains is None or contains in msg)
    record(name, okv, "期望 code=%s 实际 code=%s message=%s" % (code, actual, msg))
    return okv


def iso_plus(**kw):
    return (datetime.datetime.now(TZ8) + datetime.timedelta(**kw)).isoformat(timespec="seconds")


def internal_fetch(with_token=True, token_value=INTERNAL_TOKEN):
    """直连 user-service 8101 的内部接口（不经网关）。"""
    hdr = {"X-Internal-Token": token_value} if with_token else {}
    r = call("GET", "/api/user/internal/risk/sensitive-words", headers=hdr, base=USER_DIRECT, raw=True)
    try:
        body = r.json()
    except Exception:
        body = {}
    data = body.get("data") if isinstance(body, dict) else None
    return r.status_code, body, data


def cleanup(state):
    """best-effort：恢复风控配置默认值（sensitiveEnabled=true / blockOnHigh=false）并清理新增数据。"""
    at = state.get("AT")
    if not at:
        return

    def _try(desc, fn):
        try:
            fn()
        except Exception as ex:
            print("  [cleanup] %s 忽略异常: %s" % (desc, ex), flush=True)

    _try("恢复 risk-config 默认值", lambda: call(
        "PUT", "/api/user/admin/system/risk-config", at, {"sensitiveEnabled": True, "blockOnHigh": False}))
    if state.get("job_reviewing") and state.get("job_id"):
        _try("驳回测试职位（清理审核队列）", lambda: call(
            "POST", "/api/job/admin/reviews/%s/reject" % state["job_id"], at, {"reason": "M7 E2E 清理"}))
    for sid in state.get("sw_ids") or []:
        _try("删除敏感词 id=%s" % sid, lambda sid=sid: call("DELETE", "/api/user/admin/system/sensitive-words/%s" % sid, at))
    if state.get("dict_id"):
        _try("删除字典项 id=%s" % state["dict_id"], lambda: call("DELETE", "/api/user/admin/system/dicts/%s" % state["dict_id"], at))
    for ann_id in state.get("ann_ids") or []:
        _try("删除公告 id=%s" % ann_id, lambda ann_id=ann_id: call("DELETE", "/api/user/admin/system/announcements/%s" % ann_id, at))
    if state.get("role_id") and not state.get("role_deleted"):
        _try("删除自定义角色 id=%s" % state["role_id"], lambda: call("DELETE", "/api/user/admin/roles/%s" % state["role_id"], at))


def main():
    now_epoch = int(time.time())
    ts = str(now_epoch)[-7:]
    s8 = str(now_epoch)[-8:]
    s8_hr = str(now_epoch + 37)[-8:]
    state = {"AT": None, "role_id": None, "role_deleted": False, "dict_id": None,
             "ann_ids": [], "sw_ids": [], "job_id": None, "job_reviewing": False}
    try:
        # ================================================================ A 管理员登录与权限
        adm = ok(call("POST", "/api/user/auth/login", body={"phone": SUPER_PHONE, "password": SUPER_PWD}), "超级管理员登录")
        AT = adm["token"]
        state["AT"] = AT
        super_uid = adm["user"]["id"]
        record("A0 超级管理员登录（经网关 18080）", adm["user"].get("role") == "ADMIN",
               "uid=%s role=%s" % (super_uid, adm["user"].get("role")))

        me = ok(call("GET", "/api/user/admin/me", AT), "GET /api/user/admin/me")
        record("A1 /admin/me roleCode=SUPER_ADMIN 且 permissions 含 *",
               me.get("roleCode") == "SUPER_ADMIN" and "*" in (me.get("permissions") or []) and me.get("builtin") is True,
               "id=%s roleCode=%s roleName=%s builtin=%s permissions=%s" % (
                   me.get("id"), me.get("roleCode"), me.get("roleName"), me.get("builtin"), me.get("permissions")))

        perm_catalog = ok(call("GET", "/api/user/admin/roles/permissions", AT), "GET /api/user/admin/roles/permissions")
        perm_codes = [p.get("code") for p in (perm_catalog or [])]
        record("A2 权限点目录 10 项且含 admin:manage / system:manage",
               len(perm_catalog or []) == 10 and len(set(perm_codes)) == 10
               and "admin:manage" in perm_codes and "system:manage" in perm_codes
               and all(p.get("name") and p.get("group") for p in (perm_catalog or [])),
               "count=%s codes=%s" % (len(perm_catalog or []), perm_codes))

        roles = ok(call("GET", "/api/user/admin/roles", AT), "GET /api/user/admin/roles")
        builtin_roles = {r.get("code"): r for r in (roles or []) if r.get("builtin")}
        want_builtin = {"SUPER_ADMIN", "AUDITOR", "OPERATOR"}
        record("A3 角色列表含 3 个内置角色（SUPER_ADMIN/AUDITOR/OPERATOR，builtin=true）",
               want_builtin.issubset(set(builtin_roles.keys())) and len(builtin_roles) == 3
               and builtin_roles.get("SUPER_ADMIN", {}).get("permissions") == ["*"],
               "builtin=%s" % {c: r.get("name") for c, r in builtin_roles.items()})
        super_role = builtin_roles["SUPER_ADMIN"]
        auditor_role = builtin_roles["AUDITOR"]

        # ================================================================ B 角色 CRUD 与校验
        role_code = "M7AUDIT_" + ts
        role = ok(call("POST", "/api/user/admin/roles", AT, {
            "code": role_code, "name": "M7内容审核员", "description": "M7 E2E 自定义角色",
            "permissions": ["dashboard:view", "review:content"]}), "创建自定义角色")
        rid = role["id"]
        state["role_id"] = rid
        record("B0 POST 创建自定义角色（builtin=false、userCount=0）",
               role.get("code") == role_code and role.get("builtin") is False and role.get("userCount") == 0
               and set(role.get("permissions") or []) == {"dashboard:view", "review:content"},
               "id=%s code=%s permissions=%s builtin=%s userCount=%s" % (
                   rid, role.get("code"), role.get("permissions"), role.get("builtin"), role.get("userCount")))

        check_code("B1 重复 code → 21003",
                   call("POST", "/api/user/admin/roles", AT, {"code": role_code, "name": "重复编码角色", "permissions": ["dashboard:view"]}), 21003)
        check_code("B2 非法 code（小写）→ 10002",
                   call("POST", "/api/user/admin/roles", AT, {"code": "m7bad_" + ts, "name": "非法编码", "permissions": ["dashboard:view"]}), 10002)
        check_code("B3 非法 code（含空格）→ 10002",
                   call("POST", "/api/user/admin/roles", AT, {"code": "M7 BAD", "name": "非法编码", "permissions": ["dashboard:view"]}), 10002)
        check_code("B4 空 permissions → 10002",
                   call("POST", "/api/user/admin/roles", AT, {"code": "M7EMPTY_" + ts, "name": "空权限角色", "permissions": []}), 10002)
        check_code("B5 permissions 含 * → 10002",
                   call("POST", "/api/user/admin/roles", AT, {"code": "M7STAR_" + ts, "name": "星号权限角色", "permissions": ["*"]}), 10002)

        upd = ok(call("PUT", "/api/user/admin/roles/%s" % rid, AT, {
            "name": "M7内容审核员改", "description": "M7 E2E 更新描述",
            "permissions": ["dashboard:view", "review:content", "audit:company"]}), "PUT 修改角色")
        record("B6 PUT 修改 name/description/permissions（加 audit:company）",
               upd.get("name") == "M7内容审核员改" and upd.get("description") == "M7 E2E 更新描述"
               and set(upd.get("permissions") or []) == {"dashboard:view", "review:content", "audit:company"}
               and upd.get("code") == role_code and upd.get("builtin") is False,
               "name=%s description=%s permissions=%s" % (upd.get("name"), upd.get("description"), upd.get("permissions")))
        check_code("B6a PUT permissions 含 * → 10002",
                   call("PUT", "/api/user/admin/roles/%s" % rid, AT, {"permissions": ["*"]}), 10002)
        check_code("B6b PUT permissions 含未登记权限 → 10002",
                   call("PUT", "/api/user/admin/roles/%s" % rid, AT, {"permissions": ["no:such"]}), 10002)
        check_code("B7 PUT SUPER_ADMIN 角色 → 21004",
                   call("PUT", "/api/user/admin/roles/%s" % super_role["id"], AT, {"name": "试图修改超级管理员"}), 21004)
        check_code("B8 DELETE SUPER_ADMIN 角色 → 21004",
                   call("DELETE", "/api/user/admin/roles/%s" % super_role["id"], AT), 21004)
        check_code("B9 DELETE 不存在角色 → 21002",
                   call("DELETE", "/api/user/admin/roles/999999999", AT), 21002)

        # ================================================================ C 管理员账号与 RBAC 跨服务生效
        ok(call("PUT", "/api/user/admin/roles/%s" % rid, AT, {"permissions": ["dashboard:view", "review:content"]}),
           "重置自定义角色权限")
        record("C0 自定义角色权限重置为 [dashboard:view, review:content]（为 RBAC 验证准备）", True, role_code)

        adm_phone = "137" + s8  # 11 位手机号
        pwd1 = "Adm@123456"
        pwd2 = "Adm@654321"
        acc = ok(call("POST", "/api/user/admin/admins", AT, {
            "phone": adm_phone, "nickname": "M7管理员" + ts, "password": pwd1, "roleId": rid}), "创建管理员账号")
        aid = acc["id"]
        record("C1 创建管理员账号（绑定自定义角色，响应无 passwordHash）",
               acc.get("phone") == adm_phone and acc.get("roleId") == rid and acc.get("roleCode") == role_code
               and acc.get("status") == "ACTIVE" and acc.get("builtin") is False
               and "passwordHash" not in acc and "password" not in acc,
               "id=%s phone=%s roleCode=%s builtin=%s keys=%s" % (
                   aid, acc.get("phone"), acc.get("roleCode"), acc.get("builtin"), sorted(acc.keys())))
        check_code("C1a 重复手机号创建管理员 → 20006",
                   call("POST", "/api/user/admin/admins", AT, {
                       "phone": adm_phone, "nickname": "重复手机号", "password": pwd1, "roleId": rid}), 20006)

        alist = ok(call("GET", "/api/user/admin/admins?keyword=%s&page=1&pageSize=10" % adm_phone, AT), "管理员列表")
        aitem = next((x for x in (alist.get("items") or []) if x.get("id") == aid), None)
        record("C2 GET /admin/admins?keyword 可查到且响应无 passwordHash",
               aitem is not None and aitem.get("roleCode") == role_code and "passwordhash" not in str(alist).lower(),
               "total=%s item=%s" % (alist.get("total"), aitem))

        login1 = ok(call("POST", "/api/user/auth/login", body={"phone": adm_phone, "password": pwd1}), "新管理员登录")
        NT1 = login1["token"]
        nme = ok(call("GET", "/api/user/admin/me", NT1), "新管理员 /admin/me")
        record("C3 新管理员 /me permissions=自定义角色权限",
               set(nme.get("permissions") or []) == {"dashboard:view", "review:content"}
               and "*" not in (nme.get("permissions") or [])
               and nme.get("roleCode") == role_code and nme.get("roleId") == rid,
               "roleCode=%s permissions=%s" % (nme.get("roleCode"), nme.get("permissions")))

        check_code("C4 有权限接口：GET /api/job/admin/reviews?pageSize=1 → code 0",
                   call("GET", "/api/job/admin/reviews?pageSize=1", NT1), 0)
        check_code("C5 无权限：GET /api/company/admin/audits → 20003（无权限访问该功能）",
                   call("GET", "/api/company/admin/audits?page=1&pageSize=1", NT1), 20003, "无权限访问该功能")
        check_code("C6 无权限：GET /api/user/admin/users → 20003",
                   call("GET", "/api/user/admin/users?pageSize=1", NT1), 20003, "无权限访问该功能")
        check_code("C7 无权限：GET /api/user/admin/system/risk-config → 20003",
                   call("GET", "/api/user/admin/system/risk-config", NT1), 20003, "无权限访问该功能")
        check_code("C8 无权限：POST /api/analytics/admin/insight → 20003",
                   call("POST", "/api/analytics/admin/insight", NT1), 20003, "无权限访问该功能")

        ok(call("PUT", "/api/user/admin/roles/%s" % rid, AT,
                {"permissions": ["dashboard:view", "review:content", "audit:company"]}), "给角色补上 audit:company")
        check_code("C9 角色补权限后旧 token 仍 20003（JWT 无状态）",
                   call("GET", "/api/company/admin/audits?page=1&pageSize=1", NT1), 20003, "无权限访问该功能")
        login2 = ok(call("POST", "/api/user/auth/login", body={"phone": adm_phone, "password": pwd1}), "新管理员重新登录")
        NT2 = login2["token"]
        check_code("C10 重新登录后 GET /api/company/admin/audits → code 0",
                   call("GET", "/api/company/admin/audits?page=1&pageSize=1", NT2), 0)

        dis = ok(call("POST", "/api/user/admin/admins/%s/status" % aid, AT, {"status": "DISABLED"}), "禁用管理员")
        record("C11 禁用管理员 → status=DISABLED", dis.get("status") == "DISABLED", "status=%s" % dis.get("status"))
        check_code("C12 禁用后登录 → 20005",
                   call("POST", "/api/user/auth/login", body={"phone": adm_phone, "password": pwd1}), 20005)
        ena = ok(call("POST", "/api/user/admin/admins/%s/status" % aid, AT, {"status": "ACTIVE"}), "恢复管理员")
        record("C13 恢复 ACTIVE", ena.get("status") == "ACTIVE", "status=%s" % ena.get("status"))
        login3 = ok(call("POST", "/api/user/auth/login", body={"phone": adm_phone, "password": pwd1}), "恢复后登录")
        record("C14 恢复后可登录", bool(login3.get("token")), "uid=%s" % login3["user"].get("id"))

        ok(call("POST", "/api/user/admin/admins/%s/reset-password" % aid, AT, {"newPassword": pwd2}), "重置密码")
        check_code("C15 重置密码后旧密码登录 → 20004",
                   call("POST", "/api/user/auth/login", body={"phone": adm_phone, "password": pwd1}), 20004)
        login4 = ok(call("POST", "/api/user/auth/login", body={"phone": adm_phone, "password": pwd2}), "新密码登录")
        record("C16 重置密码后新密码登录成功", login4["user"].get("phone") == adm_phone, "uid=%s" % login4["user"].get("id"))

        check_code("C17 super admin 对自己禁用 → 21006",
                   call("POST", "/api/user/admin/admins/%s/status" % super_uid, AT, {"status": "DISABLED"}), 21006)
        check_code("C18 SUPER_ADMIN 账号(id=1) 修改角色 → 21006",
                   call("POST", "/api/user/admin/admins/1/role", AT, {"roleId": rid}), 21006)

        ok(call("PUT", "/api/user/admin/roles/%s" % rid, AT,
                {"permissions": ["dashboard:view", "review:content", "audit:company", "admin:manage"]}),
           "给自定义角色加 admin:manage")
        login5 = ok(call("POST", "/api/user/auth/login", body={"phone": adm_phone, "password": pwd2}),
                    "新管理员再登录（含 admin:manage）")
        NT5 = login5["token"]
        check_code("C19 新管理员（admin:manage）重置 id=1 密码 → 21006",
                   call("POST", "/api/user/admin/admins/1/reset-password", NT5, {"newPassword": "Hack@123456"}), 21006)
        check_code("C20 新管理员（admin:manage）禁用 id=1（SUPER_ADMIN 账号）→ 21006",
                   call("POST", "/api/user/admin/admins/1/status", NT5, {"status": "DISABLED"}), 21006)
        check_code("C21 新管理员（admin:manage）修改 id=1 角色 → 21006",
                   call("POST", "/api/user/admin/admins/1/role", NT5, {"roleId": rid}), 21006)
        check_code("C22 删除被引用角色 → 21005",
                   call("DELETE", "/api/user/admin/roles/%s" % rid, AT), 21005)

        reb = ok(call("POST", "/api/user/admin/admins/%s/role" % aid, AT, {"roleId": auditor_role["id"]}), "管理员改绑内置角色")
        record("C23 管理员改绑内置 AUDITOR 角色",
               reb.get("roleId") == auditor_role["id"] and reb.get("roleCode") == "AUDITOR" and reb.get("builtin") is True,
               "roleId=%s roleCode=%s builtin=%s" % (reb.get("roleId"), reb.get("roleCode"), reb.get("builtin")))
        drole = call("DELETE", "/api/user/admin/roles/%s" % rid, AT)
        record("C24 改绑后删除自定义角色成功（data=null）",
               drole.get("code") == 0 and drole.get("data") is None,
               "code=%s data=%s" % (drole.get("code"), drole.get("data")))
        if drole.get("code") == 0:
            state["role_deleted"] = True

        # ================================================================ D 数据字典
        dicts = ok(call("GET", "/api/user/admin/system/dicts", AT), "GET 字典总览")
        types = dicts.get("types") or []
        items = dicts.get("items") or []
        type_codes = [t.get("type") for t in types]
        record("D1 字典 types=5 且种子 items 含 job_category「技术」、city「上海」",
               len(types) == 5 and set(type_codes) == {"job_category", "industry", "city", "education", "experience"}
               and any(i.get("type") == "job_category" and i.get("label") == "技术" and i.get("enabled") is True for i in items)
               and any(i.get("type") == "city" and i.get("label") == "上海" and i.get("enabled") is True for i in items),
               "types=%s items=%s" % (type_codes, len(items)))
        check_code("D1a 字典查询非法 type → 10002",
                   call("GET", "/api/user/admin/system/dicts?type=not_a_type", AT), 10002)

        city_a = "测试城" + ts
        city_b = "测试城B" + ts
        d_item = ok(call("POST", "/api/user/admin/system/dicts", AT, {"type": "city", "label": city_a}), "新增城市字典项")
        did = d_item["id"]
        state["dict_id"] = did
        pub = ok(call("GET", "/api/user/dicts"), "公开字典（无 token）")
        record("D2 新增 city「%s」→ 公开 /api/user/dicts 可见（无需 token）" % city_a,
               city_a in (pub.get("city") or []) and d_item.get("enabled") is True and d_item.get("type") == "city",
               "id=%s cityCount=%s" % (did, len(pub.get("city") or [])))
        check_code("D3 重复 label → 10002（该字典项已存在）",
                   call("POST", "/api/user/admin/system/dicts", AT, {"type": "city", "label": city_a}), 10002, "该字典项已存在")

        put1 = ok(call("PUT", "/api/user/admin/system/dicts/%s" % did, AT, {"label": city_b, "enabled": False}), "PUT 改名并停用")
        pub2 = ok(call("GET", "/api/user/dicts"), "公开字典2")
        record("D4 改名「%s」且 enabled=false → 公开接口不再含它" % city_b,
               put1.get("label") == city_b and put1.get("enabled") is False
               and city_b not in (pub2.get("city") or []) and city_a not in (pub2.get("city") or []),
               "label=%s enabled=%s" % (put1.get("label"), put1.get("enabled")))

        put2 = ok(call("PUT", "/api/user/admin/system/dicts/%s" % did, AT, {"enabled": True, "sortOrder": 999}), "恢复启用并改 sortOrder")
        pub3 = ok(call("GET", "/api/user/dicts"), "公开字典3")
        city_list = pub3.get("city") or []
        record("D5 恢复 enabled=true + sortOrder=999 → 公开可见且排在最后",
               put2.get("enabled") is True and put2.get("sortOrder") == 999
               and city_b in city_list and len(city_list) > 0 and city_list[-1] == city_b,
               "sortOrder=%s last=%s" % (put2.get("sortOrder"), city_list[-1] if city_list else None))

        dl = call("DELETE", "/api/user/admin/system/dicts/%s" % did, AT)
        if dl.get("code") == 0:
            state["dict_id"] = None
        pub4 = ok(call("GET", "/api/user/dicts"), "公开字典4")
        record("D6 DELETE → 公开消失（data=null）",
               dl.get("code") == 0 and dl.get("data") is None and city_b not in (pub4.get("city") or []),
               "code=%s" % dl.get("code"))
        check_code("D7 DELETE 不存在字典项 → 21007",
                   call("DELETE", "/api/user/admin/system/dicts/999999999", AT), 21007)
        check_code("D8 POST 非法 type → 10002",
                   call("POST", "/api/user/admin/system/dicts", AT, {"type": "not_a_type", "label": "X" + ts}), 10002)

        # ================================================================ E 公告管理
        a1 = ok(call("POST", "/api/user/admin/system/announcements", AT, {
            "title": "M7公告" + ts, "content": "M7 E2E 公告内容", "type": "NOTICE",
            "enabled": True, "sortOrder": 2}), "创建公告")
        a2 = ok(call("POST", "/api/user/admin/system/announcements", AT, {
            "title": "M7横幅" + ts, "content": "M7 E2E 横幅内容", "type": "BANNER",
            "enabled": True, "sortOrder": 1, "linkUrl": "https://example.com/m7-" + ts}), "创建横幅")
        a3 = ok(call("POST", "/api/user/admin/system/announcements", AT, {
            "title": "M7未生效公告" + ts, "content": "M7 E2E 未到生效期", "type": "NOTICE",
            "enabled": True, "sortOrder": 0, "startAt": iso_plus(days=1)}), "创建未生效公告")
        ann_ids = [a1["id"], a2["id"], a3["id"]]
        state["ann_ids"] = list(ann_ids)
        record("E0 POST 新建 公告(NOTICE,2) / 横幅(BANNER,1) / 未到生效期(NOTICE,startAt=明天)",
               a1.get("type") == "NOTICE" and a1.get("enabled") is True and a1.get("sortOrder") == 2
               and a2.get("type") == "BANNER" and a2.get("sortOrder") == 1 and a2.get("linkUrl", "").startswith("https://")
               and a3.get("startAt") is not None,
               "ids=%s types=%s sortOrders=%s" % (ann_ids, [a1.get("type"), a2.get("type"), a3.get("type")],
                                                 [a1.get("sortOrder"), a2.get("sortOrder"), a3.get("sortOrder")]))

        active = ok(call("GET", "/api/user/announcements/active"), "公开生效公告")
        act_ids = [x.get("id") for x in (active or [])]
        active_ok = a1["id"] in act_ids and a2["id"] in act_ids and a3["id"] not in act_ids
        order_ok = active_ok and act_ids.index(a2["id"]) < act_ids.index(a1["id"])
        record("E1 公开 active：含公告+横幅、不含未生效，且 sortOrder 小者在前", order_ok,
               "activeIds=%s (a2=%s 在 a1=%s 之前=%s)" % (act_ids, a2["id"], a1["id"], order_ok))

        al = ok(call("GET", "/api/user/admin/system/announcements?keyword=%s&page=1&pageSize=20" % ts, AT), "管理端公告列表")
        al_ids = {x.get("id") for x in (al.get("items") or [])}
        record("E2 管理端公告列表 keyword 查到 3 条",
               (al.get("total") or 0) >= 3 and all(i in al_ids for i in ann_ids),
               "total=%s" % al.get("total"))

        off = ok(call("PUT", "/api/user/admin/system/announcements/%s" % a1["id"], AT, {
            "title": a1["title"], "content": a1["content"], "type": "NOTICE",
            "enabled": False, "sortOrder": 2}), "公告下线（PUT enabled=false）")
        active2 = ok(call("GET", "/api/user/announcements/active"), "公开生效公告2")
        act_ids2 = [x.get("id") for x in (active2 or [])]
        record("E3 公告 enabled=false 下线 → 公开 active 消失（横幅仍在）",
               off.get("enabled") is False and a1["id"] not in act_ids2 and a2["id"] in act_ids2,
               "enabled=%s activeIds=%s" % (off.get("enabled"), act_ids2))

        check_code("E4 非法 linkUrl（ftp://x）→ 10002",
                   call("POST", "/api/user/admin/system/announcements", AT, {
                       "title": "M7非法链接" + ts, "content": "x", "type": "NOTICE", "linkUrl": "ftp://x"}), 10002)
        t_eq = iso_plus(days=2)
        check_code("E5 endAt<=startAt → 10002（结束时间必须晚于开始时间）",
                   call("POST", "/api/user/admin/system/announcements", AT, {
                       "title": "M7非法时间" + ts, "content": "x", "type": "NOTICE",
                       "startAt": t_eq, "endAt": t_eq}), 10002, "结束时间必须晚于开始时间")

        dels = [call("DELETE", "/api/user/admin/system/announcements/%s" % i, AT) for i in ann_ids]
        state["ann_ids"] = [i for i, x in zip(ann_ids, dels) if x.get("code") != 0]
        record("E6 DELETE 清理三条公告（data=null）",
               all(x.get("code") == 0 and x.get("data") is None for x in dels),
               "codes=%s" % [x.get("code") for x in dels])
        active3 = ok(call("GET", "/api/user/announcements/active"), "公开生效公告3")
        act_ids3 = [x.get("id") for x in (active3 or [])]
        record("E7 清理后公开 active 不再含测试公告", all(i not in act_ids3 for i in ann_ids),
               "activeIds=%s" % act_ids3)
        check_code("E8 DELETE 不存在公告 → 21007",
                   call("DELETE", "/api/user/admin/system/announcements/999999999", AT), 21007)

        # ================================================================ F 风控规则 + 敏感词 + 职位提交联动
        rc = ok(call("GET", "/api/user/admin/system/risk-config", AT), "GET risk-config")
        record("F1 risk-config 默认含 sensitiveEnabled / blockOnHigh 布尔与 updatedAt",
               isinstance(rc.get("sensitiveEnabled"), bool) and isinstance(rc.get("blockOnHigh"), bool)
               and bool(rc.get("updatedAt")),
               "sensitiveEnabled=%s blockOnHigh=%s updatedAt=%s" % (
                   rc.get("sensitiveEnabled"), rc.get("blockOnHigh"), rc.get("updatedAt")))

        seed = ok(call("GET", "/api/user/admin/system/sensitive-words?keyword=%s&page=1&pageSize=20" % quote("刷单兼职"), AT),
                  "GET 敏感词（种子）")
        record("F2 敏感词库含种子词「刷单兼职」",
               any(x.get("word") == "刷单兼职" for x in (seed.get("items") or [])),
               "total=%s words=%s" % (seed.get("total"), [x.get("word") for x in (seed.get("items") or [])][:5]))

        SW = "M7敏感词" + ts
        sw = ok(call("POST", "/api/user/admin/system/sensitive-words", AT,
                     {"word": SW, "category": "违禁词", "level": "HIGH"}), "新增敏感词")
        SW_ID = sw["id"]
        state["sw_ids"].append(SW_ID)
        record("F3 新增敏感词（level=HIGH、category=违禁词、enabled=true）",
               sw.get("word") == SW and sw.get("level") == "HIGH" and sw.get("category") == "违禁词" and sw.get("enabled") is True,
               "id=%s word=%s" % (SW_ID, sw.get("word")))
        check_code("F4 重复敏感词（精确）→ 10002（敏感词已存在）",
                   call("POST", "/api/user/admin/system/sensitive-words", AT, {"word": SW, "level": "HIGH"}), 10002, "敏感词已存在")
        check_code("F5 重复敏感词（大小写不敏感）→ 10002",
                   call("POST", "/api/user/admin/system/sensitive-words", AT, {"word": "m7敏感词" + ts, "level": "LOW"}), 10002, "敏感词已存在")

        w1 = "M7批量词A" + ts
        w2 = "M7批量词B" + ts
        batch = ok(call("POST", "/api/user/admin/system/sensitive-words/batch", AT,
                        {"words": [w1, w2, w1, ""], "level": "MEDIUM"}), "批量新增敏感词")
        record("F6 批量新增 {w1,w2,w1,\"\"} → created=2、skipped≥1",
               isinstance(batch, dict) and batch.get("created") == 2 and (batch.get("skipped") or 0) >= 1,
               "resp=%s" % batch)

        wl1 = ok(call("GET", "/api/user/admin/system/sensitive-words?keyword=%s&page=1&pageSize=20" % quote(w1), AT), "查询 w1")
        w1_item = next((x for x in (wl1.get("items") or []) if x.get("word") == w1), None)
        wl2 = ok(call("GET", "/api/user/admin/system/sensitive-words?keyword=%s&page=1&pageSize=20" % quote(w2), AT), "查询 w2")
        w2_item = next((x for x in (wl2.get("items") or []) if x.get("word") == w2), None)
        if w1_item:
            state["sw_ids"].append(w1_item["id"])
        if w2_item:
            state["sw_ids"].append(w2_item["id"])
        record("F6a 批量新增的 w1/w2 可查询到且 level=MEDIUM",
               w1_item is not None and w2_item is not None
               and w1_item.get("level") == "MEDIUM" and w2_item.get("level") == "MEDIUM",
               "w1Id=%s w2Id=%s" % ((w1_item or {}).get("id"), (w2_item or {}).get("id")))

        st_i, body_i, data_i = internal_fetch()
        words_i = [x.get("word") for x in ((data_i or {}).get("words") or []) if isinstance(x, dict)]
        word_set = set(words_i)
        record("F7 内部接口直连 8101（带 X-Internal-Token）返回新增词与批量词",
               st_i == 200 and isinstance(body_i, dict) and body_i.get("code") == 0
               and SW in word_set and w1 in word_set
               and isinstance((data_i or {}).get("sensitiveEnabled"), bool)
               and isinstance((data_i or {}).get("blockOnHigh"), bool),
               "http=%s words=%s config=(%s,%s)" % (
                   st_i, len(words_i), (data_i or {}).get("sensitiveEnabled"), (data_i or {}).get("blockOnHigh")))
        st_n, body_n, _ = internal_fetch(with_token=False)
        record("F8 无内部 token 直连 8101 → 403 / 20003",
               st_n == 403 or (isinstance(body_n, dict) and body_n.get("code") == 20003),
               "http=%s code=%s" % (st_n, body_n.get("code") if isinstance(body_n, dict) else None))

        if w1_item:
            wd = ok(call("PUT", "/api/user/admin/system/sensitive-words/%s" % w1_item["id"], AT, {"enabled": False}), "停用 w1")
            _, _, data_i2 = internal_fetch()
            word_set2 = {x.get("word") for x in ((data_i2 or {}).get("words") or []) if isinstance(x, dict)}
            record("F9 停用 w1 后内部接口不再返回，SW 仍返回",
                   wd.get("enabled") is False and w1 not in word_set2 and SW in word_set2,
                   "enabled=%s w1In=%s SWIn=%s count=%s" % (wd.get("enabled"), w1 in word_set2, SW in word_set2, len(word_set2)))
        else:
            record("F9 停用 w1 后内部接口不再返回，SW 仍返回", False, "w1 未查到 id，无法停用")

        check_code("F10 PUT risk-config 缺字段 → 10002",
                   call("PUT", "/api/user/admin/system/risk-config", AT, {"sensitiveEnabled": True}), 10002)
        put_rc = ok(call("PUT", "/api/user/admin/system/risk-config", AT,
                         {"sensitiveEnabled": True, "blockOnHigh": True}), "PUT risk-config true/true")
        back_rc = ok(call("GET", "/api/user/admin/system/risk-config", AT), "回读 risk-config")
        record("F11 PUT risk-config {sensitiveEnabled:true, blockOnHigh:true} → 回读一致",
               put_rc.get("sensitiveEnabled") is True and put_rc.get("blockOnHigh") is True
               and back_rc.get("sensitiveEnabled") is True and back_rc.get("blockOnHigh") is True,
               "readback=%s" % {k: back_rc.get(k) for k in ("sensitiveEnabled", "blockOnHigh")})

        # 真实链路：注册 HR → 企业入驻（PUT mine / 上传 PNG / 提交 / 审核通过）→ 含敏感词职位提交
        hr_phone = "139" + s8_hr
        hr = ok(call("POST", "/api/user/auth/register", body={
            "phone": hr_phone, "password": "Passw0rd!23", "role": "HR", "nickname": "M7HR" + ts}), "注册 HR")
        HT = hr["token"]
        co = {"name": "M7验收科技有限公司-" + ts, "creditCode": "91310000MA7TEST" + ts,
              "industry": "互联网", "scale": "100-499人", "city": "上海",
              "address": "上海市浦东新区张江路 1 号", "description": "M7 E2E 验收企业"}
        ok(call("PUT", "/api/company/companies/mine", HT, co), "PUT 企业资料")
        up = ok(call("POST", "/api/company/files", HT, files={"file": ("lic.png", PNG, "image/png")}), "上传资质 PNG")
        co["qualFiles"] = [{"fileKey": up["fileKey"], "fileName": up["fileName"]}]
        ok(call("PUT", "/api/company/companies/mine", HT, co), "PUT 企业资质")
        comp = ok(call("POST", "/api/company/companies/mine/submit", HT), "企业提交认证")
        cid = comp["id"]
        ok(call("POST", "/api/company/admin/audits/%s/approve" % cid, AT), "企业审核通过")
        record("F12 注册 HR → 企业入驻（PUT mine / 上传 PNG / 提交）→ 审核通过", True,
               "hrUid=%s companyId=%s" % (hr["user"]["id"], cid))

        jb = {"title": "M7敏感词提交测试-" + ts, "category": "技术", "city": "上海", "workType": "FULL_TIME",
              "salaryMin": 20000, "salaryMax": 30000, "experience": "3-5年", "education": "本科", "headcount": 1}
        job = ok(call("POST", "/api/job/jobs", HT, jb), "HR 创建职位")
        jid = job["id"]
        state["job_id"] = jid
        jb.update({
            "description": "M7 风控联动验证：本岗位描述包含 " + SW + " 字样，其余为正常的 Java 后端开发职责说明。",
            "profile": {"skills": ["Java", "Spring Boot"],
                        "dimensions": [{"name": "专业能力", "weight": 1.0, "requirement": "熟悉Java"}],
                        "summary": "M7 风控联动测试"}})
        ok(call("PUT", "/api/job/jobs/%s" % jid, HT, jb), "HR 更新职位描述（含敏感词）")

        sub1 = call("POST", "/api/job/jobs/%s/submit" % jid, HT)
        check_code("F13 blockOnHigh=true 提交含 HIGH 敏感词职位 → 40015（消息含敏感词）", sub1, 40015, SW)
        mg = ok(call("GET", "/api/job/jobs/%s/manage" % jid, HT), "HR manage 职位")
        record("F14 40015 后职位仍 DRAFT 且未写 review（未调 AI）",
               mg.get("status") == "DRAFT" and mg.get("review") is None,
               "status=%s review=%s" % (mg.get("status"), mg.get("review")))

        ok(call("PUT", "/api/user/admin/system/risk-config", AT,
                {"sensitiveEnabled": True, "blockOnHigh": False}), "PUT risk-config blockOnHigh=false")
        sub2 = ok(call("POST", "/api/job/jobs/%s/submit" % jid, HT), "再次 submit（blockOnHigh=false）")
        if sub2.get("status") == "REVIEWING":
            state["job_reviewing"] = True
        rev = sub2.get("review") or {}
        hit_items = rev.get("hitItems") or []
        hit_keywords = []
        for it in hit_items:
            if isinstance(it, dict):
                hit_keywords.append(str(it.get("keyword") or ""))
            else:
                hit_keywords.append(str(it))
        hit_local = next((it for it in hit_items
                          if isinstance(it, dict) and str(it.get("keyword") or "").lower() == SW.lower()), None)
        record("F15 blockOnHigh=false 再次提交 → REVIEWING，review.riskLevel=HIGH 且 hitItems 含本地敏感词",
               sub2.get("status") == "REVIEWING" and rev.get("riskLevel") == "HIGH" and hit_local is not None,
               "status=%s riskLevel=%s hitKeywords=%s localItem=%s summary=%s" % (
                   sub2.get("status"), rev.get("riskLevel"), hit_keywords, hit_local, (rev.get("summary") or "")[:80]))
        mg2 = ok(call("GET", "/api/job/jobs/%s/manage" % jid, HT), "HR manage 职位2")
        record("F16 GET /api/job/jobs/{id}/manage 状态 REVIEWING", mg2.get("status") == "REVIEWING",
               "status=%s" % mg2.get("status"))

        q = call("GET", "/api/job/admin/reviews?status=REVIEWING&page=1&pageSize=50&keyword=%s" % quote(jb["title"]), AT)
        qdata = q.get("data") or {}
        qitem = next((x for x in (qdata.get("items") or []) if x.get("jobId") == jid), None)
        q_hits = []
        for it in ((qitem or {}).get("hitItems") or []):
            q_hits.append(str(it.get("keyword") or "") if isinstance(it, dict) else str(it))
        record("F17 管理端审核队列含该职位且 riskLevel=HIGH、hitItems 含本地敏感词",
               q.get("code") == 0 and qitem is not None and qitem.get("riskLevel") == "HIGH"
               and any(k.lower() == SW.lower() for k in q_hits),
               "found=%s riskLevel=%s hitKeywords=%s" % (qitem is not None, (qitem or {}).get("riskLevel"), q_hits))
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
    print("\n===== M7 E2E 汇总：PASS %d / %d =====" % (passed, len(RESULTS)))
    for n, i in failed:
        print("  FAIL: %s | %s" % (n, i))
    sys.exit(0 if not failed else 1)
