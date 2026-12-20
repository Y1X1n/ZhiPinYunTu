# M5 接口与集成契约（M5_CONTRACTS）—— 企业成员协作 + 推荐候选人

| 项 | 内容 |
| --- | --- |
| 版本 | v1.0（2026-12-21） |
| 依据 | [PRD.md](PRD.md) v1.2、[M1_CONTRACTS.md](M1_CONTRACTS.md) §0、[M4_CONTRACTS.md](M4_CONTRACTS.md)、[DEV_STANDARDS.md](DEV_STANDARDS.md) |
| 范围 | HR-ENT-05 企业成员协作（邀请/移除成员、成员共享企业职位与候选人数据）；HR-CAND-07 推荐候选人（按在招职位从开放简历中匹配推荐，D19 规则版） |

全局约定延续 M1–M4（Result 信封、JWT/角色 20003、分页 PageResult、ISO 时间、@PublicApi/@InternalApi、env 服务地址）。

## 0. 新错误码（已登记 docs/error-codes.md，枚举放 company 包内）

| 码 | 常量 | 含义 |
| --- | --- | --- |
| 30010 | MEMBER_ALREADY_EXISTS | 该用户已是企业成员 |
| 30011 | MEMBER_NOT_FOUND | 企业成员不存在 |
| 30012 | MEMBER_USER_INVALID | 仅招聘端 HR 账号可加入企业 |

## 1. 企业成员（company-service + user-service + job-service）

### 1.1 user-service：内部按手机号查用户
新增 `@InternalApi`：`GET /api/user/internal/users/by-phone/{phone}`（X-Internal-Token）→ `{id, nickname, phone, role, status}`；不存在 → 21001 USER_NOT_FOUND。（既有 `/api/user/internal/...` 命名如无则新建 InternalUserController。）

### 1.2 company-service
迁移 `V3__company_members.sql`（schema `company_svc`，不改 V1/V2）：
```sql
CREATE TABLE IF NOT EXISTS company_svc.company_members (
  id BIGSERIAL PRIMARY KEY,
  company_id BIGINT NOT NULL,
  user_id BIGINT NOT NULL,
  phone VARCHAR(20),
  nickname VARCHAR(64),
  created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
  UNIQUE (company_id, user_id)
);
CREATE INDEX IF NOT EXISTS idx_company_members_user ON company_svc.company_members (user_id);
```
配置：`zpy.user-service-url: ${ZPY_USER_SERVICE_URL:http://127.0.0.1:8101}`、`zpy.internal-token: ${INTERNAL_TOKEN:zpy-internal-dev-token}`（调用 user 内部接口时带 X-Internal-Token）。
- **`GET /api/company/companies/mine` 语义扩展**：先按 `owner_user_id = uid` 找（返回公司对象并附 `myRole:"OWNER"`）；否则查 `company_members` 找 ACTIVE 成员公司（返回公司对象并附 `myRole:"MEMBER"`）；都没有 → `data:null`。公司对象新增字段 `myRole`（不破坏既有字段）。
- 写操作保持 **owner-only**：`PUT /api/company/companies/mine`、`POST .../submit`、成员增删均要求 owner（成员调用 → 20003）。`POST /api/company/files` 保持任意登录 HR 可用（成员也可上传）。
- 新接口：
  - `GET /api/company/members`（HR：owner 或成员均可）：`{companyId, ownerUserId, myRole, members:[{userId, phone(脱敏如 139****1234), nickname, joinedAt}]}`（不含 owner 本人；无公司 → 30003）。
  - `POST /api/company/members`（owner）：body `{phone*}`；调 user-service `GET /api/user/internal/users/by-phone/{phone}`：不存在/调用失败 → 21001；目标 role != `HR` → 30012；目标是 owner 或已在 members → 30010；插入 members（phone、nickname 快照）；通知被邀请人：`EventPublisher.notifyUser(targetUserId, "COMPANY_MEMBER", "已加入企业", "您已被加入《<公司名>》招聘团队")`；返回成员记录 `{userId, phone(脱敏), nickname, joinedAt}`。
  - `DELETE /api/company/members/{userId}`（owner）：不存在 → 30011；删除；返回 `{removed: true, userId}`。
- 注意：`GET /api/company/admin/audits*` 等管理端接口不变。

### 1.3 job-service：归属判断从「hr_user_id == uid」改为「companyId 匹配」
现状：HR 接口以 `job.hrUserId == uid` 判定归属、`GET /api/job/jobs/mine` 按 `hr_user_id=uid` 过滤 → 成员看不到同企业职位。改为：
- 所有 HR 归属校验与 mine 列表改用 **当前 HR 所属 companyId**（调 company-service `/api/company/companies/mine` 转发 HR Authorization 取 `id`（owner 或成员均返回）；无公司 → 原有 40012/空列表行为）。`mine` 列表 SQL 改为 `WHERE company_id = :myCompanyId`（同企业成员共享）；`manage`/`PUT`/`generate`/`submit`/`pause`/`resume`/`offline`/`admin` 等归属校验从 `hrUserId==uid` 改为 `companyId == myCompanyId`。创建职位时 `hr_user_id` 仍记录创建者 uid、`companyId` 为当前公司。内部快照 `/api/job/internal/jobs/{id}` 保持返回 hrUserId + companyId 不变。
- 相关单测/集成测试需更新（原按 hrUserId 的归属用例改为 companyId 语义）。

