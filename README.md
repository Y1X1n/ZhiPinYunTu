# 智聘云图（ZhiPinYunTu）

AI 驱动的智能招聘平台：招聘端 Web（PC）/ 应聘端 Web（H5）/ 管理端 Web（PC）+ Java 微服务 + Python AI 服务。

> **国金证券「识人 · 盘点 · 发展」命题改造**：在原招聘底座上新增独立 `zpy-talent-service`（8110 / `talent_svc`）与 AI 模拟候选人对练、人才盘点规则引擎、证据门禁发展建议，以及 4 张真实 LangGraph 编排图。专项文档：
> - [国金改造 PRD（范围/边界/25 表/页面/排期）](docs/PRD_GUOJIN_ADAPTATION.md) · [跨模块契约](docs/TALENT_CONTRACTS.md) · [项目实施方案](docs/guojin/实施方案.md)
> - [规则与数据字典手册](docs/guojin/规则与数据字典手册.md) · [语音/情绪/非语言表达边界说明](docs/guojin/语音情绪与非语言表达边界说明.md) · [演示逐字稿与评委问答](docs/guojin/演示逐字稿与评委问答QA.md)
>
> **一键运行**：容器全栈模式用 `scripts/guojin/start-docker-demo.ps1`（自动构建并执行演示引导 `bootstrap_guojin_demo.py`，入口 `http://localhost:5173`）；本地进程联调用 `scripts/guojin/start-local.ps1`。演示 5 账号（密码 `Zpy@123456`）：王人力 `13988000001`、李投行 `13988000002`、张面试 `13988000003`、赵复核 `13988000004`、陈研究 `13988000005`。全部自带组织、岗位标准、简历、评价与发展数据均为虚构演示数据，AI 仅作训练与分析参考，人事决策由人作出。

仓库：https://github.com/Y1X1n/ZhiPinYunTu （阶段性完成即 commit + push 到 `main`）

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
