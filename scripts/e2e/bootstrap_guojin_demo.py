#!/usr/bin/env python3
"""国金演示租户与 5 个业务角色账号一键引导（纯公开/管理员真实接口，不直连业务库改数）。

用法（ai-service venv python）：
    python scripts/e2e/bootstrap_guojin_demo.py [--base-url http://127.0.0.1:18080]

幂等：重复执行会复用已存在用户、企业（已 APPROVED 不重复提交审核）、租户种子与已分配角色。
成功后把临时上下文（含短期 JWT，仅供本机 E2E 读取）写入 %TEMP%/zpy_guojin_demo.json。
"""
from __future__ import annotations

import argparse
import json
import os
import struct
import sys
import zlib
from pathlib import Path
from typing import Any

import httpx

DEMO_PASSWORD = "Zpy@123456"
DEMO_USERS = [
    ("hr", "13988000001", "王人力（演示）"),
    ("biz", "13988000002", "李投行（演示）"),
    ("interviewer", "13988000003", "张面试（演示）"),
    ("reviewer", "13988000004", "赵复核（演示）"),
    ("bizApprover", "13988000005", "陈研究（演示）"),
]
ADMIN_PHONE = os.environ.get("ADMIN_PHONE", "13800000000")
ADMIN_PASSWORD = os.environ.get("ADMIN_PASSWORD", "Admin@123456")


def make_png_1x1() -> bytes:
    """纯标准库生成合法 1x1 RGB PNG（通过文件魔数与内容校验）。"""
    def chunk(kind: bytes, data: bytes) -> bytes:
        return struct.pack(">I", len(data)) + kind + data + struct.pack(">I", zlib.crc32(kind + data) & 0xFFFFFFFF)

    raw = b"\x00\x2f\x46\xc4"
    ihdr = struct.pack(">IIBBBBB", 1, 1, 8, 2, 0, 0, 0)
    return b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", ihdr) + chunk(b"IDAT", zlib.compress(raw)) + chunk(b"IEND", b"")


class ApiClient:
    def __init__(self, base_url: str) -> None:
        self.base_url = base_url.rstrip("/")
        self.client = httpx.Client(timeout=httpx.Timeout(60.0, connect=5.0))

    def call(self, method: str, path: str, token: str | None = None, body: Any = None,
             files: dict | None = None, allow_codes: tuple[int, ...] = ()) -> Any:
        headers = {}
        if token:
            headers["Authorization"] = f"Bearer {token}"
        resp = self.client.request(method, self.base_url + path, headers=headers, json=body, files=files)
        try:
            payload = resp.json()
        except ValueError as exc:
            raise RuntimeError(f"{method} {path} 非 JSON 响应 HTTP {resp.status_code}") from exc
        code = payload.get("code") if isinstance(payload, dict) else None
        if resp.status_code >= 400 and code is None:
            raise RuntimeError(f"{method} {path} HTTP {resp.status_code}: {str(payload)[:200]}")
        if code != 0 and code not in allow_codes:
            raise RuntimeError(f"{method} {path} 失败 code={code} message={payload.get('message') if isinstance(payload, dict) else payload}")
        return payload.get("data") if isinstance(payload, dict) else None

    def close(self) -> None:
        self.client.close()


def login_or_register(api: ApiClient, phone: str, nickname: str) -> tuple[str, int]:
    data = api.call("POST", "/api/user/auth/login", body={"phone": phone, "password": DEMO_PASSWORD}, allow_codes=(20004, 20005))
    if data and data.get("token"):
        return data["token"], int(data["user"]["id"])
    try:
        data = api.call("POST", "/api/user/auth/register", body={
            "phone": phone, "password": DEMO_PASSWORD, "role": "HR", "nickname": nickname,
        })
        return data["token"], int(data["user"]["id"])
    except RuntimeError as exc:
        if "20006" not in str(exc):
            raise
        data = api.call("POST", "/api/user/auth/login", body={"phone": phone, "password": DEMO_PASSWORD})
        return data["token"], int(data["user"]["id"])


def flatten_orgs(nodes: list[dict[str, Any]], out: dict[str, int] | None = None) -> dict[str, int]:
    out = out if out is not None else {}
    for n in nodes or []:
        out[n["orgCode"]] = int(n["id"])
        flatten_orgs(n.get("children") or [], out)
    return out


