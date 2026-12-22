# 国金证券命题改造执行台账（STATUS）

> 持续授权开发台账（用户 2026-12-22 明确「开干、允许多子代理并行开发」）。D23–D34 已确认并入 `docs/PRD.md` v2.0；专项 PRD 为 `docs/PRD_GUOJIN_ADAPTATION.md`，跨代理契约 `docs/TALENT_CONTRACTS.md` v1.0。

## 环境与外部状态（实测）

- Docker Desktop 已通过 `docker desktop start -d` 无窗口拉起，10 个中间件容器已启动并 healthy/up。
- GitHub `origin` 当前直连 `443` 不通（hosts 指向加速器 `127.0.0.1`，加速器未运行）：**按规范不自行修改 hosts**，各阶段在本地正常 commit，加速器恢复后统一 `git push`。
- DeepSeek 余额实测约 **7.32 CNY**：控制策略为单测/Mock 优先迭代，真实 LLM E2E 按里程碑集中跑、精简 prompt 与 token 上限，记录消耗。
- 本地 ONNX `bge-small-zh` + Milvus + `langgraph==1.3.5`（venv 已安装）可用；leader 已在共享 `.venv` 预装 `pytest`，子代理不得并行改共享 `.venv`。
- 构建注意：Windows 下 Maven 与 `vite build` 并发跑时 rolldown 原生进程偶发 `0xC000001D` 退出；前端子代理自测以 `pnpm --filter hr-web typecheck`（vue-tsc）为硬门禁，leader 集成时串行跑 `vite build`。

## 阶段进度与合并台账（leader 在 main 亲自复跑核验）

| 开发流 | 分支 | 合并状态 | 子代理自测 + leader 在 main 复验结果 | Merge commit |
| --- | --- | --- | --- | --- |
| G0 基线与契约 | main（直接提交） | 已提交 `70fc423` | 25 表 Flyway 真实 PG16 验证；guard 单测绿；网关与 talent 模块 install 通过；hr-web typecheck/build 通过 | `70fc423` |
| Docker 编排/引导/E2E 基建 | main（leader 直接编写） | 已提交（本地） | 叠加 `compose.app.yml`（23 服务）`docker compose config -q` 校验通过；Python 脚本 py_compile 全过；UI mjs `node --check` 过 | `fe83b00` / `ec77e32` / `2e8ef26` / `b9c956c` / `5a25afc` |
| AUDIT 第 7 源审计聚合 | `feat/talent-audit`（`1a779f4`） | 已合并 | leader 复跑 `zpy-analytics-service test` exit 0；`admin-web typecheck` 0 错误 | `5292357` |
| HUB 三类异步任务中枢 | `feat/talent-hub`（`397de83`） | 已合并 | leader 复跑 `zpy-hub-service test` exit 0（含新增 50 个用例，共 148 项） | 见 git log merge commit |
| AI 候选人对练与评估图 | `feat/ai-talent-coach`（`03c44e2`） | 已合并 | leader 复跑 pytest `37 passed`；子代理真实 DeepSeek 冒烟 2 次（turn 一次过守卫，evaluate 分数复算一致、quote 全子串） | `a695571` |
| AI 知识向量与盘点/发展图 | `feat/ai-talent-kb`（`265ae68`） | 已合并 | leader 在两分支合并后同一进程跑 `pytest tests/ -q` **`74 passed`**；OpenAPI 确认 7 个新 AI 端点全部挂载；子代理真实 Milvus+ONNX 与 2 次真实 DeepSeek 冒烟通过 | merge commit |
| 前端 FE-KB（知识/规则/权限） | `feat/talent-fe-kb`（`6fc214f`） | 已合并 | leader 复跑 `hr-web typecheck` 0 错误 | merge commit |
| 前端 FE-INV（盘点四页） | `feat/talent-fe-inv`（`39f6d06`） | 已合并 | leader 复跑 `hr-web typecheck` 0 错误 | `c30a43f` |
| 前端 FE-DEV（发展三页） | `feat/talent-fe-dev`（`a5f7aa0`） | 已合并 | leader 复跑 `hr-web typecheck` 0 错误 | `7768de1` |
| 前端 FE-COACH（工作台/对练四页） | `feat/talent-fe-coach`（`b3e407a`） | 已合并 | **四组前端全部合并后** leader 在 main 串行跑 `vue-tsc --noEmit` 与 `vite build` **均通过**（14 个新页面路由全部真实实现） | merge commit |

