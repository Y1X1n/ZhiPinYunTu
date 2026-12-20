# 智聘云图 AI 服务（ai-service）

智聘云图（AI 驱动智能招聘平台）的 Python · FastAPI AI 服务（端口 **8200**），承接 PRD 7.5「AI 服务层」全部能力：
简历解析、职位匹配（向量检索 / 匹配评估 / 推荐）、知识图谱、AI 面试助手、语音 ASR/TTS、智能问答、招聘分析、内容合规识别。

> **当前状态：M0 骨架（v0.1.0）**
> - 全部 15 个业务接口已按 PRD 7.5 需求编号完成路由占位，**未实现能力统一返回 HTTP 501**：
>   `{"code":"NOT_IMPLEMENTED","message":"<里程碑> 待实现","requirement":"<需求编号>"}`；
> - 骨架**不返回任何编造的解析 / 评分 / 推荐结果**，也**不发起任何 LLM / 外部 API 调用**；
> - 已具备：配置加载（`DEEPSEEK_*` / `NEO4J_*`）、`/healthz` 健康检查、DeepSeek 客户端封装骨架
>   （`app/services/llm.py`，仅构造与 `chat_json` 框架）；
> - 真实能力按 M1 / M2 / M3 逐步实现（见下方接口清单「状态」列）。

## 1. 环境要求

- Python 3.13（本机 `E:\Develop\Python`）
- 依赖安装走 PyPI；国内网络较慢时可加 `-i https://pypi.tuna.tsinghua.edu.cn/simple`

## 2. 本地启动（Windows Git Bash）

```bash
cd ai-service
python -m venv .venv
.venv/Scripts/python -m pip install -r requirements.txt
cp .env.example .env        # 按需填入 DEEPSEEK_API_KEY 等；本地开发可留空
.venv/Scripts/python -m uvicorn app.main:app --port 8200
```

- 健康检查：`curl http://localhost:8200/healthz`
  → `{"status":"ok","service":"ai-service","llm_configured":false}`
- 交互式接口文档（FastAPI 自动生成）：<http://localhost:8200/docs>
- 依赖锁定：`requirements.txt` 固定顶层依赖版本；`requirements.lock` 为 `pip freeze` 全量快照。
- 提示：`DEEPSEEK_API_KEY` 留空时 `/healthz` 返回 `llm_configured: false`，服务仍可正常启动与访问接口占位；
  后续 M1 实现 LLM 调用后，未配置 Key 调用 LLM 能力会返回明确错误（`LLMNotConfiguredError` → 50xxx 错误码）。

## 3. 环境变量

配置由 `app/core/config.py`（pydantic-settings）加载：真实环境变量优先于 `ai-service/.env`；
`.env` 不入库（见 `.gitignore`），仅提交 `.env.example`。

| 变量 | 默认值 | 说明 |
| --- | --- | --- |
| `APP_ENV` | `dev` | 运行环境：`dev` 时开启本地前端 CORS（localhost 5173 / 5174 / 5175）；其他值不开启 |
| `DEEPSEEK_API_KEY` | 空 | DeepSeek API Key（LLM 与全家桶工具 API 共用，PRD D4）；为空即 `llm_configured=false` |
| `DEEPSEEK_BASE_URL` | `https://api.deepseek.com` | DeepSeek OpenAI 兼容接口地址 |
| `DEEPSEEK_CHAT_MODEL` | `deepseek-chat` | 对话 / 结构化输出模型 |
| `DEEPSEEK_ASR_MODEL` | 空 | ASR 模型名（待定，PRD D1），确定前留空 |
| `DEEPSEEK_TTS_MODEL` | 空 | TTS 模型名（待定，PRD D1），确定前留空 |
| `NEO4J_URI` | `bolt://localhost:7687` | Neo4j Bolt 地址（技能图谱，PRD D17） |
| `NEO4J_USER` | `neo4j` | Neo4j 用户名 |
| `NEO4J_PASSWORD` | 空 | Neo4j 密码（本地 compose 默认值见 `deploy/.env.example`） |

## 4. 接口清单（M0 骨架）

所有业务接口均为 `POST`，请求体可选、所有字段可选且允许透传额外字段（骨架阶段不校验业务字段，
统一接受可选 `traceId` 用于链路追踪；正式请求 / 响应与结构化输出校验模型随对应里程碑在 `app/schemas/` 定稿）。

