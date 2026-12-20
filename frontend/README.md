# 智聘云图 · 前端（frontend）

pnpm workspace 单仓，包含三端应用与一个共享包。技术栈：Vue 3（`<script setup lang="ts">`）+ Vite + TypeScript + Vue Router + Pinia；PC 端 UI 用 Element Plus，H5 端 UI 用 Vant。文案仅中文（PRD D16）。

## 三端说明

| 应用（包名） | 端 | 技术 | dev 端口 | 路由前缀 | 对应 PRD |
| --- | --- | --- | --- | --- | --- |
| `hr-web` | 招聘端 Web（PC） | Vue 3 + Vite + TS + Vue Router + Pinia + Element Plus | 5173 | `/`（如 `/login`、`/dashboard`） | PRD 8.1 |
| `h5-web` | 应聘端 Web（H5，按 375px 设计适配） | Vue 3 + Vite + TS + Vue Router + Pinia + Vant | 5174 | `/h5` | PRD 8.2 |
| `admin-web` | 管理端 Web（PC） | Vue 3 + Vite + TS + Vue Router + Pinia + Element Plus | 5175 | `/admin` | PRD 8.3 |

开发代理：三端 `vite.config.ts` 均把 `/api` 代理到网关 `http://localhost:18080`（见 `docs/DEV_STANDARDS.md` §2.1、§7；网关端口变更需同步本文件与规范）。`server.open` 固定为 `false`，启动 dev server **不会**自动打开浏览器；`strictPort: true`，端口被占用时直接报错而非漂移。

## 环境要求

- Node.js >= 24（当前 v24.11.1）
- pnpm 12（`packageManager: pnpm@12.26.0`）

## 常用命令

```bash
cd frontend
pnpm install

# 启动开发服务器（三选一，均不会自动弹浏览器）
pnpm --filter hr-web dev       # 招聘端 PC   http://localhost:5173
pnpm --filter h5-web dev       # 应聘端 H5   http://localhost:5174
pnpm --filter admin-web dev    # 管理端 PC   http://localhost:5175

# 构建与类型检查
pnpm -r build                  # 三端依次执行 vue-tsc --noEmit && vite build（产物 apps/*/dist）
pnpm -r typecheck              # 仅类型检查（含 @zpy/shared）
pnpm --filter hr-web build     # 单独构建某一端
```

依赖版本统一在 `pnpm-workspace.yaml` 的 `catalog` 中维护（各包 `package.json` 写 `"catalog:"`）：`vue ^3.5.48`、`vue-router ^4.6.5`、`pinia ^3.0.4`、`element-plus ^2.14.10`、`vant ^4.10.2`、`vite ^8.4.4`、`@vitejs/plugin-vue ^6.1.2`、`typescript ~5.9.3`、`vue-tsc ^3.4.4`。

## 目录结构

```text
frontend/
├─ package.json                 workspace 根（private，scripts 使用 pnpm -r）
├─ pnpm-workspace.yaml          包范围（apps/*、packages/*）+ catalog 统一版本
├─ .gitignore
├─ apps/
│  ├─ hr-web/                   招聘端 PC
│  │  ├─ index.html
│  │  ├─ vite.config.ts         端口 5173；/api → http://localhost:18080；server.open=false
│  │  ├─ tsconfig.json
│  │  └─ src/
│  │     ├─ main.ts / App.vue
│  │     ├─ router/index.ts               路由表（PRD 8.1，含 /jobs/:id/edit）+ 登录/角色守卫 beforeEach
│  │     ├─ layouts/MainLayout.vue        侧边菜单 + 顶部栏（当前昵称 + 退出登录）
│  │     ├─ components/PlaceholderPage.vue 通用占位页（props: title / requirement）
│  │     ├─ components/ResumeSnapshotPanel.vue 候选人简历快照展示（投递快照各分区，空态友好）
│  │     ├─ views/LoginView.vue           登录 / 注册（接真实接口，仅 HR 可登录）
│  │     ├─ views/DashboardView.vue       工作台（HR-WS-01 轻量版：认证状态 / 职位统计 / 最新投递）
│  │     ├─ views/OnboardingView.vue      企业认证（HR-ENT-01 ~ 03：资料表单 + 资质上传 + 提交认证）
│  │     ├─ views/JobListView.vue         职位管理列表（HR-JOB-04 / 03：筛选 / 分页 / 状态行操作）
│  │     ├─ views/JobEditView.vue         职位新建 / 编辑（HR-JOB-01 ~ 03：AI 生成描述与画像 + 提交发布）
│  │     ├─ views/CandidateListView.vue   候选人列表（HR-CAND-01 / 03：职位 / 状态筛选 + 匹配分占位）
│  │     ├─ views/CandidateDetailView.vue 候选人详情（HR-CAND-02 / 03 / 04：评分卡片 / 简历快照 / 时间线 / 标记不合适）
│  │     ├─ api/index.ts                  业务接口层入口（转出 @zpy/shared + 各业务域 API）
│  │     ├─ api/company.ts | job.ts | application.ts  企业 / 职位 / 投递候选人 API 与类型
│  │     ├─ constants/labels.ts           状态枚举中文映射与 el-tag 类型
│  │     ├─ utils/format.ts               时间 / 薪资 / 错误信息格式化
│  │     └─ styles/global.css
│  ├─ h5-web/                   应聘端 H5（结构同 hr-web；布局为 layouts/H5Layout.vue：底部 van-tabbar）
│  │  └─ src/views/MeView.vue             「我的」页（展示昵称/手机号 + 退出登录，经 /api/user/me 刷新）
│  └─ admin-web/                管理端 PC（结构同 hr-web；路由前缀 /admin，仅 ADMIN 可登录）
└─ packages/
   └─ shared/                   @zpy/shared 共享包（源码直出 TS，无独立构建步骤）
      └─ src/
         ├─ index.ts            统一出口
         ├─ request.ts          请求封装（/api 前缀、自动带 token、统一错误 ApiError）
         ├─ auth.ts             登录态本地存储（zpy_token / zpy_user）
         ├─ api/auth.ts         认证 API：login / register / fetchMe
         └─ types.ts            公共类型（含 AuthUser / AuthResult）
```