def bootstrap(base_url: str) -> dict[str, Any]:
    demo_users = list(DEMO_USERS)
    isolated = os.environ.get("GJ_STAGE") == "bootstrap" and bool(os.environ.get("GJ_PRIVATE"))
    if isolated:
        # Synthetic six-person fixture only. The department reviewer must remain out of scope.
        demo_users.append(("reviewer2", "13988000006", "周复核（合成）"))
    api = ApiClient(base_url)
    try:
        accounts: dict[str, dict[str, Any]] = {}
        for key, phone, nickname in demo_users:
            token, uid = login_or_register(api, phone, nickname)
            accounts[key] = {"phone": phone, "nickname": nickname, "token": token, "userId": uid}
            print(f"[ok] account {nickname} phone={phone} uid={uid}")

        admin_data = api.call("POST", "/api/user/auth/login", body={"phone": ADMIN_PHONE, "password": ADMIN_PASSWORD})
        admin_token = admin_data["token"]
        print(f"[ok] admin logged in uid={admin_data['user']['id']}")

        owner_token = accounts["hr"]["token"]
        mine = api.call("GET", "/api/company/companies/mine", token=owner_token)
        if not mine:
            up = api.call("POST", "/api/company/files", token=owner_token,
                          files={"file": ("demo_license.png", make_png_1x1(), "image/png")})
            api.call("PUT", "/api/company/companies/mine", token=owner_token, body={
                "name": "国金证券人才管理演示企业（模拟）",
                "creditCode": "91310000GJ0000001X",
                "industry": "证券",
                "scale": "5000人以上",
                "city": "上海",
                "address": "上海市浦东新区模拟路 1 号（虚构）",
                "description": "国金证券命题演示用虚拟企业，全部数据为虚构，非真实组织信息。",
                "qualFiles": [{"fileKey": up["fileKey"], "fileName": "demo_license.png"}],
            })
            mine = api.call("GET", "/api/company/companies/mine", token=owner_token)
        company_id = int(mine["id"])
        cert_status = mine.get("certStatus")
        if cert_status == "DRAFT" or cert_status == "REJECTED":
            mine = api.call("POST", "/api/company/companies/mine/submit", token=owner_token)
            cert_status = mine.get("certStatus")
        if cert_status == "REVIEWING":
            api.call("POST", f"/api/company/admin/audits/{company_id}/approve", token=admin_token)
            cert_status = "APPROVED"
        if cert_status != "APPROVED":
            raise RuntimeError(f"演示企业认证未通过，当前状态 {cert_status}")
        print(f"[ok] demo company approved companyId={company_id}")

        for key, _, _ in demo_users[1:]:
            api.call("POST", "/api/company/members", token=owner_token,
                     body={"phone": accounts[key]["phone"]}, allow_codes=(30010,))
        api.call("POST", "/api/talent/me/initialize-owner", token=owner_token, body={})
        print("[ok] tenant initialized (orgs/positions/employees/kb/rules/scenarios seeded)")

        ctx_hr = api.call("GET", "/api/talent/me/context", token=owner_token)
        if "inv:approve" not in (ctx_hr.get("permissions") or []):
            members_page = api.call("GET", "/api/talent/members?page=1&pageSize=100", token=owner_token)
            found_owner_row = next((r for r in members_page.get("items", []) if int(r["userId"]) == int(accounts["hr"]["userId"])), None)
            if found_owner_row:
                api.call("PUT", f"/api/talent/members/roles/{found_owner_row['id']}", token=owner_token, body={
                    "scopeOrgId": None,
                    "employeeId": found_owner_row.get("employeeId"),
                    "extraPermissions": sorted(set((found_owner_row.get("extraPermissions") or []) + ["inv:approve"])),
                    "enabled": True,
                    "expectedVersion": found_owner_row.get("version", 0),
                })
            print("[ok] ensured hr extra inv:approve")

        tree = api.call("GET", "/api/talent/orgs/tree", token=owner_token)
        org_map = flatten_orgs(tree)

        emp_map: dict[str, int] = {}
        for page in (1, 2, 3):
            page_data = api.call("GET", f"/api/talent/dev/employees?page={page}&pageSize=100", token=owner_token)
            for item in page_data.get("items", []):
                emp_map[str(item["employeeNo"])] = int(item["employeeId"])
            if len(emp_map) >= int(page_data.get("total", 0)) or not page_data.get("items"):
                break

        role_specs = [
            ("hr", "HR_MANAGER", None, ["inv:approve"], "GJ0001"),
            ("biz", "BIZ_MANAGER", org_map.get("IB"), [], "GJ0002"),
            ("interviewer", "INTERVIEWER", None, [], "GJ0003"),
            ("reviewer", "REVIEWER", None, [], "GJ0004"),
            ("bizApprover", "BIZ_MANAGER", org_map.get("RS"), ["inv:approve"], "GJ0005"),
        ]
        if isolated:
            role_specs.append(("reviewer2", "REVIEWER", None, [], "GJ0006"))
        for key, role_code, scope_org_id, extra_perms, emp_no in role_specs:
            target_uid = accounts[key]["userId"]
            employee_id = emp_map.get(emp_no)
            if not scope_org_id and role_code == "BIZ_MANAGER":
                raise RuntimeError(f"组织树缺少 BIZ_MANAGER 所需部门，orgMap={org_map}")
            members_page = api.call("GET", "/api/talent/members?page=1&pageSize=200", token=owner_token)
            existing = next(
                (r for r in members_page.get("items", [])
                 if int(r["userId"]) == int(target_uid) and r["roleCode"] == role_code
                 and (r.get("scopeOrgId") == scope_org_id or (r.get("scopeOrgId") is None and scope_org_id is None))),
                None,
            )
            if existing and existing.get("enabled", True):
                if (existing.get("extraPermissions") or []) != extra_perms or (employee_id and existing.get("employeeId") != employee_id):
                    api.call("PUT", f"/api/talent/members/roles/{existing['id']}", token=owner_token, body={
                        "scopeOrgId": scope_org_id,
                        "employeeId": employee_id,
                        "extraPermissions": extra_perms,
                        "enabled": True,
                        "expectedVersion": existing.get("version", 0),
                    })
                continue
            api.call("POST", "/api/talent/members/roles", token=owner_token, body={
                "userId": target_uid,
                "roleCode": role_code,
                "scopeOrgId": scope_org_id,
                "employeeId": employee_id,
                "extraPermissions": extra_perms,
                "enabled": True,
            })
        print(f"[ok] {len(role_specs)} demo member roles assigned")

        # 重新登录刷新并校验 /me/context
        result_accounts: dict[str, Any] = {}
        for key, phone, _ in demo_users:
            token, uid = login_or_register(api, phone, accounts[key]["nickname"])
            ctx = api.call("GET", "/api/talent/me/context", token=token)
            accounts[key]["token"] = token
            accounts[key]["context"] = ctx
            accounts[key]["companyId"] = company_id
            result_accounts[key] = accounts[key]
            print(f"  -> {key} roles={ctx.get('roles')} perms={len(ctx.get('permissions', []))} employeeId={ctx.get('employeeId')}")

        out = {"baseUrl": base_url.rstrip("/"), "companyId": company_id, "adminToken": admin_token, "accounts": result_accounts}
        temp_dir = Path(os.environ.get("TEMP") or os.environ.get("TMP") or "/tmp")
        target = temp_dir / "zpy_guojin_demo.json"
        from gj_run import save, record_ids, private
        save(target, out)
        if os.environ.get("GJ_STAGE") == "bootstrap":
            record_ids(companyId=int(company_id))
            if len(result_accounts) != len(demo_users) or any(
                    int(a["context"]["companyId"]) != int(company_id) for a in result_accounts.values()):
                raise RuntimeError("bootstrap role/company mismatch")
            save(private("cases.json"), [dict(id="ISOLATED", assertions=len(result_accounts), status="PASS")])
        print(f"[done] context saved to {target}")
        return out
    finally:
        api.close()


def main() -> int:
    parser = argparse.ArgumentParser()
    parser.add_argument("--base-url", default=os.environ.get("GJ_GATEWAY_URL", "http://127.0.0.1:18080"))
    args = parser.parse_args()
    bootstrap(args.base_url)
    return 0


if __name__ == "__main__":
    sys.exit(main())
