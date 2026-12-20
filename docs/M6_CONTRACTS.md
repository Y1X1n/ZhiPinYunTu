# M6 接口与集成契约（M6_CONTRACTS）—— 收尾加固

| 项 | 内容 |
| --- | --- |
| 版本 | v1.0（2026-12-21） |
| 依据 | [PRD.md](PRD.md)、[M1_CONTRACTS.md](M1_CONTRACTS.md) §0、[M2_CONTRACTS.md](M2_CONTRACTS.md) §0、[M5_CONTRACTS.md](M5_CONTRACTS.md) |
| 范围 | 面试邀约撤回（HR-INT-02 撤回 P1）、职位到期自动过期（HR-JOB-06 P1）、企业冻结/解冻（ADM-USR-04 P1） |

全局约定延续 M1–M5。

## 0. 新错误码（已登记 docs/error-codes.md）

| 码 | 常量 | 含义 |
| --- | --- | --- |
| 30013 | COMPANY_FROZEN | 企业已被冻结，暂不可发布职位 |

## 1. 面试邀约撤回（application-service + hr-web）

| 方法 | 路径 | 权限 | 说明 |
| --- | --- | --- | --- |
| POST | `/api/application/interview-invites/{id}/withdraw` | HR（本企业） | 不存在 40040；非本企业 20003；仅 `PENDING`/`CONFIRMED` 可撤回（其他状态 → 40041；若投递已是 `INTERVIEWING` 也拒绝 40041）；置 `WITHDRAWN`；投递 `INVITED → CHATTING` + timeline(remark `HR 撤回面试邀约`)；通知候选人：`type="INVITE_WITHDRAWN"`, title `面试邀约已撤回`, content `《<jobTitle>》的面试邀约已被企业撤回`；幂等：已 WITHDRAWN 再调 → 40041；返回邀约对象 |

- hr-web：`CandidateDetailView.vue` 最新邀约卡片中，当 `latestInvite.status` 为 `PENDING` 或 `CONFIRMED` 时显示「撤回邀约」按钮 → 确认弹窗 → `POST /api/application/interview-invites/{id}/withdraw` → 成功刷新详情 + 提示；`api/interview.ts` 增加 `withdrawInterviewInvite(id)`。

## 2. 职位到期自动过期（job-service）

- 过期条件：`status='PUBLISHED' AND deadline IS NOT NULL AND deadline < CURRENT_DATE`。处理：置 `EXPIRED`（updated_at=now）；从 ES 移除（refresh）；删除 Redis 缓存 `zpy:job:detail:{id}`。
- 定时任务：`@EnableScheduling` + `@Scheduled(cron = "${zpy.job.expire-cron:0 */30 * * * *}")` 调 `expireJobs()`；任务异常只记日志。
- 管理端手动触发：`POST /api/job/admin/jobs/expire-scan`（ADMIN，非 ADMIN 20003）→ 执行同一逻辑并返回 `{expired: n, jobIds: [...]}`。
- 更新/新增单测（仓库过期查询/状态更新、ES/Redis 清理、admin 角色）。

## 3. 企业冻结（company-service + job-service + admin-web）

- company-service 迁移 `V4__company_frozen.sql`（不改 V1–V3）：
  ```sql
  ALTER TABLE company_svc.companies ADD COLUMN IF NOT EXISTS frozen BOOLEAN NOT NULL DEFAULT FALSE;
  ALTER TABLE company_svc.companies ADD COLUMN IF NOT EXISTS frozen_at TIMESTAMPTZ;
  ALTER TABLE company_svc.companies ADD COLUMN IF NOT EXISTS frozen_reason TEXT;
  ```
- 公司对象（`GET /api/company/companies/mine`、admin audits 列表项与详情里的 company）增加 `frozen`（bool）、`frozenReason`（可空）、`frozenAt`（可空）。
- ADMIN 接口（company 包内枚举实现 30013）：
  - `POST /api/company/admin/companies/{id}/freeze` body `{reason?}`：不存在 30003；置 `frozen=true, frozen_at=now, frozen_reason=reason`（幂等可重复）；通知 owner：`type="COMPANY_FROZEN"`, title `企业账号已被冻结`, content `冻结原因：<reason 或 平台风控>`；返回公司对象。
  - `POST /api/company/admin/companies/{id}/unfreeze`：不存在 30003；置 `frozen=false`、清空 `frozen_at/frozen_reason`；通知 owner：`type="COMPANY_UNFROZEN"`, title `企业账号已解冻`, content `您的企业账号已恢复正常`；返回公司对象。
- 冻结效果：
  - 公开主页 `GET /api/company/companies/{id}`：frozen=true → 30003（对外不可见）；
  - `GET /api/company/companies/mine`：返回对象 `frozen=true`；
  - job-service：`submit`（提交发布）获取公司（`/mine`）时若 `frozen==true` → 30013 `企业已被冻结，暂不可发布职位`（job 包内同名枚举实现该码）；已在架职位不自动下架。
- admin-web：`CompanyAuditListView.vue`（已通过 APPROVED 行）增加「冻结」/「解冻」操作（确认弹窗；冻结可填原因 → freeze；解冻 → unfreeze），表格状态列在 `frozen===true` 时显示「已冻结」红色 tag；`CompanyAuditDetailView.vue` 对 APPROVED 公司显示冻结状态与冻结/解冻按钮；`api/admin.ts` 增加 `freezeCompany(id, reason?)`、`unfreezeCompany(id)`。

## 4. 分工边界

| 代理 | 可改范围 |
| --- | --- |
| M6-A | `backend/zpy-application-service/**`、`frontend/apps/hr-web/**` |
| M6-B | `backend/zpy-company-service/**`、`backend/zpy-job-service/**`、`frontend/apps/admin-web/**` |

- 都**不要 git add/commit**；不改 docs/、其它模块。
- 构建只构建自己模块：`$MVN -q -pl <modules> -DskipTests package` 与 `test`；前端 `pnpm --filter hr-web build` / `pnpm --filter admin-web build`。
- 并行端口（不启 gateway、不启 Nacos，直连验证）：M6-A 用 application 8105、user 18601、company 副本 18102（application 设 `ZPY_COMPANY_SERVICE_URL=http://127.0.0.1:18102`）；M6-B 用 company 8102、job 8103、user 18602（job 设 `ZPY_COMPANY_SERVICE_URL=http://127.0.0.1:8102`）。验证完 `taskkill //PID <pid> //F` 清理并确认端口释放。