## `@zpy/shared` 用途

三端共用的轻量请求封装与公共类型；各 app 以 `"@zpy/shared": "workspace:*"` 依赖引用，**不跨 app 互相 import**（DEV_STANDARDS §7）。源码直出 TypeScript（`exports` 指向 `src/*.ts`），由各 app 的 Vite 打包与 `vue-tsc` 校验，无需单独 build。

- `@zpy/shared/request`
  - `request<T>(path, options)`：`fetch` 封装，baseURL 固定相对路径 `/api`；支持 `params` 查询参数、JSON 请求体（FormData / Blob / string 原样发送）；自动注入 `Authorization: Bearer <token>`（读取 `zpy_token`）。
  - 统一按后端响应体 `{ code, message, data, traceId }` 解析：HTTP 2xx 且 `code === 0` 返回 `data`，否则抛出 `ApiError`（含 `code`、`message`、`httpStatus`，保留 `status` 别名）；网络异常抛出 `ApiError('网络异常，请检查网络连接后重试', -1, 0)`。
  - HTTP 401 或业务码 `20001` 时清除本地登录态（token + user），**不在此处硬跳转**，由调用方或路由守卫重定向登录页。
  - 另提供 `get` / `post` 语法糖、`API_BASE_URL`、`ApiError`、`UNAUTHENTICATED_CODE`；兼容转出 `getToken` / `setToken` / `TOKEN_STORAGE_KEY`。
- `@zpy/shared/auth`
  - 登录态本地存储（localStorage，SSR / 隐私模式安全）：token 键 `zpy_token`、用户 JSON 键 `zpy_user`；`getToken` / `setToken` / `getUser` / `setUser` / `setAuth(token, user)` / `clearAuth()`。
- `@zpy/shared/api/auth`
  - `login(phone, password)` → `POST /api/user/auth/login`；`register({ phone, password, role, nickname })` → `POST /api/user/auth/register`（role 仅 `HR | SEEKER`）；`fetchMe()` → `GET /api/user/me`（兼容 `data` 直接为 user 或 `{ user }` 两种结构）。
  - 三个函数只返回数据、不写本地存储；登录 / 注册成功后由调用方校验角色与本端匹配再 `setAuth`。
- `@zpy/shared/types`
  - `ApiResult<T>`、`PageQuery`、`PageResult<T>`、`UserRole`（`SEEKER | HR | ADMIN`）、`AuthUser`、`AuthResult`、`RegisterPayload`（与后端统一响应体 / 分页 / 登录契约对齐，见 DEV_STANDARDS §4.1–§4.3）。
- 也可从包根统一导入：`import { request, login, setAuth, getUser } from '@zpy/shared'`；各 app 的 `src/api/index.ts` 统一转出上述成员。

## M0 骨架说明

