# M7 契约 · 管理端「用户与系统」补全（管理员与角色 + 系统配置）

| 项 | 内容 |
| --- | --- |
| 日期 | 2026-12-21 |
| 范围 | `/admin/roles`（ADM-USR-02 管理员账号 / ADM-USR-03 角色权限 RBAC）、`/admin/settings`（ADM-SYS-01 数据字典 / ADM-SYS-02 公告管理 / ADM-SYS-04 风控规则配置） |
| 依据 | PRD §7.4.3、§7.4.6、§8.3；docs/error-codes.md；docs/DEV_STANDARDS.md |
| 涉及模块 | `zpy-common`（RBAC 声明与守卫）、`zpy-user-service`（管理员/角色/系统配置）、`zpy-job-service`（敏感词检测联动 + 权限点）、`zpy-company-service` / `zpy-fair-service` / `zpy-analytics-service` / `zpy-hub-service`（权限点）、`admin-web`、`hr-web`、`h5-web`、E2E/UI 脚本 |

---

## 0. 权限模型（ADM-USR-03）

### 0.1 权限点目录（10 个模块级权限 + 通配 `*`）

| code | 名称 | 分组 | 受保护的接口 |
| --- | --- | --- | --- |
| `dashboard:view` | 数据总览 | 总览 | GET `/api/analytics/admin/dashboard`（`dashboard:view` 或 `analytics:view` 任一即可） |
| `analytics:view` | 数据报表 | 总览 | 同上 + POST `/api/analytics/admin/insight` |
| `audit:company` | 认证审核 | 审核与风控 | `/api/company/admin/audits/**`、`/api/company/admin/companies/{id}/freeze|unfreeze` |
| `review:content` | 内容风控 | 审核与风控 | `/api/job/admin/reviews/**`、`/api/job/admin/jobs/**`（含 expire-scan） |
| `report:handle` | 举报处理 | 审核与风控 | `/api/job/admin/reports/**` |
| `fair:manage` | 招聘会管理 | 审核与风控 | `/api/fair/admin/**` |
| `user:manage` | 用户管理 | 用户与系统 | `/api/user/admin/users/**` |
| `admin:manage` | 管理员与角色 | 用户与系统 | `/api/user/admin/admins/**`、`/api/user/admin/roles/**` |
| `log:view` | 操作日志 | 用户与系统 | GET `/api/analytics/admin/audit-logs`、GET `/api/hub/admin/tasks` |
| `system:manage` | 系统配置 | 用户与系统 | `/api/user/admin/system/**` |

> `GET /api/user/admin/me` 任何 ADMIN 可访问（不受具体权限点限制）。

### 0.2 内置角色（迁移种子，`builtin = true`，不可删除）

| code | name | permissions | 管理员数说明 |
| --- | --- | --- | --- |
| `SUPER_ADMIN` | 超级管理员 | `["*"]` | 内置超级管理员账号（初始 ADMIN，id=1）归属此角色；**角色本身不可修改/删除** |
| `AUDITOR` | 审核员 | `["dashboard:view","audit:company","review:content","report:handle"]` | 可编辑名称/描述/权限（code 不可改） |
| `OPERATOR` | 运营 | `["dashboard:view","analytics:view","fair:manage","report:handle","log:view"]` | 可编辑名称/描述/权限（code 不可改） |

自定义角色：`builtin=false`；`code` 必填且匹配 `^[A-Z][A-Z0-9_]{1,29}$`，全局唯一；`permissions` 非空、去重、仅可取 §0.1 的 10 个 code（自定义角色**不允许** `*`）；可改名/改描述/改权限/删除（被管理员引用时不可删）。

### 0.3 鉴权语义（`zpy-common`）

- `AuthUser` 扩展为 `record AuthUser(long uid, String role, List<String> permissions)`，保留兼容构造 `AuthUser(uid, role)`（`permissions = null`）。
  - `permissions == null`：Token 未携带 `perms` claim（旧 Token / 单测构造）→ 视为**不受限**（仅当 role=ADMIN 时生效，兼容既有单测与旧 Token）；
  - `permissions` 含 `*` → 全部权限；否则 `hasPermission(perm) = permissions.contains(perm)`。