## 2. 推荐候选人（resume-service，HR-CAND-07 规则版）

- 配置新增：`zpy.job-service-url: ${ZPY_JOB_SERVICE_URL:http://127.0.0.1:8103}`、`zpy.internal-token: ${INTERNAL_TOKEN:zpy-internal-dev-token}`（用于取职位快照）。
- 接口：`GET /api/resume/talent/recommend?jobId=&limit=10`（**HR**，否则 20003）：
  1. 调 job-service `GET /api/job/internal/jobs/{jobId}`（X-Internal-Token）取快照 `{id, title, companyId, hrUserId, status, description, profile, city, category, ...}`；不存在/调用失败 → 41001? 用 40010 语义？契约：职位不存在/不可用 → 40010（`JOB_NOT_FOUND`，复用已有数字码，resume 包内实现同名枚举即可）；仅 `status=PUBLISHED` 的职位可推荐，否则 40002（该类枚举同理）。
  2. 提取岗位关键词：`profile.skills`（若有）+ `title` + `category` 分词（英文按非字母数字切分、去停用词与 1 字符；中文取 2-gram 或整词包含匹配）作为 `keywords`。
  3. 在 `visibility=OPEN_TO_RECOMMEND` 的简历中打分：对每份简历，`skills`（忽略大小写精确/包含）+ `selfEvaluation` + 经历 `description` 命中 `keywords` 的个数；`matchedSkills` 取命中的技能/关键词（去重，保留原大小写，最多 10 个）；仅 `matchCount > 0` 入选；按 `matchCount DESC, updatedAt DESC` 取 `limit`（默认 10 最大 30）。
  4. 响应：`{jobId, jobTitle, keywords: [string], items: [{resumeId, name(脱敏同 talent/search), expectedCity, expectedCategory, expectedSalaryMin, expectedSalaryMax, workType, skills, latestExperience, updatedAt, matchedSkills: [string], matchCount: int}]}`（仍只脱敏摘要，不含手机/邮箱）。
- 说明：向量/图谱升级（Milvus/Neo4j）待后续接入；本接口为规则版（D19）。
- 不新增错误码。

## 3. 前端（hr-web）

1. **`/members` 企业成员页**（新增路由 + 侧边菜单「企业成员」）：
   - 加载 `GET /api/company/members`：展示公司名称、我的角色（OWNER 主账号 / MEMBER 成员）；成员列表表格：昵称、脱敏手机号、加入时间、操作（owner 显示「移除」，confirm → `DELETE /api/company/members/{userId}` → 刷新 + 提示）；
   - owner 显示「邀请成员」区：手机号输入 + 按钮 → `POST /api/company/members {phone}` → 成功提示并刷新列表；错误（21001 用户不存在 / 30012 仅 HR 账号可加入 / 30010 已是成员）ElMessage.error(ApiMessage)；MEMBER 角色隐藏邀请/移除操作并显示说明「成员可共享本企业职位与候选人数据」；无公司时展示引导去企业认证；加载/空态。
2. **`/talent` 人才搜索页增加「按职位推荐」**：
   - 顶部增加一块「按在招职位推荐候选人」：职位下拉（`GET /api/job/jobs/mine?status=PUBLISHED&pageSize=100` 获取招聘中职位）+「推荐」按钮 → 调 `GET /api/resume/talent/recommend?jobId=&limit=10`；展示推荐结果卡片（在现有人才卡片基础上显示 `matchCount` 和 `matchedSkills` 标签高亮）；空态「暂无匹配的公开简历」；错误 toast；与原有手动搜索区互不干扰（可上下两个区域或 Tab：搜索 / 按职位推荐，自定，保持清晰）。
3. `api/member.ts`（成员接口）与 `api/talent.ts` 增加 recommend 函数/类型；`pnpm --filter hr-web build` 通过；不破坏已有页面。

## 4. 分工边界（文件归属）

| 代理 | 可改范围 |
| --- | --- |
| M5-BE | `backend/zpy-company-service/**`、`backend/zpy-user-service/**`、`backend/zpy-job-service/**` |
| M5-REC | `backend/zpy-resume-service/**` |
| M5-FRONT | `frontend/apps/hr-web/**` |

- 都**不要 git add/commit**；不改 docs/、其它模块；不新增错误码（只用 §0 与已登记码）。
- 构建只构建自己模块：`$MVN -q -pl <modules> -DskipTests package` 与 `test`；前端 `pnpm --filter hr-web build`。
- 并行端口（不启 gateway、不启 Nacos，直连验证）：M5-BE 用 company 8102 / user 8101 / job 8103 / notify 18107（验证通知可选）；M5-REC 用 resume 8104 / job 8103？——**M5-BE 也占 8103**：M5-REC 通过启动 **18103** 的 job-service 副本（`--server.port=18103`）并设 `ZPY_JOB_SERVICE_URL=http://127.0.0.1:18103`，resume 用 8104、user 18441（`--server.port=18441`）注册 HR。M5-FRONT 只构建不占端口。验证后 `taskkill //PID <pid> //F` 清理并确认端口释放。