- 路由表与 PRD 第 8 章页面清单一一对应（路由路径不得随意修改，要改先改 PRD）。
- 登录页已接入真实接口（M0-3）：三端登录页（hr-web `/login`、h5-web `/h5/login`、admin-web `/admin/login`）调用 `POST /api/user/auth/login`，表单校验（手机号 11 位、密码 ≥ 8 位）、提交 loading、错误直接展示后端 `message`；登录成功但角色不匹配本端（hr-web 仅 `HR`、admin-web 仅 `ADMIN`、h5-web 仅 `SEEKER`）时提示「该账号不可登录本端」且不保存 token。
- hr-web 与 h5-web 登录页支持「登录 / 注册」切换（注册分别固定 `role=HR` / `role=SEEKER`，注册成功即自动登录跳转）；admin-web 仅登录。
- 路由守卫（三端 `router/index.ts` 的 `beforeEach`）：无 token 或 user 缺失访问非登录页 → 本端登录页（带 `redirect` query）；已登录访问登录页 → 本端首页；本地角色与本端不匹配 → 清登录态回登录页。
- 登出：hr-web / admin-web 顶栏显示当前昵称 + 「退出登录」；h5-web `/h5/me` 为真实「我的」页（昵称 / 手机号 / 角色 / 状态 + 退出登录），点击清除登录态并跳本端登录页。
- 除登录页、h5-web「我的」页与下方 hr-web M1 页面外仍为占位页：统一显示「页面建设中」+ 页面名 + 对应 PRD 需求编号，不含任何假数据或假业务界面。
- H5 已设置 `viewport`（`width=device-width, initial-scale=1, viewport-fit=cover`）与底部 tabbar（首页 / 职位 / 投递 / 消息 / 我的）。

## M1 招聘端（hr-web）业务页面

按 `docs/M1_CONTRACTS.md` §9.1 实现，全部接入真实接口（请求经 `@zpy/shared`，错误提示走 `ApiError.message`，无写死假数据）：

| 路由 | 页面 | 对接接口 |
| --- | --- | --- |
| `/dashboard` | 工作台 | `GET /api/company/companies/mine`、`GET /api/job/jobs/mine?pageSize=100`、`GET /api/application/applications?pageSize=5`（各自静默降级） |
| `/onboarding` | 企业认证 | `GET/PUT /api/company/companies/mine`、`POST .../mine/submit`、`POST /api/company/files`（`el-upload` 自定义 `http-request`，jpg/jpeg/png/pdf ≤10MB，维护 `qualFiles`）；`certStatus` 标签 + 驳回原因，`REVIEWING` 只读、`APPROVED` 展示「去发布职位」 |
| `/jobs` | 职位管理 | `GET /api/job/jobs/mine`（状态筛选 + 分页 10）；行操作：编辑、提交发布（确认弹窗）、暂停 / 恢复、下线（确认）；`REJECTED` 行展示驳回原因 |
| `/jobs/new`、`/jobs/:id/edit` | 职位新建 / 编辑 | `POST /api/job/jobs`、`PUT /api/job/jobs/{id}`、`GET .../{id}/manage`、`POST .../{id}/generate`（AI 生成描述与画像，新建时先自动保存草稿）、`POST .../{id}/submit` |
| `/candidates` | 候选人列表 | `GET /api/application/applications`（职位 / 状态筛选 + 分页 10）；职位下拉来自 `GET /api/job/jobs/mine?pageSize=100`；点击行进入详情 |
| `/candidates/:applicationId` | 候选人详情 | `GET /api/application/applications/{id}`（HR 视角：总分 + 5 维度 + 理由、简历快照、时间线、M2 摘要字段 conversationId / latestInvite / offer）、`POST .../reject {remark}`（标记不合适）、`POST .../conversation`（发起/进入沟通）、`POST .../interview-invites`（邀请面试 + 最新邀约卡片）、`POST .../offer`（发放 Offer + Offer 摘要卡片） |

按 `docs/M2_CONTRACTS.md` §4.1 新增 M2 页面（均接入真实接口）：`/messages` 沟通会话（会话列表 + 3 秒增量轮询聊天窗）、`/interviews` 面试管理列表、`/interviews/:id/report` 面试评估报告（兼容 report.items / detail.items / itemScores）、`/offers` Offer 管理列表；对应 API 位于 `api/conversation.ts`、`api/interview.ts`、`api/offer.ts`，状态映射见 `constants/labels.ts`（INVITE_STATUS / OFFER_STATUS / SUGGESTION）。

企业主页、招聘会、数据统计、账号设置等页面仍保留占位页（M3）。
