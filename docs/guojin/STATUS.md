# 国金证券命题改造执行台账（STATUS）

> 持续授权开发台账（用户 2026-12-22 明确「开干、允许多子代理并行开发」）。D23–D34 已确认并入 `docs/PRD.md` v2.0；专项 PRD 为 `docs/PRD_GUOJIN_ADAPTATION.md`，跨代理契约 `docs/TALENT_CONTRACTS.md` v1.0。

## 环境与外部状态（实测）

- Docker Desktop 已通过 `docker desktop start -d` 无窗口拉起，10 个中间件容器已启动并 healthy/up。
- GitHub `origin` 当前直连 `443` 不通（hosts 指向加速器 `127.0.0.1`，加速器未运行）：**按规范不自行修改 hosts**，各阶段在本地正常 commit，加速器恢复后统一 `git push`。
- DeepSeek 余额实测约 **7.32 CNY**：控制策略为单测/Mock 优先迭代，真实 LLM E2E 按里程碑集中跑、精简 prompt 与 token 上限，记录消耗。
- 本地 ONNX `bge-small-zh` + Milvus + `langgraph==1.3.5`（venv 已安装）可用；leader 已在共享 `.venv` 预装 `pytest`，子代理不得并行改共享 `.venv`。
- 构建注意：Windows 下 Maven 与 `vite build` 并发跑时 rolldown 原生进程偶发 `0xC000001D` 退出；前端子代理自测以 `pnpm --filter hr-web typecheck`（vue-tsc）为硬门禁，leader 集成时串行跑 `vite build`。

## 阶段进度

| 阶段 | 状态 | 关键产出 / 验证 | Commit |
| --- | --- | --- | --- |
| G0 契约与骨架 | 进行中→提交 | 25 张表 Flyway V1–V4（PG16 实测建 25 表 + 6 触发器，触发器拒绝 UPDATE 与 `NULLS NOT DISTINCT` 唯一约束实测通过）；`TalentAccessGuard`（按权限行算范围）+ `TalentErrorCode` + `TalentPermissionCatalog` + `TalentAuditService` + `TenantSeed*` + `RuleTrialRunner`；网关路由与 `InternalBoundaryFilter`（order=-200，拒绝外部内部接口与私有 AI 路径）；AI `internal_auth.py` + 3 空 router 挂载 + `_PATH_REQUIREMENTS`；`hr-web` 14 路由、`talentStore`、6 个 API 封装文件、布局菜单与登录演示填充开关 | 见本次 G0 commit |
| G1–G4 Wave 1 并行开发 | 待派发 | 计划 12 个 worktree 并行子代理：4 Java 子域 + 2 AI + 1 Hub + 1 AuditLog + 4 前端页面组；分支由 leader 合并并串行跑构建/单测/E2E | — |

## 合并与验收记录（leader 填写）

（后续每个 wave 合并与复跑结果追加在此文件，不覆盖历史记录。）
