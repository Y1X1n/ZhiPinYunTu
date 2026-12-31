#!/usr/bin/env python3
"""G1 E2E：权限守卫、动态撤权、知识/规则版本发布、向量检索与内外部安全边界（K01–K08）。
仅由 run_all_gj_e2e.py 在隔离栈中运行。请用 --only 选择阶段并补齐依赖。
"""
from __future__ import annotations

import os
import sys

import httpx

from gj_common import AssertCounter, GjClient, clients_from_context, load_demo_context


def main() -> int:
    ctx = load_demo_context()
    base = ctx["baseUrl"]
    company_id = int(ctx["companyId"])
    c = clients_from_context(ctx)
    hr, biz, interviewer, reviewer, biz_app, admin = (
        c["hr"], c["biz"], c["interviewer"], c["reviewer"], c["bizApprover"], c["admin"],
    )
    internal_token = os.environ.get("INTERNAL_TOKEN", "zpy-internal-dev-token")
    counter = AssertCounter()

    counter.section("K01 健康检查与业务角色上下文")
    pub = GjClient(base)
    r = pub.raw("GET", "/talent/health")
    counter.check(r.status_code == 200 and r.json().get("code") == 0, "健康检查公开可达", r.text[:120])

    for key, cli, expected_role in [
        ("hr", hr, "HR_MANAGER"), ("biz", biz, "BIZ_MANAGER"), ("interviewer", interviewer, "INTERVIEWER"),
        ("reviewer", reviewer, "REVIEWER"), ("bizApprover", biz_app, "BIZ_MANAGER"),
    ]:
        data = cli.data("GET", "/talent/me/context")
        counter.check(expected_role in (data.get("roles") or []), f"{key} roles 包含 {expected_role}", data)
        counter.check(bool(data.get("permissions")), f"{key} 权限列表非空")

    hr_ctx = hr.data("GET", "/talent/me/context")
    biz_ctx = biz.data("GET", "/talent/me/context")
    interviewer_ctx = interviewer.data("GET", "/talent/me/context")
    counter.check("inv:approve" in hr_ctx["permissions"], "王人力具备种子授予的 inv:approve")
    counter.check("inv:approve" not in interviewer_ctx["permissions"], "张面试无审批权限")
    counter.check("inv:view" not in interviewer_ctx["permissions"], "张面试默认无盘点查看权限")
    counter.check(biz_ctx["dataScope"] == "ORG_TREE" and len(biz_ctx["orgIds"]) > 0, "李投行数据范围为部门树")

    unauth = pub.raw("GET", "/talent/me/context")
    counter.check(unauth.status_code == 401 or unauth.json().get("code") == 20001, "未登录返回 401/20001")
    adm_ctx = admin.raw("GET", "/talent/me/context")
    counter.check(adm_ctx.json().get("code") == 20003, "ADMIN 顶层角色访问人才接口返回 20003 而非 20001（不误清登录态）", adm_ctx.text[:150])
    biz_no_perm = biz.raw("POST", "/talent/members/roles", body={"userId": biz_ctx["userId"], "roleCode": "INTERVIEWER"})
    counter.check(biz_no_perm.json().get("code") == 20003, "业务管理者无 member_manage 指派权限返回 20003")

    counter.section("K02 新成员邀请、业务角色指派与撤权立即生效")
    temp_phone = "13988009991"
    reg = GjClient(base).raw("POST", "/user/auth/register", body={
        "phone": temp_phone, "password": "Zpy@123456", "role": "HR", "nickname": "临时权限测试员",
    }).json()
    if reg.get("code") == 20006:
        temp_login = GjClient(base).raw("POST", "/user/auth/login", body={"phone": temp_phone, "password": "Zpy@123456"}).json()["data"]
    else:
        temp_login = reg["data"]
    temp_token = temp_login["token"]
    temp_uid = int(temp_login["user"]["id"])
    temp_client = GjClient(base, temp_token)

    r_inv_m = hr.raw("POST", "/company/members", body={"phone": temp_phone}).json()
    counter.check(r_inv_m.get("code") in (0, 30010), "临时成员加入企业或已是成员", r_inv_m.get("code"))
    r_pre = temp_client.raw("GET", "/talent/me/context")
    counter.check(r_pre.json().get("code") in (20003, 43001), "新成员未分配业务角色前访问 context 被拒", r_pre.text[:150])

    org_tree = hr.data("GET", "/talent/orgs/tree")
    def find_org(nodes, code):
        for n in nodes:
            if n.get("orgCode") == code:
                return int(n["id"])
            f = find_org(n.get("children") or [], code)
            if f:
                return f
        return None
    ib_id = find_org(org_tree, "IB")
    rs_id = find_org(org_tree, "RS")
    counter.check(ib_id is not None and rs_id is not None, "种子包含 IB 与 RS 部门")

    r_bad_scope = hr.call("POST", "/talent/members/roles", body={
        "userId": temp_uid, "roleCode": "BIZ_MANAGER", "scopeOrgId": None, "extraPermissions": [],
    }, expect_code=None)
    counter.check(r_bad_scope.get("code") == 43103, "BIZ_MANAGER 不指定部门返回 43103", r_bad_scope)

    pre_members = hr.data("GET", "/talent/members", params={"page": 1, "pageSize": 100})
    existing_itv = next((x for x in pre_members["items"] if int(x["userId"]) == temp_uid and x["roleCode"] == "INTERVIEWER" and x.get("scopeOrgId") is None), None)
    if existing_itv:
        created_role = hr.data("PUT", f"/talent/members/roles/{existing_itv['id']}", body={
            "scopeOrgId": None, "extraPermissions": [], "enabled": True, "expectedVersion": existing_itv["version"],
        })
    else:
        created_role = hr.data("POST", "/talent/members/roles", body={
            "userId": temp_uid, "roleCode": "INTERVIEWER", "scopeOrgId": None, "extraPermissions": [],
        })
    counter.check(created_role is not None, "指派（或重新启用）INTERVIEWER 成功")
    r_after_grant = temp_client.data("GET", "/talent/coach/scenarios")
    counter.check(isinstance(r_after_grant, list), "授予角色后立即可访问对练场景（无需重新登录）")

    members_page = hr.data("GET", "/talent/members", params={"page": 1, "pageSize": 100})
    role_row = next((x for x in members_page["items"] if int(x["userId"]) == temp_uid and x["roleCode"] == "INTERVIEWER"), None)
    counter.check(role_row is not None, "成员列表包含新指派角色行")
    if role_row:
        hr.data("PUT", f"/talent/members/roles/{role_row['id']}", body={
            "scopeOrgId": None, "extraPermissions": [], "enabled": False, "expectedVersion": role_row["version"],
        })
        r_revoked = temp_client.raw("GET", "/talent/coach/scenarios")
        counter.check(r_revoked.json().get("code") == 20003, "停用角色后立即失效（下一次请求即拒绝）", r_revoked.text[:150])

    counter.section("K03 知识库版本、草稿隔离、发布锁定与向量检索")
    pkgs = hr.data("GET", "/talent/kb/packages", params={"page": 1, "pageSize": 50})
    counter.check(pkgs["total"] >= 1 and len(pkgs["items"]) >= 1, "至少存在一个知识包")
    published_items = [p for p in pkgs["items"] if p["status"] == "PUBLISHED"]
    counter.check(len(published_items) >= 1, "种子包含已发布知识包")
    base_pkg = next((p for p in published_items if p.get("isDefault")), published_items[0])

    interviewer_pkgs = interviewer.data("GET", "/talent/kb/packages", params={"page": 1, "pageSize": 50})
    counter.check(all(p["status"] == "PUBLISHED" for p in interviewer_pkgs["items"]), "普通面试官不可见草稿知识包")

    draft_pkg = hr.data("POST", "/talent/kb/packages", body={
        "name": "E2E 测试知识草稿", "fromPackageId": base_pkg["id"], "remark": "由 e2e_talent_g1 创建",
    })
    counter.check(draft_pkg["status"] == "DRAFT", "复制知识包生成草稿")

    detail = hr.data("GET", f"/talent/kb/packages/{draft_pkg['id']}")
    items = detail.get("items") if isinstance(detail, dict) else None
    counter.check(isinstance(items, list) and len(items) > 0, "草稿包包含复制的知识条目", detail.keys() if isinstance(detail, dict) else detail)
    anchor_item = next((it for it in (items or []) if it["kbType"] == "ANCHOR"), (items or [None])[0])
    if anchor_item:
        edit_body = {
            "title": (anchor_item.get("title") or "条目")[:20] + "（E2E修订）",
            "content": anchor_item.get("content") or "测试内容",
            "structured": anchor_item.get("structured") or {},
            "jobFamily": anchor_item.get("jobFamily"),
            "dimensionCode": anchor_item.get("dimensionCode"),
            "enabled": True,
        }
        edited = hr.data("PUT", f"/talent/kb/items/{anchor_item['id']}", body=edit_body)
        counter.check(edited is not None, "草稿条目可修改并保存")

    preview = hr.data("POST", f"/talent/kb/packages/{draft_pkg['id']}/preview-search", body={
        "queryText": "个人行动 STAR 追问", "topK": 5,
    })
    counter.check(preview.get("items") is not None, "试检索返回结果列表")

    published_new = hr.data("POST", f"/talent/kb/packages/{draft_pkg['id']}/publish", body={"isDefault": False})
    counter.check(published_new.get("status") == "PUBLISHED", "满足校验的知识草稿成功发布")

    if anchor_item:
        r_locked = hr.call("PUT", f"/talent/kb/items/{anchor_item['id']}", body={"title": "再改", "content": "x", "structured": {}}, expect_code=None)
        counter.check(r_locked.get("code") == 43010, "已发布知识条目禁止原地修改（返回 43010）", r_locked)

    diff = hr.data("GET", f"/talent/kb/packages/{draft_pkg['id']}/diff/{base_pkg['id']}")
    counter.check(diff is not None, "知识包版本 diff 可查询")

    rebuild_vec = hr.data("POST", "/talent/kb/vector/rebuild", body={"packageId": int(draft_pkg["id"])})
    counter.check(rebuild_vec.get("itemCount", 0) > 0 and rebuild_vec.get("failedCount") == 0
                  and rebuild_vec.get("syncedCount") == rebuild_vec.get("itemCount"),
                  "知识包向量重灌全部真实写入 Milvus（failedCount=0 且 syncedCount=itemCount）", rebuild_vec)

    real_search = httpx.post(os.environ["GJ_AI_URL"]+"/api/ai/talent-kb/search",
                             headers={"X-Internal-Token": internal_token},
                             json={"companyId": company_id, "packageId": int(draft_pkg["id"]),
                                   "queryText": (anchor_item.get("title") or "个人行动 STAR")[:12], "topK": 5},
                             timeout=30)
    rs_json = real_search.json() if real_search.status_code == 200 else {}
    counter.check(real_search.status_code == 200 and rs_json.get("retrievalMode") == "VECTOR"
                  and len(rs_json.get("items") or []) >= 1,
                  "向量检索真实从 Milvus 召回到已发布条目（retrievalMode=VECTOR 且 items 非空）",
                  f"http={real_search.status_code} mode={rs_json.get('retrievalMode')} count={len(rs_json.get('items') or [])}")

    search_resp = httpx.post(os.environ["GJ_AI_URL"]+"/api/ai/talent-kb/search",
                             headers={"X-Internal-Token": internal_token},
                             json={"companyId": company_id, "packageId": int(base_pkg["id"]),
                                   "queryText": "尽职调查 追问", "kbTypes": ["STAR_METHOD", "COMPETENCY"], "topK": 3},
                             timeout=30)
    counter.check(search_resp.status_code == 200, "内部知识向量检索返回 200", search_resp.text[:200])
    if search_resp.status_code == 200:
        sj = search_resp.json()
        counter.check(sj.get("retrievalMode") in ("VECTOR", "DB_FALLBACK_NEEDED") and isinstance(sj.get("items"), list),
                      "知识检索如实标注 VECTOR 或 DB_FALLBACK_NEEDED", sj)

    counter.section("K04 规则配置参数校验、试跑与发布拦截")
    rule_list = hr.data("GET", "/talent/rules", params={"ruleSet": "COACH_SCORE"})
    counter.check(isinstance(rule_list, list) and len(rule_list) >= 1, "存在已发布 COACH_SCORE 规则配置")
    active_rule = next((r for r in rule_list if r.get("isActive")), rule_list[0] if rule_list else None)
    if active_rule:
        r_draft = hr.data("POST", "/talent/rules", body={"ruleSet": "COACH_SCORE", "fromConfigId": active_rule["id"]})
        cfg = r_draft.get("configJson") or active_rule.get("configJson")
        if isinstance(cfg, str):
            import json
            cfg = json.loads(cfg)
        cfg = dict(cfg or {})
        weights = dict(cfg.get("weights") or {})
        weights["COVERAGE"] = max(0.0, float(weights.get("COVERAGE", 25)) - 10.0)
        cfg["weights"] = weights
        upd = hr.call("PUT", f"/talent/rules/{r_draft['id']}", body={"configJson": cfg, "version": r_draft.get("version", 0)}, expect_code=None)
        if upd.get("code") == 0:
            pub_rule = hr.call("POST", f"/talent/rules/{r_draft['id']}/publish", body={"isActive": True}, expect_code=None)
            counter.check(pub_rule.get("code") != 0, "权重合计非 100% 时发布必须被拒绝", pub_rule)
        else:
            counter.check(upd.get("code") != 0, "非法权重在保存/发布阶段被拦截")
        trial = hr.call("POST", f"/talent/rules/{r_draft['id']}/trial-run", body={}, expect_code=None)
        counter.check(trial.get("code") == 0 and trial.get("data") is not None, "COACH_SCORE 规则试跑成功且不报错", trial)

    counter.section("K05 网关外部边界拦截与 AI 内部 Token 校验")
    private_paths = [
        "/api/talent/internal/coach-sessions/1/report-result",
        "/api/ai/coach/turn", "/api/ai/coach/evaluate",
        "/api/ai/talent-kb/embed", "/api/ai/talent-kb/remove", "/api/ai/talent-kb/search",
        "/api/ai/talent-insight/inventory", "/api/ai/talent-insight/development",
    ]
    for path in private_paths:
        r_no = pub.raw("POST", path, body={})
        counter.check(r_no.status_code == 403 and r_no.json().get("code") == 20003, f"无 token 经网关访问 {path} 返回 403", r_no.status_code)
        # 对 HR 业务网关统一走 raw url 以绕过 /api 前缀拼接差异
        full_r = hr.http.post(base + path, json={}, headers={"Authorization": f"Bearer {hr.token}"})
        counter.check(full_r.status_code == 403 and full_r.json().get("code") == 20003, f"带有效 JWT 经网关访问内部路径 {path} 仍返回 403", (full_r.status_code, full_r.text[:100]))

    for ai_path, req in [
        ("AI-CCH-01", "/api/ai/coach/turn"),
        ("AI-CCH-02", "/api/ai/coach/evaluate"),
        ("AI-KNB-01", "/api/ai/talent-kb/embed"),
        ("AI-KNB-02", "/api/ai/talent-kb/remove"),
        ("AI-KNB-03", "/api/ai/talent-kb/search"),
        ("AI-INV-01", "/api/ai/talent-insight/inventory"),
        ("AI-DVP-01", "/api/ai/talent-insight/development"),
    ]:
        direct = httpx.post(os.environ["GJ_AI_URL"] + req, json={}, timeout=15)
        counter.check(direct.status_code == 403, f"直连 AI {req} 无 X-Internal-Token 首先返回 403（而非 422）", direct.status_code)
        wrong = httpx.post(os.environ["GJ_AI_URL"] + req, json={}, headers={"X-Internal-Token": "wrong-token"}, timeout=15)
        counter.check(wrong.status_code == 403, f"直连 AI {req} 错误 Token 返回 403", wrong.status_code)

    counter.section("K06 跨角色越权矩阵")
    r_inv = interviewer.raw("GET", "/talent/inventory/batches")
    counter.check(r_inv.json().get("code") == 20003, "面试官访问盘点列表返回 20003")
    r_comp_batch = biz.raw("POST", "/talent/inventory/batches", body={"title": "越权全公司批次", "periodLabel": "2026H2", "scopeMode": "COMPANY"})
    counter.check(r_comp_batch.json().get("code") == 20003, "部门业务管理者建全公司批次返回 20003", r_comp_batch.text[:150])

    biz_batches = biz.data("GET", "/talent/inventory/batches", params={"page": 1, "pageSize": 50})
    allowed_orgs = set(int(x) for x in biz_ctx["orgIds"])
    for b in biz_batches.get("items", []):
        so = b.get("scopeOrgId")
        ok = (so is not None and int(so) in allowed_orgs)
        counter.check(ok, "业务管理者列表内不出现非管辖范围全公司/其他部门批次", b.get("batchNo"))

    pub.close()
    for cli in c.values():
        cli.close()
    return counter.summary("e2e_talent_g1_base")


if __name__ == "__main__":
    from gj_run import run_stage
    raise SystemExit(run_stage(main, 'g1'))