未实现接口统一返回 **HTTP 501**：`{"code":"NOT_IMPLEMENTED","message":"<里程碑> 待实现","requirement":"<需求编号>"}`。

| 方法 | 路径 | 需求编号 | 能力 | 优先级 | 状态 |
| --- | --- | --- | --- | --- | --- |
| POST | `/api/ai/resume/parse` | AI-PRS-01 | 附件简历解析（结构化字段 + 置信度 / 原文定位） | P0 | M0 占位（501）· M1 待实现 |
| POST | `/api/ai/matching/embed` | AI-MTC-01 | 简历 / 岗位画像 Embedding 写入 Milvus | P0 | M0 占位（501）· M1 待实现 |
| POST | `/api/ai/matching/evaluate` | AI-MTC-02 | 匹配评估（总分 0–100 + 维度分 + 推荐理由） | P0 | M0 占位（501）· M1 待实现 |
| POST | `/api/ai/matching/recommend` | AI-MTC-03 | 职位推荐 / 候选人推荐（HR 侧为 P1） | P0 / P1 | M0 占位（501）· M1 待实现 |
| POST | `/api/ai/kg/build` | AI-KG-01 | 技能图谱构建（Neo4j） | P1 | M0 占位（501）· M3 待实现 |
| POST | `/api/ai/kg/recall` | AI-KG-02 | 图谱关系召回（技能扩展 / 相似候选人） | P1 | M0 占位（501）· M3 待实现 |
| POST | `/api/ai/interview/questions` | AI-INT-01 | 面试出题（含考察维度、难度分布；默认 5 题可配） | P0 | M0 占位（501）· M2 待实现 |
| POST | `/api/ai/interview/followup` | AI-INT-02 | 面试追问决策（每题追问上限 1–2 次可配） | P0 | M0 占位（501）· M2 待实现 |
| POST | `/api/ai/interview/score` | AI-INT-03 | 作答评分（维度分、要点覆盖、评语） | P0 | M0 占位（501）· M2 待实现 |
| POST | `/api/ai/interview/report` | AI-INT-04 | 面试评估报告（综合评分、优势 / 风险、录用建议） | P0 | M0 占位（501）· M2 待实现 |
| POST | `/api/ai/voice/asr` | AI-VOC-01 | 语音识别 ASR（DeepSeek 全家桶 API） | P0 | M0 占位（501）· M2 待实现 |
| POST | `/api/ai/voice/tts` | AI-VOC-02 | 语音合成 TTS（DeepSeek 全家桶 API） | P1 | M0 占位（501）· M2 待实现 |
| POST | `/api/ai/qa/chat` | AI-QA-01 | 智能问答（多轮对话 + 流式输出） | P1 | M0 占位（501）· M3 待实现 |
| POST | `/api/ai/analysis/insight` | AI-ANL-01 | 招聘分析洞察（趋势解读、漏斗瓶颈、优化建议） | P1 | M0 占位（501）· M3 待实现 |
| POST | `/api/ai/compliance/check` | AI-CRC-01 | 内容合规识别（风险等级 + 命中项） | P0 | M0 占位（501）· M1 待实现 |
| GET | `/healthz` | — | 健康检查（服务状态 + LLM Key 是否已配置） | — | 可用 |

说明：

- 里程碑归属依据 PRD 第 11 章（M1 正向闭环 / M2 回程闭环 / M3 运营与增强）。AI-KG-01/02 为 P1 图谱增强能力
  （PRD D17：P0 不依赖图谱也能闭环），暂归 M3，排期以里程碑评审为准。
- AI-QA-02（上下文接入）并入 `/api/ai/qa/chat` 的可选 `context` 字段；AI-VOC-03（工具能力适配层）为内部模块
  （M2 接入 `app/services/tools.py`），不单独暴露 HTTP 接口。
- 501 响应示例：

```bash
curl -i -X POST http://localhost:8200/api/ai/matching/evaluate \
  -H "Content-Type: application/json" -d '{}'
# HTTP/1.1 501 Not Implemented
# {"code":"NOT_IMPLEMENTED","message":"M1 待实现","requirement":"AI-MTC-02"}
```

## 5. 目录结构

