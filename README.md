# 智聘云图（ZhiPinYunTu）

AI 驱动的智能招聘平台：招聘端 Web（PC）/ 应聘端 Web（H5）/ 管理端 Web（PC）+ Java 微服务 + Python AI 服务。

> **国金证券「识人 · 盘点 · 发展」命题改造**：在原招聘底座上新增独立 `zpy-talent-service`（8110 / `talent_svc`）与 AI 模拟候选人对练、人才盘点规则引擎、证据门禁发展建议，以及 4 张真实 LangGraph 编排图。专项文档：
> - [国金改造 PRD（范围/边界/25 表/页面/排期）](docs/PRD_GUOJIN_ADAPTATION.md) · [跨模块契约](docs/TALENT_CONTRACTS.md) · [项目实施方案](docs/guojin/实施方案.md)
> - [规则与数据字典手册](docs/guojin/规则与数据字典手册.md) · [语音/情绪/非语言表达边界说明](docs/guojin/语音情绪与非语言表达边界说明.md) · [演示逐字稿与评委问答](docs/guojin/演示逐字稿与评委问答QA.md)
> - [国金验收报告（真实实测数据与截图索引）](docs/ACCEPTANCE_GUOJIN.md) · [执行台账](docs/guojin/STATUS.md)
>
> **分支说明**：国金改造全部在 `guojin` 分支；`main` 保持原招聘平台代码。切换分支后请按所选模式构建再启动。
>
> **运行与切换**（4 个脚本均为纯 ASCII，Windows PowerShell 5.1 / PowerShell 7 均可直接执行；启动前确保 `ai-service/.env` 已配 `DEEPSEEK_API_KEY`）：
> - **Docker 全栈容器模式（推荐演示交付）**：`powershell -ExecutionPolicy Bypass -File scripts/guojin/start-docker-demo.ps1`（自动停宿主机本地应用、清 Nacos 残留实例、Maven 打包 + 三端 build + `docker compose -f docker-compose.yml -f compose.app.yml up -d --build` 拉起 10 中间件 + 11 Java + AI + Nginx 共 23 个容器，并执行 `bootstrap_guojin_demo.py`）。加 `-OfflineRuleMode` 即容器离线规则模式；加 `-SkipBuild` 复用已构建 jar/dist。停止应用层（保留中间件与数据）：`scripts/guojin/stop-docker-demo.ps1`。
> - **宿主机进程联调模式**：先 `scripts/guojin/stop-docker-demo.ps1` 停掉 Docker 应用容器，再 `scripts/guojin/start-local.ps1`（`start-local.ps1` 会将 Kafka 切回 `localhost:9092` 单监听供宿主机连接；加 `-OfflineRuleMode` 走离线规则模式，`-SkipBuild` 跳过打包）。停止用 `scripts/guojin/stop-local.ps1`。
> - **显式离线规则模式**：`TALENT_OFFLINE_RULE_MODE=true`（或上述脚本 `-OfflineRuleMode`）时，候选人应答标 `responseSource=RULE_TEMPLATE`、对练报告 `model=OFFLINE_RULE_ENGINE`、盘点洞察 `summarySource=RULE_TEMPLATE`/`model=OFFLINE_RULE_ENGINE`、发展建议 `model=OFFLINE_RULE_ENGINE`（`guardReport`/`aiDraft`），全站横幅提示，绝不伪装大模型；该模式不调 LLM，可在无外部 AI 配额下完整演示三环节。
>
> **三端入口与演示账号**（密码 `Zpy@123456`）：HR 人才工作台 `http://localhost:5173`（王人力 `13988000001`、李投行 `13988000002`、张面试 `13988000003`、赵复核 `13988000004`、陈研究 `13988000005`，登录页默认显示一键填充卡，设 `VITE_DEMO_LOGIN_FILL=false` 可隐藏）；H5 `http://localhost:5174/h5/login`；管理端 `http://localhost:5175/admin/login`。全部自带组织、岗位标准、简历、评价与发展数据均为虚构演示数据，AI 仅作训练与分析参考，人事决策由人作出。

仓库：https://github.com/Y1X1n/ZhiPinYunTu （原招聘平台 `main` 分支；国金改造在 `guojin` 分支，阶段性完成即 commit + push）

> **安全部署说明（非本机演示环境必读）**：仓库内的 `INTERNAL_TOKEN=zpy-internal-dev-token`、`JWT_SECRET=zpy-dev-jwt-secret-…`、管理员 `Admin@123456` 与 PostgreSQL `zpy_dev_password` 均为**公开的开发默认值**，仅供本机演示。对外部署前必须通过环境变量/`deploy/.env` 覆盖 `INTERNAL_TOKEN`、`JWT_SECRET`、`ADMIN_PASSWORD`、`POSTGRES_PASSWORD`，并置于反向代理之后（网关已按 `X-Real-IP` 做限流，仅信任内网/本机代理写入的头）。网关对全部 `/api/<service>/internal/**` 与 AI 私有写接口做外部边界拦截（HTTP 403 + 20003），业务内部调用走内网直连 + `X-Internal-Token`。全新 clone 构建 AI 镜像前需先执行 `python ai-service/scripts/download_embedding_model.py` 下载本地 ONNX 模型（`ai-service/models/` 已 gitignore，缺模型时向量接口如实返回 503 而非伪造结果）。