- `JwtService`：新增 `createToken(long uid, String role, List<String> permissions)`；`permissions != null` 时写入 claim `perms`（字符串数组）。原 `createToken(uid, role)` 不写该 claim。`parse` 读取 `perms`（缺失 → null）组装 `AuthUser`。
- `AuthService.login`：ADMIN 登录时按其 `admin_role_id` 关联角色取 `permissions`（角色缺失兜底 `["*"]`）写入 Token；SEEKER/HR 不写 `perms`。
- 新增 `com.zhipinyuntu.common.auth.AdminPermissions`：
  - `require(String permission)` / `requireUser(String permission)` / `requireAny(String... permissions)` / `requireAnyUser(String... permissions)`；
  - role ≠ ADMIN → `BizException(20003)`（沿用默认消息）；ADMIN 但无权限 → `BizException(20003, "无权限访问该功能")`。
- 各服务 `Roles.requireAdmin()` 保留原语义（仅校验 ADMIN）；新增 `Roles.requireAdmin(String permission)` / analytics 的 `Roles.requireAnyAdmin(String... permissions)`，委托 `AdminPermissions`。**所有既有管理端 Controller 的 `Roles.requireAdmin()` 调用按 §0.1 改为带权限点版本。**
- 说明：JWT 无状态，禁用管理员 / 重置密码对**已签发未过期 Token** 不立即失效（与 ADM-USR-01 禁用普通用户一致）；重新登录时被禁账号返回 20005。

---

## 1. user-service 增量：管理员与角色（ADM-USR-02 / 03）

基础路径 `/api/user/admin`。除 `/me` 外全部要求 `admin:manage`。

### 1.1 迁移 `V3__admin_rbac.sql`（user_svc）

```sql
CREATE TABLE user_svc.admin_roles (
  id BIGSERIAL PRIMARY KEY,
  code VARCHAR(40) NOT NULL UNIQUE,
  name VARCHAR(50) NOT NULL,
  description VARCHAR(200),
  permissions JSONB NOT NULL DEFAULT '[]'::jsonb,
  builtin BOOLEAN NOT NULL DEFAULT FALSE,
  created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
  updated_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
-- 种子：SUPER_ADMIN / AUDITOR / OPERATOR（见 §0.2）
ALTER TABLE user_svc.users ADD COLUMN admin_role_id BIGINT REFERENCES user_svc.admin_roles(id);
UPDATE user_svc.users SET admin_role_id = (SELECT id FROM user_svc.admin_roles WHERE code='SUPER_ADMIN')
 WHERE role='ADMIN' AND admin_role_id IS NULL;
CREATE INDEX idx_users_admin_role ON user_svc.users(admin_role_id) WHERE admin_role_id IS NOT NULL;
```

`AdminUserInitializer`：首次创建默认管理员时写入 `admin_role_id = SUPER_ADMIN.id`（V3 已先于 Runner 执行）。

### 1.2 接口

| 方法 | 路径 | 权限 | 说明 |
| --- | --- | --- | --- |
| GET | `/api/user/admin/me` | 任意 ADMIN | 当前管理员：`{id, phone, nickname, status, roleId, roleCode, roleName, builtin, permissions: string[]}`；无角色兜底 `permissions:["*"]` |
| GET | `/api/user/admin/roles/permissions` | admin:manage | 权限点目录：`[{code, name, group}]`（顺序同 §0.1） |
| GET | `/api/user/admin/roles` | admin:manage | `[{id, code, name, description, permissions, builtin, userCount, createdAt, updatedAt}]`；排序 `builtin DESC, id ASC`；userCount=引用该角色的 ADMIN 数 |
| POST | `/api/user/admin/roles` | admin:manage | body `{code, name, description?, permissions: string[]}` → 新建自定义角色（builtin=false）返回角色项；code 非法/重复（21003）/name 空或 >50/permissions 空或含非法项或含 `*` → 10002 |
| PUT | `/api/user/admin/roles/{id}` | admin:manage | body `{name?, description?, permissions?}`（部分更新；code 不可改）；角色不存在 21002；`SUPER_ADMIN` → 21004；permissions 校验同上（非空、仅目录内、不含 `*`） |
| DELETE | `/api/user/admin/roles/{id}` | admin:manage | 不存在 21002；builtin → 21004；有管理员引用 → 21005；成功 `data:null` |
| GET | `/api/user/admin/admins?keyword=&status=&roleId=&page=&pageSize=` | admin:manage | 仅 role=ADMIN 账号；`PageResult<AdminAccountItem>`：`{id, phone, nickname, status, roleId, roleCode, roleName, builtin, createdAt}`；keyword 对 phone/nickname ILIKE；status/roleId 非法值 10002；排序 `created_at DESC, id DESC`；pageSize 默认 10 最大 100 |
| POST | `/api/user/admin/admins` | admin:manage | body `{phone, nickname?, password, roleId}`；phone 正则 `^1[3-9]\d{9}$`、password 8–64 位、nickname ≤64、roleId 必填；角色不存在 21002；手机号已存在 20006；创建 role=ADMIN、status=ACTIVE 并绑定角色 → 返回 `AdminAccountItem`（**不含 passwordHash**） |
| POST | `/api/user/admin/admins/{id}/status` | admin:manage | body `{status:"ACTIVE"|"DISABLED"}`；目标不存在或非 ADMIN → 21001；目标是自己 → 21006；目标为 SUPER_ADMIN 账号 → 21006；同状态幂等返回 `AdminAccountItem`；变更后返回 `AdminAccountItem` |
| POST | `/api/user/admin/admins/{id}/role` | admin:manage | body `{roleId}`；目标不存在或非 ADMIN → 21001；role 不存在 21002；目标是自己 → 21006；目标为 SUPER_ADMIN 账号 → 21006；与当前相同幂等；更新后返回 `AdminAccountItem` |
| POST | `/api/user/admin/admins/{id}/reset-password` | admin:manage | body `{newPassword}`（8–64 位，否则 10002）；目标不存在或非 ADMIN → 21001；目标是 SUPER_ADMIN 账号且非本人 → 21006；更新 BCrypt 哈希，`data:null` |

