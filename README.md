# 智聘云图（ZhiPinYunTu）

AI 驱动的智能招聘平台：招聘端 Web（PC）/ 应聘端 Web（H5）/ 管理端 Web（PC）+ Java 微服务 + Python AI 服务。

仓库：https://github.com/Y1X1n/ZhiPinYunTu （阶段性完成即 commit + push 到 `main`）

- 产品需求文档：[docs/PRD.md](docs/PRD.md)（v1.7，决策 D1–D21 已全部确认）
- 开发规范与约束：[docs/DEV_STANDARDS.md](docs/DEV_STANDARDS.md)
- 错误码登记表：[docs/error-codes.md](docs/error-codes.md)
- 接口契约：[M1_CONTRACTS.md](docs/M1_CONTRACTS.md) · [M2_CONTRACTS.md](docs/M2_CONTRACTS.md) · [M3_CONTRACTS.md](docs/M3_CONTRACTS.md) · [M4](docs/M4_CONTRACTS.md) · [M5](docs/M5_CONTRACTS.md) · [M6](docs/M6_CONTRACTS.md) · [M7](docs/M7_CONTRACTS.md)
- 设计系统：[docs/DESIGN_SYSTEM.md](docs/DESIGN_SYSTEM.md)（云图设计系统：暖纸底 + 墨蓝单强调色 + 宋体品牌字 + 坐标环/等高线签名；共享主题 `frontend/packages/shared/src/theme.css`）
- **验收报告（M0–M3）**：[docs/ACCEPTANCE_M1-M3.md](docs/ACCEPTANCE_M1-M3.md)（含 E2E 结果与截图）
- **当前状态**：M0–M6 + 语音补齐（D21）+ 管理端「用户与系统」补全（M7）全部完成并通过运行期验收（E2E 35/35 + 19/19 + 18/18 + 26/26 + 18/18 + 78/78、UI 检查 60 项、后端单测 1068）；M4–M6 交付：收藏职位、多份简历/可见性、人才搜索、推荐候选人、操作日志、中枢任务观测、Neo4j 技能图谱接口、企业成员协作、面试邀约撤回、企业冻结/解冻、职位到期自动过期；D21：ASR / TTS 真实接入 DeepSeek 工具 API，H5 面试间支持开关式语音播报与录音转 16kHz WAV 转写；M7：RBAC 权限点（10 项）+ 内置角色（超级管理员/审核员/运营）、管理员账号管理、数据字典（hr-web 表单消费）、公告管理（H5 首页展示）、敏感词库与风控规则（job-service 提交联动 + 40015 拦截）。剩余仅供应商/能力受限项（邮件短信、向量召回）与 P2，见验收报告第 4 节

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