```text
ai-service/
├─ app/
│  ├─ main.py               FastAPI 装配、CORS（仅 dev 开启）、注册全部 routers、GET /healthz
│  ├─ core/
│  │  ├─ config.py          pydantic-settings 配置（DEEPSEEK_* / NEO4J_* / APP_ENV），llm_configured 属性
│  │  └─ errors.py          统一错误响应构造（当前仅 501 未实现占位）
│  ├─ routers/              按能力拆分路由：resume / matching / kg / interview / voice / qa / analysis / compliance
│  ├─ schemas/              pydantic 请求 / 响应模型（common 基类 + 各能力请求占位）
│  └─ services/
│     └─ llm.py             DeepSeek OpenAI 兼容客户端封装骨架（仅构造 + chat_json 框架，不发请求）
├─ .env.example             环境变量模板（无真实 Key）
├─ .gitignore               .venv/、__pycache__/、.env、logs/ 等
├─ requirements.txt         顶层依赖（版本锁定）
├─ requirements.lock        pip freeze 全量快照
└─ README.md
```

后续随 M1+ 接入：`app/services/`（tools.py、embedding、milvus、neo4j）、`app/prompts/`（版本化提示词模板）、
`tests/`（pytest 单测，外部调用打桩）。

## 6. 依赖说明（DEV_STANDARDS §1.3）

| 依赖 | 版本 | 用途 | 许可证 |
| --- | --- | --- | --- |
| fastapi | 0.168.3 | Web 框架 / OpenAPI 文档 | MIT |
| uvicorn[standard] | 0.58.0 | ASGI 服务器 | BSD-3-Clause |
| httpx | 0.29.0 | 异步 HTTP 客户端（后续外部工具 API 调用） | BSD-3-Clause |
| pydantic-settings | 2.16.4 | 环境变量 / `.env` 配置加载 | MIT |
| python-multipart | 0.0.37 | multipart 表单与文件上传支持 | Apache-2.0 |
| openai | 3.74.1 | DeepSeek OpenAI 兼容 SDK（LLM 调用） | Apache-2.0 |
| neo4j | 6.4.1 | Neo4j 官方驱动（技能图谱 AI-KG-01/02） | Apache-2.0 |
| langgraph | 1.3.5 | 多智能体 / 工具调用编排（PRD HUB-02；M0 仅预装，运行代码尚未引用，M1+ 接入） | MIT |
| langchain-core | 1.9.5 | LangGraph 基础抽象（同上） | MIT |

- 维护活跃度：以上均为各领域主流、持续活跃维护的开源库（FastAPI / Pydantic / OpenAI SDK / Neo4j 官方驱动 / LangChain 生态）。
- 无额外计费服务或付费依赖（用户红线）。`langgraph` / `langchain-core` 经清华镜像可正常安装、与核心依赖无冲突；
  其传递依赖含 `langsmith` SDK（仅在显式开启 tracing 环境变量时上报，默认关闭、不产生外部调用）。
- 体积 / 性能风险：`langgraph` + `langchain-core` 及传递依赖合计约十余 MB，仅影响安装体积，不影响运行时性能；
  M0 阶段未在运行代码中 import，如后续评估不需要可随时移除，不影响核心接口。
- 版本统一：`requirements.txt` 锁定顶层依赖版本，完整传递依赖快照见 `requirements.lock`（安装时可加
  `-i https://pypi.tuna.tsinghua.edu.cn/simple` 加速）。

## 7. 后续接入（M1+）

- `app/services/llm.py`：补齐 `chat_json` 真实调用（连接 / 读取超时、有限重试与指数退避、熔断降级、
  pydantic 结构化输出校验、traceId / 模型 / token 用量 / 耗时 / 结果状态观测日志）。
- `app/services/`：`tools.py`（AI-VOC-03 工具能力适配层：ASR/TTS 密钥配置、超时重试、限流与用量统计、失败降级）、
  `embedding`、`milvus`、`neo4j` 封装；`app/prompts/` 版本化提示词模板。
- `app/schemas/`：各接口正式请求 / 响应模型与结构化输出校验模型；错误体扩展为
  `{"code":"AI_TIMEOUT","message":"...","requirement":"...","traceId":"..."}` 并与后端 50xxx 错误码对齐
  （见 `docs/error-codes.md`）。
- 测试：pytest 单测 + 外部调用打桩；验收按 PRD 12.1 真实调用 DeepSeek API。