### 仍在进行的后端开发流（并行中）

| 开发流 | 工作树与分支 | 当前真实状态（基于文件与 surefire 报告） |
| --- | --- | --- |
| COACH Java 对练后端（原生 worktree） | `.qoder/worktrees/agent-general-purpose-7d44d97f`（`worktree-agent-general-purpose-7d44d97f`） | 已有 39 个 Java 文件，surefire 报告 7 个测试类（含 CoachServiceTest 34、Internal 14、RuleEngine 12、Guard 9 等）共 **80 项测试 0 失败** |
| DEV Java 发展后端（原生 worktree） | `.qoder/worktrees/agent-general-purpose-61876825`（`worktree-agent-general-purpose-61876825`） | 已有 37 个 Java 文件，surefire 报告 5 个测试类共 **77 项测试 0 失败** |
| KB-ORG Java 知识/组织/权限后端 | `/e/My_project/zpy-wt/kb`（`feat/talent-kb`） | `kb/`、`orgmember/`、`rulecfg/` 与三组 Controller 及测试文件已写入，正在测试阶段 |
| INVENTORY 盘点（拆为三步执行） | 纯内核先行 + 后续两个服务层并行 | 先前单代理两次因吞吐量过低未产出完成，已停止并改为：① `INV-CORE` 纯 Java 内核（解析/12 规则/统计，在 `/e/My_project/zpy-wt/inv-core`，分支 `feat/talent-inv-core`）正在开发；② 内核合并进 main 后，`INV-IMPORT` 与 `INV-APPROVAL` 两个代理基于已存在内核并行写服务与 Controller |

### 工具与环境经验记录

1. Qoder 原生 Agent `isolation: "worktree"` 按 `origin/main`（`2a70c3c`）而不是本地未 push HEAD 建 worktree，且偶发 `Cannot persist worktree creation baseline`。对策：统一由 leader 用 `git worktree add -b <branch> <path> <明确commit>` 创建手工 worktree，并在提示中强制绝对路径与每条 Bash `cd` 到该 worktree；完成后由 leader merge 分支。
2. 含 `node_modules`（pnpm junction）的 worktree 直接 `git worktree remove` 会报 `Directory not empty` 并可能先删掉 `.git` 指针文件留下残余目录；统一在收尾用 PowerShell 删除目录后再 `git worktree prune` 清理注册。
3. 子代理任务 `.output` 文件是 0 字节占位，不能用它判断活跃度；应看 git 文件变化、surefire 报告摘要或真实 `~/.qoder/.../agent-<id>.jsonl` mtime（只看元数据，不读内容）。
4. 大 PRD（1700+ 行）整读会显著拖慢子代理甚至上下文溢出：提示中一律要求 Grep 行号后按 `offset/limit` 切片读，并要求增量 commit 防丢工作。

## 后续待办

1. 合并剩余 Java 后端分支（COACH、DEV、KB、INV-CORE + INV-IMPORT/INV-APPROVAL）→ leader 跑 `mvn -q install` 全量后端测试。
2. 启动本地全栈（Nacos、11 Java、AI 8200、三端前端）→ 跑 `bootstrap_guojin_demo.py` → 按成本保护顺序跑 `run_all_gj_e2e.py`（g1/g3/g4 确定性 → g2/flow 真实 LLM）→ 跑 `ui_check_talent.mjs` → 复跑原 M1–M8 回归脚本。
3. 视测试结果补齐离线规则模式覆盖度与安全审查（可跑 `ocr` 或代码审查子代理），写 `docs/ACCEPTANCE_GUOJIN.md` 真实验收报告与截图。
4. GitHub 推送当前因加速器未运行失败（hosts 指向 `127.0.0.1`），按纪律不修改 hosts；待用户启动加速器后统一 push 所有本地 commit。