> 说明：「SUPER_ADMIN 账号」= 目标管理员当前角色的 `code == SUPER_ADMIN`（含初始管理员 id=1）。
> `AdminUserItem`（ADM-USR-01 普通用户列表）响应结构保持不变。

### 1.3 DTO / Repository 约定

- `User` record 增加 `Long adminRoleId` 字段；`UserRepository` 同步列与行映射；既有 `insert(6 参)` 保留（`admin_role_id=null`），新增 `insert(..., Long adminRoleId)`；新增 `updateAdminRole(id, roleId)`、`countByRole`、管理员过滤查询等方法（或新增 `AdminAccountRepository` + `AdminRoleRepository`，二选一）。
- 新增 `AdminRoleRepository`（`admin_roles` CRUD、按 code/id 查、统计 userCount）、`SystemConfigRepository`（§2）。
- 错误码枚举 `UserErrorCode` 增加：21002 `ADMIN_ROLE_NOT_FOUND`、21003 `ADMIN_ROLE_CODE_EXISTS`、21004 `ADMIN_ROLE_BUILTIN`、21005 `ADMIN_ROLE_IN_USE`、21006 `ADMIN_ACCOUNT_PROTECTED`、21007 `CONFIG_NOT_FOUND`（见 §4）。

---

## 2. user-service 增量：系统配置（ADM-SYS-01 / 02 / 04）

基础路径 `/api/user/admin/system`（全部要求 `system:manage`）；公共读接口在 `/api/user/**`（`@PublicApi`）；内部接口（`@InternalApi`，`X-Internal-Token`）。

### 2.1 迁移 `V4__system_config.sql`（user_svc）

