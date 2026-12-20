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
│  │     ├─ router/index.ts               路由表（与 PRD 8.1 一一对应）
│  │     ├─ layouts/MainLayout.vue        侧边菜单 + 顶部栏（el-container / el-menu）
│  │     ├─ components/PlaceholderPage.vue 通用占位页（props: title / requirement）
│  │     ├─ views/LoginView.vue           登录页最简表单骨架
│  │     ├─ api/index.ts                  业务接口层入口占位（转出 @zpy/shared/request）
│  │     └─ styles/global.css
│  ├─ h5-web/                   应聘端 H5（结构同 hr-web；布局为 layouts/H5Layout.vue：底部 van-tabbar）
│  └─ admin-web/                管理端 PC（结构同 hr-web；路由前缀 /admin）
└─ packages/
   └─ shared/                   @zpy/shared 共享包（源码直出 TS，无独立构建步骤）
      └─ src/
         ├─ index.ts            统一出口
         ├─ request.ts          轻量请求封装占位
         └─ types.ts            公共类型
```

## `@zpy/shared` 用途

三端共用的轻量请求封装与公共类型；各 app 以 `"@zpy/shared": "workspace:*"` 依赖引用，**不跨 app 互相 import**（DEV_STANDARDS §7）。源码直出 TypeScript（`exports` 指向 `src/*.ts`），由各 app 的 Vite 打包与 `vue-tsc` 校验，无需单独 build。

- `@zpy/shared/request`
  - `request<T>(path, options)`：`fetch` 封装，baseURL 固定相对路径 `/api`；支持 `params` 查询参数、JSON 请求体（FormData / Blob / string 原样发送）；自动注入 `Authorization: Bearer <token>`（`getToken` / `setToken`，键名 `zpy_token`）。
  - 统一按后端响应体 `{ code, message, data, traceId }` 解析：HTTP 2xx 且 `code === 0` 返回 `data`，否则抛出 `ApiError`（含 HTTP `status` 与业务 `code`）。
  - 另提供 `get` / `post` 语法糖、`API_BASE_URL`、`ApiError`。M0 为占位实现，401 跳登录、错误码统一提示、超时/取消等按规范在 M1 接入真实接口时补齐。
- `@zpy/shared/types`
  - `ApiResult<T>`、`PageQuery`、`PageResult<T>`、`UserRole`（与后端统一响应体 / 分页约定对齐，见 DEV_STANDARDS §4.1、§4.2）。
- 也可从包根统一导入：`import { request } from '@zpy/shared'`。

## M0 骨架说明

- 路由表与 PRD 第 8 章页面清单一一对应（路由路径不得随意修改，要改先改 PRD）。
- 除登录页外全部为占位页：统一显示「页面建设中」+ 页面名 + 对应 PRD 需求编号，不含任何假数据或假业务界面。
- 登录页（hr-web `/login`、h5-web `/h5/login`、admin-web `/admin/login`）为最简表单骨架（手机号 + 密码 + 提交按钮），提交仅提示「M0 骨架，接口待接入」，不调用接口、不伪造登录成功。
- H5 已设置 `viewport`（`width=device-width, initial-scale=1, viewport-fit=cover`）与底部 tabbar（首页 / 职位 / 投递 / 消息 / 我的）。