- 产品需求文档：[docs/PRD.md](docs/PRD.md)（v1.8，决策 D1–D22 已全部确认）
- 开发规范与约束：[docs/DEV_STANDARDS.md](docs/DEV_STANDARDS.md)
- 错误码登记表：[docs/error-codes.md](docs/error-codes.md)
- 接口契约：[M1_CONTRACTS.md](docs/M1_CONTRACTS.md) · [M2_CONTRACTS.md](docs/M2_CONTRACTS.md) · [M3_CONTRACTS.md](docs/M3_CONTRACTS.md) · [M4](docs/M4_CONTRACTS.md) · [M5](docs/M5_CONTRACTS.md) · [M6](docs/M6_CONTRACTS.md) · [M7](docs/M7_CONTRACTS.md) · [M8](docs/M8_CONTRACTS.md)
- 设计系统：[docs/DESIGN_SYSTEM.md](docs/DESIGN_SYSTEM.md)（云图设计系统：暖纸底 + 墨蓝单强调色 + 宋体品牌字 + 坐标环/等高线签名；共享主题 `frontend/packages/shared/src/theme.css`）
- **验收报告（M0–M3）**：[docs/ACCEPTANCE_M1-M3.md](docs/ACCEPTANCE_M1-M3.md)（含 E2E 结果与截图）
- **当前状态**：PRD 全部功能已落地并通过运行期验收（M0–M6 + D21 语音 + M7 管理端用户与系统 + M8 全量补齐；E2E 35/35 + 19/19 + 18/18 + 26/26 + 18/18 + 78/78 + 157/157 = 351 项、UI 检查 88 项、后端单测 1618、AI 服务 0.7.0 无 501 占位；M8 提交经 OCR 代码审查并完成 3 High + 21 Medium 及全部 Low 项修复，见验收 §3.8）。M8 交付：HR 企业主页管理、个人中心/头像/改手机号/账号注销、验证码找回密码（SMTP / Webhook 短信可配置通道）、通知偏好与邮件/短信通知、警告与操作日志补齐、网关 Redis 限流 + Resilience4j 熔断、中枢 AI 并发限流与优先级、求职助手流式输出（SSE）、面试录音回放、AI 趋势预测（HR/平台）、报表导出 CSV、渠道分发/回传（HMAC Webhook + SSRF 防护）+ H5 分享海报、本地 ONNX `bge-small-zh-v1.5` + Milvus 向量召回（职位/人才推荐混合召回，向量写/召回接口需内部 Token）。剩余仅需真实供应商账号/平台协议对接与 CI/容器化等工程化建议，见验收报告第 4 节

## 仓库结构

| 目录 | 内容 |
| --- | --- |
| `deploy/` | 中间件 docker compose：PostgreSQL、Redis、MongoDB、Elasticsearch、对象存储（RustFS，S3 兼容）、Milvus（etcd + 对象存储）、Neo4j、Kafka、Nacos |
| `backend/` | Java 微服务（Maven 多模块）：网关 + 8 个业务服务 + 智能调度中枢 |
| `ai-service/` | Python · FastAPI AI 服务（DeepSeek LLM + ASR/TTS 工具 API） |
| `frontend/` | pnpm 单仓：hr-web（招聘端 PC）、h5-web（应聘端 H5）、admin-web（管理端 PC）、shared |
| `docs/` | PRD、开发规范、错误码登记表 |

## 本地开发

### 1. 中间件（需先启动 Docker Desktop）

```bash
cd deploy
cp .env.example .env    # 按需修改密码；Docker Hub 直连不通时把 *_IMAGE 换成镜像源（如 docker.m.daocloud.io）
docker compose up -d
```

端口：PostgreSQL 5432 · Redis 6379 · MongoDB 27017 · Elasticsearch 9200 · 对象存储 RustFS 9000（控制台 9001）· Milvus 19530 · Neo4j 7687（浏览器 http://localhost:7474）· Kafka 9092 · Nacos 8848（控制台 http://localhost:8848/nacos）

### 2. 后端（JDK17 + Maven 3.9.9）

```bash
export JAVA_HOME=/e/Develop/JDK17
MVN=/c/Users/yixin/.m2/wrapper/dists/apache-maven-3.9.9-bin/33b4b2b4/apache-maven-3.9.9/bin/mvn
cd backend && $MVN -DskipTests package
```

详见 [backend/README.md](backend/README.md)。

### 3. AI 服务（Python 3.13）

```bash
cd ai-service
python -m venv .venv
.venv/Scripts/python -m pip install -r requirements.txt
cp .env.example .env    # 填入 DEEPSEEK_API_KEY
.venv/Scripts/python -m uvicorn app.main:app --port 8200
```

详见 [ai-service/README.md](ai-service/README.md)。

### 4. 前端（Node 24 + pnpm）

```bash
cd frontend
pnpm install
pnpm -r build
pnpm --filter hr-web dev     # 5173 招聘端 PC
pnpm --filter h5-web dev     # 5174 应聘端 H5
pnpm --filter admin-web dev  # 5175 管理端 PC
```

详见 [frontend/README.md](frontend/README.md)。

## 环境变量 / 密钥

- 所有 `.env` 不入库，仅提交 `.env.example`。
- AI 服务需要 `DEEPSEEK_API_KEY`（LLM 与 DeepSeek 全家桶工具 API 共用同一套 Key，决策 D4），通过环境变量或 `ai-service/.env` 注入。