```sql
CREATE TABLE user_svc.sys_dict_items (
  id BIGSERIAL PRIMARY KEY,
  dict_type VARCHAR(40) NOT NULL,
  label VARCHAR(100) NOT NULL,
  sort_order INT NOT NULL DEFAULT 0,
  enabled BOOLEAN NOT NULL DEFAULT TRUE,
  created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
  updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
  CONSTRAINT uk_dict_type_label UNIQUE (dict_type, label)
);
-- 种子（5 类，label 与既有表单习惯值一致）：
-- job_category 职位类别: 技术, 产品, 设计, 运营, 市场, 销售, 人事行政, 财务, 客服, 其他
-- industry 行业: 互联网, 人工智能, 金融科技, 电子商务, 企业服务, 智能制造, 医疗健康, 教育, 文娱传媒, 物流供应链, 房地产, 其他
-- city 城市: 北京, 上海, 广州, 深圳, 杭州, 成都, 南京, 武汉, 西安, 苏州, 重庆, 天津, 长沙, 郑州, 青岛, 厦门, 合肥
-- education 学历: 不限, 中专/高中, 大专, 本科, 硕士, 博士
-- experience 经验: 不限, 应届生, 1年以内, 1-3年, 3-5年, 5-10年, 10年以上
-- （sort_order 按上述顺序 1..n）

CREATE TABLE user_svc.sys_announcements (
  id BIGSERIAL PRIMARY KEY,
  title VARCHAR(100) NOT NULL,
  content TEXT NOT NULL,
  type VARCHAR(20) NOT NULL DEFAULT 'NOTICE',   -- NOTICE 公告 / BANNER 横幅
  link_url VARCHAR(300),
  enabled BOOLEAN NOT NULL DEFAULT FALSE,
  sort_order INT NOT NULL DEFAULT 0,
  start_at TIMESTAMPTZ,
  end_at TIMESTAMPTZ,
  created_by BIGINT,
  created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
  updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
  CONSTRAINT ck_announcements_type CHECK (type IN ('NOTICE','BANNER'))
);

CREATE TABLE user_svc.sys_sensitive_words (
  id BIGSERIAL PRIMARY KEY,
  word VARCHAR(50) NOT NULL UNIQUE,
  category VARCHAR(20) NOT NULL DEFAULT '违禁词',
  level VARCHAR(10) NOT NULL DEFAULT 'MEDIUM',   -- HIGH / MEDIUM / LOW
  enabled BOOLEAN NOT NULL DEFAULT TRUE,
  created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
  updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
  CONSTRAINT ck_sensitive_words_level CHECK (level IN ('HIGH','MEDIUM','LOW'))
);
-- 种子（明显违规词，不匹配正常职位）：
-- ('刷单兼职','传销刷单','HIGH'), ('兼职刷单','传销刷单','HIGH'), ('交押金','违规收费','HIGH'),
-- ('培训贷','违规收费','HIGH'), ('日结高薪','虚假高薪','MEDIUM'), ('躺赚','夸大承诺','MEDIUM')

CREATE TABLE user_svc.sys_risk_config (
  config_key VARCHAR(50) PRIMARY KEY,
  config_value VARCHAR(200) NOT NULL,
  updated_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
-- 种子：sensitive_enabled=true, block_on_high=false
```

字典类型目录（固定 5 类）：`job_category` 职位类别、`industry` 行业、`city` 城市、`education` 学历、`experience` 经验。

### 2.2 数据字典接口

| 方法 | 路径 | 鉴权 | 说明 |
| --- | --- | --- | --- |
| GET | `/api/user/admin/system/dicts?type=` | system:manage | `{types:[{type,name}], items:[DictItem]}`；`type` 空=全部，非法 10002；`DictItem = {id, type, typeName, label, sortOrder, enabled, createdAt, updatedAt}`；排序：类型按目录顺序，类内 `sort_order ASC, id ASC` |
| POST | `/api/user/admin/system/dicts` | system:manage | body `{type, label, sortOrder?}`；type 非法 10002；label 去空白 1–50；同 type 下 label 重复 → 10002 `该字典项已存在`；sortOrder 缺省取当前 type 最大值+1；返回 DictItem（enabled=true） |
| PUT | `/api/user/admin/system/dicts/{id}` | system:manage | body `{label?, sortOrder?, enabled?}` 部分更新；不存在 → 21007；label 重复（排除自身）→ 10002；返回 DictItem |
| DELETE | `/api/user/admin/system/dicts/{id}` | system:manage | 不存在 → 21007；删除；`data:null` |
| GET | `/api/user/dicts` | `@PublicApi` | 仅启用项：`{"job_category":["技术",...], "industry":[...], "city":[...], "education":[...], "experience":[...]}`（类型顺序固定，类内按 sort_order ASC, id ASC；无启用项的类型返回 `[]`） |

### 2.3 公告接口

| 方法 | 路径 | 鉴权 | 说明 |
| --- | --- | --- | --- |
| GET | `/api/user/admin/system/announcements?type=&enabled=&keyword=&page=&pageSize=` | system:manage | `PageResult<AnnouncementItem>`；type ∈ NOTICE/BANNER（非法 10002）；enabled true/false；keyword 对 title ILIKE；排序 `created_at DESC, id DESC`；`AnnouncementItem = {id, title, content, type, linkUrl, enabled, sortOrder, startAt, endAt, createdAt, updatedAt}` |
| POST | `/api/user/admin/system/announcements` | system:manage | body `{title, content, type?, linkUrl?, enabled?, sortOrder?, startAt?, endAt?}`；title 去空白 1–100；content 去空白 1–2000；type 缺省 NOTICE；linkUrl ≤300 且非空时须以 `http://`、`https://` 或 `/` 开头（否则 10002）；enabled 缺省 false；sortOrder 缺省 0；startAt/endAt 为 ISO-8601 带时区（`OffsetDateTime`），两者均非空时须 `endAt > startAt`（否则 10002 `结束时间必须晚于开始时间`）；createdBy=当前管理员；返回 AnnouncementItem |
| PUT | `/api/user/admin/system/announcements/{id}` | system:manage | 全量替换 body 同 POST（`title/content` 必填、`type` 必填；`linkUrl/startAt/endAt` 传 null 表示清空；`enabled/sortOrder` 缺省沿用原值）；不存在 21007；校验同 POST；返回 AnnouncementItem |
| DELETE | `/api/user/admin/system/announcements/{id}` | system:manage | 不存在 21007；删除；`data:null` |
| GET | `/api/user/announcements/active` | `@PublicApi` | 生效公告：`enabled=true AND (start_at IS NULL OR start_at <= now()) AND (end_at IS NULL OR end_at >= now())`，排序 `sort_order ASC, id DESC`；返回 `[{id, title, content, type, linkUrl, startAt, endAt}]` |

### 2.4 风控规则接口

| 方法 | 路径 | 鉴权 | 说明 |
| --- | --- | --- | --- |
| GET | `/api/user/admin/system/risk-config` | system:manage | `{sensitiveEnabled: bool, blockOnHigh: bool, updatedAt: ISO}`（updatedAt 取两键最大更新时间） |
| PUT | `/api/user/admin/system/risk-config` | system:manage | body `{sensitiveEnabled: bool, blockOnHigh: bool}`（均必填，否则 10002）；更新并返回同上结构 |
| GET | `/api/user/admin/system/sensitive-words?keyword=&level=&enabled=&page=&pageSize=` | system:manage | `PageResult<SensitiveWordItem>`：`{id, word, category, level, enabled, createdAt, updatedAt}`；level ∈ HIGH/MEDIUM/LOW（非法 10002）；keyword 对 word ILIKE；排序 `created_at DESC, id DESC` |
| POST | `/api/user/admin/system/sensitive-words` | system:manage | body `{word, category?, level?}`；word 去空白 1–50；category 缺省 `违禁词`（≤20）；level 缺省 MEDIUM；word 重复（大小写不敏感）→ 10002 `敏感词已存在`；返回 SensitiveWordItem（enabled=true） |
| PUT | `/api/user/admin/system/sensitive-words/{id}` | system:manage | body `{word?, category?, level?, enabled?}` 部分更新；不存在 21007；改名重复（排除自身）→ 10002；返回 SensitiveWordItem |
| DELETE | `/api/user/admin/system/sensitive-words/{id}` | system:manage | 不存在 21007；删除；`data:null` |
| POST | `/api/user/admin/system/sensitive-words/batch` | system:manage | body `{words: string[], category?, level?}`；words 1–200 项，每项去空白 1–50（空白项忽略；全空 → 10002）；请求内去重 + 跳过库中已存在（大小写不敏感）；返回 `{created: int, skipped: int}`；新词 enabled=true |
| GET | `/api/user/internal/risk/sensitive-words` | `@InternalApi` | `{sensitiveEnabled: bool, blockOnHigh: bool, words: [{word, category, level}]}`（仅 enabled 词，`id ASC`） |

---

## 3. 业务联动

### 3.1 job-service：提交发布接入本地敏感词检测（ADM-SYS-04 生效闭环）

- `application.yml` 新增 `zpy.user-service-url: ${ZPY_USER_SERVICE_URL:http://127.0.0.1:8101}`；`RestClientConfig` 新增 `userRestClient`（连接 1s / 读取 3s）。
- 新增 `com.zhipinyuntu.job.client.RiskClient`：`Optional<RiskRules> fetchRules()` 调 `GET {user-service}/api/user/internal/risk/sensitive-words`（头 `X-Internal-Token: ${zpy.internal-token:zpy-internal-dev-token}`）；任何异常 / 非 2xx / `code != 0` / 结构非法 → 记 warn 日志并返回 `Optional.empty()`（**降级不阻塞提交**，与 AI 合规检查降级一致）。
  - `RiskRules(boolean sensitiveEnabled, boolean blockOnHigh, List<SensitiveWord> words)`；`SensitiveWord(String word, String category, String level)`。
- `JobService.submit` 流程调整（顺序严格如下）：
  1. 现有校验（归属、状态、企业认证、冻结、描述非空）不变；
  2. `riskClient.fetchRules()`；若存在且 `sensitiveEnabled` → 对 `title + "\n" + description` 做大小写不敏感包含匹配，得到本地命中词（按词去重）；
  3. 若 `blockOnHigh == true` 且存在 `level=HIGH` 的本地命中 → 抛出 `BizException(JobErrorCode.JOB_SENSITIVE_BLOCKED [40015], "职位内容包含高风险敏感词（" + 词以「、」连接 + "），请修改后重试")`；**此分支不调用 AI、不改职位状态、不写 job_reviews**；
  4. 否则照旧调用 AI-CRC-01（成功/降级逻辑不变）；
  5. 合并结果：
     - 本地命中项追加到 `hitItems`（AI 降级时基于空数组）：`{"category": word.category, "keyword": word.word, "reason": "命中平台敏感词库（高风险|中风险|低风险）"}`；若 AI hitItems 已含相同 `keyword`（忽略大小写）则不重复追加；
     - `riskLevel` 取 AI 等级与本地最高等级（LOW < MEDIUM < HIGH）的较大者（AI 降级为 null 时取本地最高等级；两者皆无 → null）；
     - `summary`：AI 成功 → `aiSummary` +（本地命中 N>0 时追加 `；本地敏感词检测命中 N 项`）；AI 降级 → 有本地命中时 `合规检查服务暂不可用，已转人工审核（本地敏感词命中 N 项）`，否则沿用 `合规检查服务暂不可用，已转人工审核`；
  6. 落库进入 REVIEWING 的逻辑不变。
- `JobErrorCode` 新增 `JOB_SENSITIVE_BLOCKED(40015, "职位内容包含高风险敏感词，请修改后重试")`。
- `JobServiceTest`：构造器新增 `@Mock RiskClient`（Mockito 默认返回 `Optional.empty()`，既有用例行为不变）；新增用例覆盖：本地命中抬升风险等级并合并 hitItems、blockOnHigh 抛 40015 且不调用 AI/不改状态、sensitiveEnabled=false 忽略词库、AI 降级 + 本地命中 summary 与 riskLevel、与 AI 命中重复词去重。

### 3.2 各服务管理端接口权限点替换

| 服务 | 文件 | 变更 |
| --- | --- | --- |
| company | `controller/CompanyAdminController.java`、`CompanyAdminFreezeController.java`、`Roles.java` | 4+2 处 `Roles.requireAdmin()` → `Roles.requireAdmin("audit:company")`（新增重载委托 `AdminPermissions.require`） |
| fair | `controller/FairAdminController.java`、`Roles.java` | 8 处 → `"fair:manage"` |
| analytics | `controller/AnalyticsController.java`、`Roles.java` | `/admin/dashboard` → `requireAnyAdmin("dashboard:view","analytics:view")`；`/admin/insight` → `requireAdmin("analytics:view")`；`/admin/audit-logs` → `requireAdmin("log:view")`（Roles 保留返回 `AuthUser`） |
| hub | `controller/HubAdminController.java`、`Roles.java` | 1 处 → `"log:view"` |
| job | `controller/JobAdminController.java`、`JobReportController.java`、`Roles.java` | Job 审核 6 处 → `"review:content"`；举报管理 2 处 → `"report:handle"` |
| user | `controller/UserAdminController.java`、`Roles.java` | 用户管理 2 处 → `"user:manage"`；新控制器按 §1/§2 权限点 |

> 既有单测 `new AuthUser(1L, "ADMIN")`（`permissions=null`）视为不受限，全部继续通过；新增权限失败用例见各服务测试与 E2E M7。

### 3.3 前端消费

- **hr-web**：`GET /api/user/dicts`（公开）→ 职位编辑页（职位类别 `job_category` / 城市 `city` / 经验 `experience` / 学历 `education`）与企业入驻页（行业 `industry` / 城市 `city`）改为 `el-select`（`filterable allow-create default-first-option clearable`，保留自由输入兼容历史值）；字典加载失败时选项为空但不阻塞表单。
- **h5-web**：`GET /api/user/announcements/active` → 首页在头部与招聘会入口之间展示生效公告（`BANNER` 横幅卡片 / `NOTICE` 公告条；`linkUrl` 可点：站内 `/` 用 router.push，`http(s)` 在新窗口打开）；无生效公告时不渲染；接口失败静默忽略。

---

## 4. 错误码新增（同步登记 docs/error-codes.md）

| 错误码 | 常量名 | 含义 | 场景 | 状态 |
| --- | --- | --- | --- | --- |
| 21002 | ADMIN_ROLE_NOT_FOUND | 管理员角色不存在 | user-service 管理员与角色 | 启用（M7） |
| 21003 | ADMIN_ROLE_CODE_EXISTS | 角色编码已存在 | user-service 角色创建 | 启用（M7） |
| 21004 | ADMIN_ROLE_BUILTIN | 内置管理员角色不可修改或删除 | user-service 角色修改/删除 | 启用（M7） |
| 21005 | ADMIN_ROLE_IN_USE | 该角色下仍有管理员账号，不可删除 | user-service 角色删除 | 启用（M7） |
| 21006 | ADMIN_ACCOUNT_PROTECTED | 该管理员账号受保护，不可执行此操作 | 操作自身 / SUPER_ADMIN 账号保护 | 启用（M7） |
| 21007 | CONFIG_NOT_FOUND | 配置记录不存在 | 字典项 / 公告 / 敏感词不存在 | 启用（M7） |
| 40015 | JOB_SENSITIVE_BLOCKED | 职位内容包含高风险敏感词，请修改后重试 | job-service 提交发布（blockOnHigh） | 启用（M7） |

通用复用：`10002 PARAM_INVALID`（参数/校验非法）、`20003 FORBIDDEN`（无权限访问该功能）、`20005 ACCOUNT_DISABLED`（禁用管理员登录）、`20006 PHONE_ALREADY_REGISTERED`、`21001 USER_NOT_FOUND`。

---

## 5. 前端页面规格（admin-web）

### 5.1 权限与菜单

- 新增 `src/utils/adminPermissions.ts`：`adminMe`（reactive，`GET /api/user/admin/me` 结果）、`loadAdminMe(force?)`（缓存 + 并发去重）、`hasAdminPermission(code)`（`permissions` 含 `*` 或 code）、`resetAdminMe()`。
- `MainLayout.vue`：菜单项绑定权限点（数据总览 `dashboard:view`、数据报表 `analytics:view`、认证审核 `audit:company`、内容风控 `review:content`、举报处理 `report:handle`、招聘会管理 `fair:manage`、用户管理 `user:manage`、管理员与角色 `admin:manage`、操作日志 `log:view`、系统配置 `system:manage`）；仅展示有权限菜单；顶栏角色文案优先显示 `adminMe.roleName`；退出登录调用 `resetAdminMe()`。
- 路由守卫：进入 `/admin/**`（除登录页）前确保 `loadAdminMe()` 完成；`meta.perm` 不满足时重定向到第一个有权限的菜单路由（顺序同菜单），无可访问路由时留在 `/admin/dashboard` 由页面展示错误。

### 5.2 `/admin/roles` 管理员与角色（`AdminRolesView.vue`）

- 页头：标题「管理员与角色」+ 描述（管理员账号管理与 RBAC 角色权限配置）。
- 区块一「管理员账号」：筛选（关键词 / 状态 / 角色）+「新建管理员」；表格：手机号、昵称、角色（roleName，内置角色加软标签）、状态标签、创建时间、操作（修改角色 / 重置密码 / 禁用|启用）。
  - 受保护账号（当前登录者自身、`SUPER_ADMIN` 账号）不显示「修改角色 / 禁用」操作（后端 21006 兜底）。
  - 对话框：新建管理员（手机号、昵称、密码、角色下拉）、修改角色（角色下拉）、重置密码（新密码 + 确认）。
- 区块二「角色权限」：角色表格/卡片（角色名称、编码、描述、权限中文标签列表、管理员数、内置标记、操作：编辑 / 删除）；「新建角色」；编辑对话框：名称、编码（编辑时只读）、描述、按分组（总览 / 审核与风控 / 用户与系统）权限勾选（至少 1 项）；`SUPER_ADMIN` 行操作禁用并提示「内置超级管理员角色不可修改」；`builtin` 或 `userCount > 0` 的角色删除禁用。
- 所有操作成功 `ElMessage.success` 后刷新列表；错误展示后端 `message`。

### 5.3 `/admin/settings` 系统配置（`SystemSettingsView.vue`）

- 页头：标题「系统配置」+ 描述；Tabs / 分段：「数据字典」「公告管理」「风控规则」。
- 数据字典：左侧类型列表（5 类，带启用数）+ 右侧当前类型字典项表格（名称、排序、状态开关、操作 编辑/删除）+「添加字典项」；编辑对话框（名称、排序）。
- 公告管理：筛选（类型/状态/关键词）+「新建公告」；表格（标题、类型标签 公告/横幅、状态标签 已发布/草稿、排序、有效期、更新时间、操作 编辑 / 发布|下线 / 删除）；新建/编辑对话框（标题、类型 radio、内容 textarea、链接、排序、生效起止时间 `el-date-picker type="datetime"` 可空、保存时转 ISO-8601 带时区；新建默认草稿）。
- 风控规则：上方「规则配置」卡片（启用本地敏感词检测 switch、命中高风险敏感词禁止提交 switch、「保存规则」）；下方「敏感词库」：筛选（关键词/风险等级/状态）+「批量添加」「添加敏感词」；表格（敏感词、分类、风险等级标签、状态开关、创建时间、操作 编辑/删除）；添加/编辑对话框（敏感词、分类下拉：违禁词/虚假高薪/歧视性表述/传销刷单/违规收费/夸大承诺/其他、风险等级下拉 HIGH 高风险 / MEDIUM 中风险 / LOW 低风险）；批量对话框（textarea 每行一个词 + 分类 + 等级 → 提示 `新增 X 个，跳过 Y 个`）。
- 视觉沿用「云图与坐标纸」：`page-head`、`zpy-card admin-panel`、`filter-bar`、`data-table`、`pagination-wrap`、软色 `el-tag`、`ZpyEmpty` 空态。

### 5.4 hr-web / h5-web

见 §3.3。

---

## 6. 验收要点（M7）

- 后端单测：`zpy-common`（perms claim 往返 + `AdminPermissions`）、`zpy-user-service`（角色/管理员/字典/公告/敏感词/规则配置服务与控制器 + 权限点校验）、`zpy-job-service`（`RiskClient` 解析与降级、`JobService.submit` 合并规则与 40015）；全模块 `mvn test` 保持既有用例全绿。
- E2E（新增 `scripts/e2e/e2e_m7.py`，经网关 18080，真实中间件）：
  1. 超级管理员登录 → `/api/user/admin/me` 权限含 `*`；权限点目录 10 项；角色列表 3 内置。
  2. 角色 CRUD + 校验（重复 code 21003、改/删 SUPER_ADMIN 21004、删除被引用角色 21005）。
  3. 创建自定义角色 + 管理员账号 → 新管理员登录后：有权限接口 200、无权限接口 20003（跨服务验证：内容风控放行、认证审核/系统配置/用户管理拒绝）；修改角色权限后**重新登录**生效；禁用管理员后登录 20005；启用恢复；重置密码后旧密码 20004 / 新密码成功；自身与 SUPER_ADMIN 账号保护 21006。
  4. 字典：新增 → 公开 `/api/user/dicts` 可见 → 改名/排序/停用后公开不可见 → 删除（不存在 21007；非法 type 10002）。
  5. 公告：新建公告/横幅/未到生效期各 1 → `/api/user/announcements/active` 仅返回生效项且按 sortOrder → 下线后消失；非法 linkUrl / 时间区间 10002。
  6. 风控：`risk-config` 读写；敏感词单增、重复 10002、批量（去重/跳过）、停用后内部接口不返回；`blockOnHigh=true` 时含高风险敏感词职位提交 → 40015 且状态仍 DRAFT；`blockOnHigh=false` 时提交 → 进入 REVIEWING 且 review 的 `riskLevel=HIGH`、`hitItems` 含本地敏感词（AI 结果合并）；恢复配置与清理测试数据。
  7. 回归：既有 `e2e_m1_m2.py`（35/35）、`e2e_m3.py`（19/19）复跑通过。
- UI（新增 `scripts/e2e/ui_check_m7.mjs` + 截图）：headless Chrome 登录 admin → `/admin/roles` 展示管理员表格与角色列表、新建角色对话框可打开、无控制台异常；`/admin/settings` 三个 Tab 均渲染（字典项、公告/风控表格或空态）；截图存 `docs/acceptance/screenshots/admin_roles.png`、`admin_settings_dicts.png`、`admin_settings_risk.png`（名称可微调）。
- 文档：`docs/M7_CONTRACTS.md`（本文件）、`docs/error-codes.md` 新增码、PRD v1.7 修订记录、`docs/ACCEPTANCE_M1-M3.md` §3.6、README 状态。
