# 智聘云图 AI 服务（ai-service）

智聘云图（AI 驱动智能招聘平台）的 Python · FastAPI AI 服务（端口 **8200**），承接 PRD 7.5「AI 服务层」全部能力：
简历解析、职位匹配（向量检索 / 匹配评估 / 推荐）、知识图谱、AI 面试助手、语音 ASR/TTS、智能问答、招聘分析、内容合规识别。

> **当前状态：M8 全量补齐（v0.7.0，PRD D22）—— PRD 7.5 全部 AI 能力已真实落地，无 HTTP 501 占位**
> - **M1 已实现（真实调用 DeepSeek，结构化 JSON + pydantic 校验）**：
>   `POST /api/ai/job/generate`（AI-JOB-01）、`POST /api/ai/compliance/check`（AI-CRC-01）、
>   `POST /api/ai/matching/evaluate`（AI-MTC-02）、`POST /api/ai/resume/diagnose`（AI-PRS-02）、
>   `POST /api/ai/resume/parse`（AI-PRS-01）；
> - **M2 已实现**：`POST /api/ai/interview/questions`（AI-INT-01）、`POST /api/ai/interview/followup`（AI-INT-02）、
>   `POST /api/ai/interview/score`（AI-INT-03）、`POST /api/ai/interview/report`（AI-INT-04，真实调用 DeepSeek，
>   报告综合分 / 维度分由服务端确定性计算）；`POST /api/ai/voice/asr`（AI-VOC-01，DeepSeek 工具 API
>   `POST /v1/tools/asr`：multipart `file` → `{text, durationMs}`）与 `POST /api/ai/voice/tts`（AI-VOC-02，
>   DeepSeek 工具 API `POST /v1/tools/tts`：`{text, voiceId?, format?}` → `audio/wav` 或 `audio/pcm` 音频流），
>   两者复用 `DEEPSEEK_API_KEY` 与 `DEEPSEEK_BASE_URL`；D21 修正 D20「官方无音频端点」的误判；
> - **M3 已实现（真实调用 DeepSeek）**：`POST /api/ai/qa/chat`（AI-QA-01/02 求职助手多轮问答：简历优化 /
>   面试准备 / 职位解读 / 平台使用答疑，结合 context 简历 / 职位，安全边界与防提示词注入，JSON 校验失败
>   重试一次后降级纯文本）、`POST /api/ai/analysis/insight`（AI-ANL-01 招聘分析洞察：HR / PLATFORM 视角的
>   摘要、关键发现与可执行建议，只引用 stats 中的真实数字）；
> - **M4 已实现（DeepSeek + Neo4j，`neo4j` 官方异步驱动）**：`POST /api/ai/kg/build`（AI-KG-01 技能图谱构建：
>   LLM 技能归一 / 文本技能抽取 → MERGE 写入 `Skill` / `Job` / `Candidate` 节点与 `REQUIRES_SKILL` /
>   `HAS_SKILL` / `RELATED_TO` 共现关系）、`POST /api/ai/kg/recall`（AI-KG-02 图谱关系召回：直接共享 1.0 +
>   `RELATED_TO` 一跳扩展 0.5 打分排序）；Neo4j 连接 / 认证失败返回 HTTP 503 `KG_UNAVAILABLE`，
>   不影响 `/healthz` 与其他接口；
> - **M8 已实现**：`POST /api/ai/qa/chat/stream`（AI-QA-01/02 流式回答：SSE `delta`/`done`/`[DONE]`，流中错误以 error 帧返回）；
>   `POST /api/ai/analysis/forecast`（AI-ANL-02 预测分析：需求趋势 / 招聘难度 / 到岗周期 / 供需缺口 / 风险与行动）；
>   `POST /api/ai/matching/embed`、`POST /api/ai/matching/embed/remove`、`POST /api/ai/matching/recommend`
>   （AI-MTC-01/03：本地 ONNX `bge-small-zh-v1.5` 512 维 embedding + Milvus `zpy_jobs_vec`/`zpy_resumes_vec` 写入与召回；
>   D19 更新为 D22）；缺模型 503 `EMBEDDING_NOT_CONFIGURED`、Milvus 不可用 503 `MILVUS_UNAVAILABLE`；
> - 已具备：配置加载（`DEEPSEEK_*` / `NEO4J_*` / `EMBEDDING_MODEL_DIR` / `MILVUS_URI` / `INTERVIEW_QUESTION_COUNT`）、`/healthz` 健康检查、DeepSeek 客户端
>   （`app/services/llm.py`：连接 10s / 读取 60s 超时、有限重试与指数退避、`response_format=json_object`
>   自动降级、pydantic 结构化校验失败重试一次、纯文本调用 `chat_text`、流式调用 `chat_stream`（M8）、调用观测日志）、
>   Neo4j 图谱服务（`app/services/kg.py`，M4）、本地向量服务（`embedding.py` / `milvus_store.py`，M8）、版本化提示词（`app/prompts/`）、
>   简历附件文本抽取（`pypdf` / `python-docx`）与统一错误体 / 异常处理器。

## 1. 环境要求

- Python 3.13（本机 `E:\Develop\Python`）
- 依赖安装走 PyPI；国内网络较慢时可加 `-i https://pypi.tuna.tsinghua.edu.cn/simple`

## 2. 本地启动（Windows Git Bash）

```bash
cd ai-service
python -m venv .venv
.venv/Scripts/python -m pip install -r requirements.txt
cp .env.example .env        # 填入 DEEPSEEK_API_KEY 等；本地开发可留空（LLM 能力将返回 503）
.venv/Scripts/python -m uvicorn app.main:app --port 8200
# 可选：日志重定向（llm_call 观测日志输出到标准输出）
.venv/Scripts/python -m uvicorn app.main:app --port 8200 > /tmp/zpy-ai.log 2>&1
```

- 健康检查：`curl http://localhost:8200/healthz`
  → `{"status":"ok","service":"ai-service","llm_configured":true}`
- 交互式接口文档（FastAPI 自动生成）：<http://localhost:8200/docs>
- 依赖锁定：`requirements.txt` 固定顶层依赖版本；`requirements.lock` 为 `pip freeze` 全量快照。
- 提示：`DEEPSEEK_API_KEY` 留空时 `/healthz` 返回 `llm_configured: false`，服务仍可正常启动与访问 501 占位；
  调用 M1 已实现的 LLM 能力会返回 HTTP 503 `{"code":"AI_NOT_CONFIGURED",...}`。

## 3. 环境变量

配置由 `app/core/config.py`（pydantic-settings）加载：真实环境变量优先于 `ai-service/.env`；
`.env` 不入库（见 `.gitignore`），仅提交 `.env.example`。

| 变量 | 默认值 | 说明 |
| --- | --- | --- |
| `APP_ENV` | `dev` | 运行环境：`dev` 时开启本地前端 CORS（localhost 5173 / 5174 / 5175）；其他值不开启 |
| `DEEPSEEK_API_KEY` | 空 | DeepSeek API Key（LLM 与全家桶工具 API 共用，PRD D4）；为空即 `llm_configured=false` |
| `DEEPSEEK_BASE_URL` | `https://api.deepseek.com` | DeepSeek OpenAI 兼容接口地址 |
| `DEEPSEEK_CHAT_MODEL` | `deepseek-chat` | 对话 / 结构化输出模型（M1 / M2 / M3 已实现的 LLM 接口均沿用此模型） |
| `INTERVIEW_QUESTION_COUNT` | `5` | **M2 新增**：AI 面试默认出题数量（3–8，默认 5；越界自动钳制，非法值回退默认） |
| `NEO4J_URI` | `bolt://localhost:7687` | Neo4j Bolt 地址（技能图谱，PRD D17） |
| `NEO4J_USER` | `neo4j` | Neo4j 用户名 |
| `NEO4J_PASSWORD` | 空 | Neo4j 密码（本地 compose 默认值见 `deploy/.env.example`） |
| `EMBEDDING_MODEL_DIR` | 空 | **M8 新增**：本地 embedding 模型目录；空时用 `{ai-service}/models/bge-small-zh-v1.5`（运行 `scripts/download_embedding_model.py` 从 `HF_ENDPOINT`（默认 hf-mirror）下载） |
| `MILVUS_URI` | `http://127.0.0.1:19530` | **M8 新增**：Milvus 服务地址（本地 compose 容器 `zpy-milvus`） |
| `MILVUS_TOKEN` | 空 | **M8 新增**：Milvus Token（本地未开启鉴权时为空） |
| `INTERNAL_TOKEN` | `zpy-internal-dev-token` | **M8 审查修复**：向量写/召回内部接口（`/api/ai/matching/embed`、`/embed/remove`、`/recommend`）校验请求头 `X-Internal-Token`，缺失/不符 403 `FORBIDDEN`；job/resume 服务直连调用已携带同值 |

语音能力（AI-VOC-01/02）复用 `DEEPSEEK_API_KEY` 与 `DEEPSEEK_BASE_URL`：ASR 调用 `{DEEPSEEK_BASE_URL}/v1/tools/asr`，
TTS 调用 `{DEEPSEEK_BASE_URL}/v1/tools/tts`，无独立环境变量（PRD D21）。

## 4. 接口清单

所有业务接口均为 `POST`，统一经 `/api/ai/...` 暴露；响应体即接口数据本身（由调用方业务服务直接解析），
错误响应统一为 `{"code":"...","message":"...","requirement":"..."}`（见 §5.1）。

| 方法 | 路径 | 需求编号 | 能力 | 优先级 | 状态 |
| --- | --- | --- | --- | --- | --- |
| POST | `/api/ai/resume/parse` | AI-PRS-01 | 附件简历解析（multipart `file`：PDF / DOCX → 结构化字段） | P0 | **M1 已实现**（pypdf/python-docx + DeepSeek） |
| POST | `/api/ai/resume/diagnose` | AI-PRS-02 | 简历诊断（完整度评分 / 问题清单 / 优化建议 / 匹配建议） | P0 | **M1 已实现**（DeepSeek） |
| POST | `/api/ai/matching/embed` | AI-MTC-01 | 本地 ONNX embedding（512 维）→ 写入 Milvus（`zpy_jobs_vec`/`zpy_resumes_vec`，带 city/category/status/visibility） | P0 | **M8 已实现**（`bge-small-zh-v1.5` + Milvus；缺模型 503 `EMBEDDING_NOT_CONFIGURED`、Milvus 异常 503 `MILVUS_UNAVAILABLE`） |
| POST | `/api/ai/matching/embed/remove` | AI-MTC-01 | 按 type+ids 删除 Milvus 向量 | P0 | **M8 已实现** |
| POST | `/api/ai/matching/evaluate` | AI-MTC-02 | 匹配评估（总分 0–100 + 五维度分 + 理由，服务端加权） | P0 | **M1 已实现**（DeepSeek + Python 加权总分） |
| POST | `/api/ai/matching/recommend` | AI-MTC-03 | 向量召回（sourceType/queryId|queryText → targetType topK，支持 city/category 过滤） | P0 / P1 | **M8 已实现**（Milvus COSINE 检索；业务侧 job/resume 推荐混合召回见 job-service / resume-service） |
| POST | `/api/ai/job/generate` | AI-JOB-01 | 职位描述（JD）与岗位画像生成 | P0 | **M1 已实现**（DeepSeek） |
| POST | `/api/ai/kg/build` | AI-KG-01 | 技能图谱构建（Neo4j：技能归一 / 抽取 → MERGE 写入实体、技能与共现关系） | P1 | **M4 已实现**（DeepSeek + Neo4j；不可用 503 `KG_UNAVAILABLE`） |
| POST | `/api/ai/kg/recall` | AI-KG-02 | 图谱关系召回（技能归一 + 图内对齐 + `RELATED_TO` 一跳扩展打分） | P1 | **M4 已实现**（DeepSeek + Neo4j；不可用 503 `KG_UNAVAILABLE`） |
| POST | `/api/ai/interview/questions` | AI-INT-01 | 面试出题（岗位 + 简历 + 考察重点 → N 题，覆盖 4 个固定维度） | P0 | **M2 已实现**（DeepSeek） |
| POST | `/api/ai/interview/followup` | AI-INT-02 | 面试追问决策（FOLLOW_UP / NEXT；FOLLOW_UP 必填针对性追问） | P0 | **M2 已实现**（DeepSeek） |
| POST | `/api/ai/interview/score` | AI-INT-03 | 作答评分（维度分 0-100、要点覆盖、评语） | P0 | **M2 已实现**（DeepSeek） |
| POST | `/api/ai/interview/report` | AI-INT-04 | 面试评估报告（综合分 / 维度分 Python 计算 + 优势 / 风险 / 录用建议） | P0 | **M2 已实现**（DeepSeek + Python 汇总分） |
| POST | `/api/ai/voice/asr` | AI-VOC-01 | 语音识别 ASR（multipart `file`：16-bit PCM WAV / Ogg Opus，≤8MiB、≤120s → `{text, durationMs}`） | P0 | **M2 已实现 · D21 对齐官方工具 API**（`/v1/tools/asr`；缺 Key 503 `ASR_NOT_CONFIGURED`） |
| POST | `/api/ai/voice/tts` | AI-VOC-02 | 语音合成 TTS（JSON `text`/`voiceId`/`format` → 音频流 `audio/wav` 或 `audio/pcm`） | P1 | **已实现（D21）**（`/v1/tools/tts`；H5 面试间开关式播报） |
| POST | `/api/ai/qa/chat` | AI-QA-01/02 | 求职助手智能问答（多轮对话 + 上下文接入；简历优化 / 面试准备 / 职位解读 / 平台使用） | P1 | **M3 已实现**（DeepSeek；JSON 校验失败重试一次后降级纯文本） |
| POST | `/api/ai/qa/chat/stream` | AI-QA-01/02 | 求职助手流式回答（SSE：`delta` / `done:true` / `[DONE]`，流中错误 `error` 帧） | P1 | **M8 已实现**（`llm.chat_stream`，H5 助手增量渲染） |
| POST | `/api/ai/analysis/insight` | AI-ANL-01 | 招聘分析洞察（HR / PLATFORM 视角：摘要 + 关键发现 + 优化建议） | P1 | **M3 已实现**（DeepSeek） |
| POST | `/api/ai/analysis/forecast` | AI-ANL-02 | 预测分析（需求趋势 / 招聘难度 / 预计到岗周期 / 供需缺口 / 风险与行动，服务端范围钳制） | P2 | **M8 已实现**（DeepSeek；HR / PLATFORM 真实 stats） |
| POST | `/api/ai/compliance/check` | AI-CRC-01 | 内容合规识别（风险等级 + 命中项 + 摘要） | P0 | **M1 已实现**（DeepSeek） |
| GET | `/healthz` | — | 健康检查（服务状态 + LLM Key 是否已配置） | — | 可用 |

说明：

- 里程碑归属依据 PRD 第 11 章（M1 正向闭环 / M2 回程闭环 / M3 运营与增强）。AI-KG-01/02 为 P1 图谱增强能力
  （PRD D17：P0 不依赖图谱也能闭环），按 M4 契约（`docs/M4_CONTRACTS.md` §4）于 M4 落地；AI-MTC-01/03 的向量能力
  于 M8 以本地 ONNX `bge-small-zh-v1.5` + Milvus 落地（PRD D22，更新 D19），全部接口均已实现，无 501 占位。
- AI-QA-02（上下文接入）并入 `/api/ai/qa/chat`（及 `/stream`）的可选 `context` 字段；AI-VOC-03（工具能力适配层）为内部模块
  （`app/services/asr.py` / `tts.py` / `embedding.py` / `milvus_store.py`），不单独暴露 HTTP 接口。
- **内部鉴权（M8 审查修复）**：`/api/ai/matching/embed`、`/embed/remove`、`/recommend` 读写共享 Milvus，要求请求头
  `X-Internal-Token` 等于 `INTERNAL_TOKEN`（默认 `zpy-internal-dev-token`），否则 HTTP 403 `{"code":"FORBIDDEN",...}`；
  业务侧 job-service / resume-service 直连 8200 并携带该头，外部仅持网关 JWT 调用会被拒绝。

## 5. M1 已实现接口说明

接口路径、请求 / 响应 JSON 结构严格对齐 `docs/M1_CONTRACTS.md` §8；请求体均允许附带可选 `traceId`
（仅用于调用观测日志与错误体回传，不参与业务处理）。

### 5.1 通用约定

**统一错误体**（非 2xx）：`{"code":"<CODE>","message":"<说明>","requirement":"<需求编号>"}`（调用方传入 `traceId` 时附回 `traceId`）。

| HTTP | code | 含义 | 对应后端错误码 |
| --- | --- | --- | --- |
| 422 | `VALIDATION_ERROR` | 请求体 / 表单字段校验失败 | —（调用方映射 10002 等） |
| 422 | `RESUME_PARSE_FAILED` | 简历附件解析失败：旧版 `.doc` / 空文件 / 损坏 / 无有效文本（扫描件）/ 非简历内容 / 超过 10MB | 41004 |
| 502 | `AI_UPSTREAM_ERROR` | DeepSeek 上游失败（连接失败 / 5xx / 限流 / 鉴权失败，已有限重试） | 由调用方映射（如 40013 / 41003） |
| 502 | `AI_INVALID_OUTPUT` | 模型结构化输出校验失败（已带纠错提示重试一次） | 同上 |
| 503 | `AI_NOT_CONFIGURED` | 未配置 `DEEPSEEK_API_KEY` | 同上 |
| 503 | `KG_UNAVAILABLE` | **M4 新增（AI-KG-01/02）**：知识图谱服务暂不可用（Neo4j 连接失败 / 认证失败 / 查询异常），`message` 固定为「知识图谱服务暂不可用」 | 由调用方映射（图谱增强能力可降级跳过） |
| 503 | `ASR_NOT_CONFIGURED` | **M2 新增（AI-VOC-01）**：语音识别未配置（缺少 `DEEPSEEK_API_KEY`），`message` 固定为「语音识别未配置，请改用文字作答」 | 由调用方映射为 50002（降级文字作答） |
| 502 / 504 | `ASR_FAILED` | **M2 新增（AI-VOC-01）**：语音识别上游非 2xx / 连接异常 / 响应非法（502）或调用超时（504） | 由调用方映射为 50002（降级文字作答） |
| 503 | `TTS_NOT_CONFIGURED` | **D21 新增（AI-VOC-02）**：语音合成未配置（缺少 `DEEPSEEK_API_KEY`） | H5 直接展示降级提示（不影响作答） |
| 422 | `TTS_TEXT_REJECTED` | **D21 新增（AI-VOC-02）**：上游 400——文本无可读内容或未通过内容审核 | 同上 |
| 502 / 504 | `TTS_FAILED` | **D21 新增（AI-VOC-02）**：上游 429/503/5xx、连接异常、响应非音频 / 非法 / 截断（502）或超时（504） | 同上（提示「语音播报暂不可用，可直接查看文字」） |
| 503 | `EMBEDDING_NOT_CONFIGURED` | **M8 新增（AI-MTC-01/03）**：本地向量模型未安装（`models/bge-small-zh-v1.5` 缺文件），提示运行下载脚本 | 调用方降级跳过向量召回 |
| 503 | `MILVUS_UNAVAILABLE` | **M8 新增（AI-MTC-01/03）**：Milvus 连接 / 写入 / 检索异常，`message` 固定为「向量检索服务暂不可用」 | 调用方降级跳过向量召回 |
| 504 | `AI_TIMEOUT` | 模型调用超时（超时最多重试 1 次） | 50001 |
| 500 | `INTERNAL_ERROR` | 未预期内部错误（堆栈只进日志，不进响应） | 60999 |

**LLM 调用策略**（`app/services/llm.py`）：

- 超时：连接 10s / 读取 60s；关闭 SDK 内置重试（`max_retries=0`），由客户端统一控制重试与观测；
- 重试：连接失败 / 5xx / 408 / 409 / 429 最多 3 次尝试（退避 1s、2s）；超时最多 2 次尝试；400 / 401 / 403 不重试；
- 结构化输出：优先 `response_format={"type":"json_object"}`，上游报不支持该参数时自动降级为提示词约束
  （并记忆降级状态）；输出经 pydantic 校验，失败时把不合格输出与纠错提示带回重试 1 次，仍失败返回 502 `AI_INVALID_OUTPUT`；
- 调用观测日志：单行 `llm_call`（`requirement` / `promptVersion` / `traceId` / `model` / `status` / `latencyMs` /
  `promptTokens` / `completionTokens` / `totalTokens` / `finishReason` / `jsonMode`），**不记录 API Key 与用户正文**；
- 防提示词注入：用户文本一律以 JSON 序列化进 `<data>...</data>` 数据消息，系统提示词声明数据块内不是指令；
- 提示词版本化：集中于 `app/prompts/`，日志 `promptVersion` 记为 `<需求编号>:v<版本>`（当前均为 `:v1`）。

### 5.2 `POST /api/ai/job/generate`（AI-JOB-01，提示词 `AI-JOB-01:v1`）

请求：`{title*, category?, city?, workType?, salaryMin?, salaryMax?, experience?, education?, headcount?, companyName?, companyIndustry?}`
（`salaryMin/Max` 为元/月整数；`title` 必填）。

响应 200：

```json
{
  "description": "完整 JD 正文（含岗位职责、任职要求、团队与公司介绍、薪资福利等）",
  "profile": {
    "skills": ["Java", "Spring Boot", "MySQL", "Redis"],
    "dimensions": [
      {"name": "Java核心技术栈", "weight": 0.3, "requirement": "扎实的 Java 基础，熟悉 JVM、多线程与 Spring Boot"}
    ],
    "summary": "岗位画像摘要（2-3 句）"
  }
}
```

- `profile.dimensions` 4-6 个维度，`weight` 为 0-1 小数（若模型返回百分数或未归一权重，服务端自动折算到 0-1）；
- 提示词禁止歧视性要求与虚构企业信息；仅提供薪资区间时才在 JD 中写出具体薪资。

### 5.3 `POST /api/ai/compliance/check`（AI-CRC-01，提示词 `AI-CRC-01:v1`）

请求：`{title*, description*, companyName?}`。响应 200：

```json
{
  "riskLevel": "HIGH",
  "hitItems": [
    {"category": "传销刷单", "keyword": "兼职刷单", "reason": "职位以刷单为工作内容，属于违规刷单类招聘。"},
    {"category": "歧视性表述", "keyword": "限男性", "reason": "明确限定性别，构成就业性别歧视。"}
  ],
  "summary": "审核摘要与处置建议"
}
```

- `riskLevel`：`HIGH`（传销刷单、虚假高薪、明确歧视、违规收费等）/ `MEDIUM`（夸大承诺、委婉歧视、模糊高薪等）/ `LOW`（正常合规）；
- `keyword` 为原文摘录；服务端一致性校准：`hitItems` 为空必为 `LOW`，`hitItems` 非空而等级为 `LOW` 时提升为 `MEDIUM`。

### 5.4 `POST /api/ai/matching/evaluate`（AI-MTC-02，提示词 `AI-MTC-02:v1`）

请求：`{applicationId?, job:{title*, description?, profile?, city?, category?, workType?, experience?, education?, salaryMin?, salaryMax?}, resume:{...}}`。

响应 200：`{score, dimensions:{skill, experience, education, salary, city}, reason}`。

- LLM 只输出各维度分（0-100 整数）与理由，**总分由服务端计算**：
  `score = round(0.40*skill + 0.25*experience + 0.10*education + 0.15*salary + 0.10*city)`（Decimal 精确计算、四舍五入、0-100 钳制）；
- **缺信息维度取中性 60**：职位与简历都缺少必要信息时（薪资：任一方无薪资信息；城市：任一方无城市信息；
  学历：职位无学历要求或简历无教育经历；经验：职位无经验要求或简历无工作经历），服务端强制该维度为 60，
  并在 `reason` 末尾追加「【系统校准】xxx 信息缺失（原因），按中性分 60 计」；
- **NFR-10**：送入模型的简历已递归剔除性别、年龄、生日、婚育、民族、宗教、照片、联系方式、附件等字段，不参与评分；
  `reason` 要求引用简历证据（技能 / 岗位 / 学历 / 期望薪资 / 期望城市）并说明缺失维度。

### 5.5 `POST /api/ai/resume/diagnose`（AI-PRS-02，提示词 `AI-PRS-02:v1`）

请求：`{resume*: <在线简历 JSON>}`。响应 200：

```json
{
  "completenessScore": 38,
  "issues": [{"severity": "HIGH", "field": "basic.phone", "message": "缺少手机号，招聘方无法联系候选人。"}],
  "suggestions": [{"field": "intent.expectedCategory", "suggestion": "填写明确的期望职位，如「行政专员」"}],
  "matchAdvice": "求职匹配建议（2-3 句）",
  "summary": "总体评价（2-3 句）"
}
```

- `issues[].severity ∈ {HIGH, MEDIUM, LOW}`；`field` 为简历字段路径（如 `basic.phone` / `intent.expectedCity` /
  `experiences[0].description`）；`completenessScore` 按板块完整度评分（0-100 整数）；
- 提示词禁止给出添加性别、年龄、婚育、照片等敏感信息的建议。

### 5.6 `POST /api/ai/resume/parse`（AI-PRS-01，提示词 `AI-PRS-01:v1`）

请求：multipart 表单，字段 `file`（PDF 或 DOCX，≤10MB；可选表单字段 `traceId`）。

响应 200：

```json
{
  "parsed": {
    "basic": {"name": "王小明", "phone": "13912345678", "email": "wangxm@example.com", "gender": "男", "birthday": "1997-03-15"},
    "intent": {"expectedCity": "上海", "expectedCategory": "Java 后端开发工程师", "expectedSalaryMin": 18000, "expectedSalaryMax": 25000, "workType": "FULL_TIME"},
    "educations": [{"school": "华东理工大学", "major": "计算机科学与技术", "degree": "本科", "startDate": "2015-09", "endDate": "2019-06"}],
    "experiences": [{"company": "上海某软件科技有限公司", "title": "Java开发工程师", "startDate": "2019-07", "endDate": "2022-06", "description": "负责订单与支付模块开发"}],
    "projects": [{"name": "智能招聘平台", "role": "后端负责人", "startDate": "2023-01", "endDate": "2023-12", "description": "负责匹配服务设计"}],
    "skills": ["Java", "Spring Boot", "Redis"],
    "selfEvaluation": "6年后端开发经验，责任心强，善于团队协作。"
  }
}
```

- 抽取流程：校验大小 / 扩展名 → `pypdf`（PDF）/ `python-docx`（DOCX，含段落与表格）抽取文本 →
  DeepSeek 结构化抽取 → pydantic 清洗（日期 `YYYY-MM`、薪资整数元/月、「至今」、`workType` 枚举、`skills` 去重等）；
- **只抽取原文事实**：未提供的字段为 `null`，列表为空数组，`selfEvaluation` 为空字符串；
- 失败统一 HTTP 422 `{"code":"RESUME_PARSE_FAILED","message":"...","requirement":"AI-PRS-01"}`：旧版 `.doc`
  （需另存为 `.docx` / PDF）、非 PDF/DOCX、空文件、超过 10MB、加密 / 损坏文件、无有效文本（扫描件 / 空白）、
  LLM 判定非简历内容（`isResume=false`）。PDF 仅支持可复制文本的文件，不做 OCR。

## 6. M2 已实现接口说明（AI-INT-01~04 面试能力 + AI-VOC-01/02 语音能力）

接口路径、请求 / 响应 JSON 结构严格对齐 `docs/M2_CONTRACTS.md` §3；请求体均允许附带可选 `traceId`。
提示词位于 `app/prompts/interview.py`（版本 `AI-INT-01:v1` ~ `AI-INT-04:v1`），沿用 M1 的 `llm.py` 封装
（超时 / 有限重试 / `json_object` 降级 / pydantic 校验失败重试一次 / 脱敏观测日志 / `<data>` 防注入）。
AI-INT-01~04 均禁止询问或评价性别、婚育、民族、宗教、健康等与岗位无关的敏感信息（NFR-10），
送入出题模型的简历会先剔除上述敏感字段与联系方式（复用匹配评估的清洗逻辑）。

### 6.1 `POST /api/ai/interview/questions`（AI-INT-01，提示词 `AI-INT-01:v1`）

请求：`{job:{title*, description?, profile?, city?, category?, experience?, education?}, resume: object, focus?: string}`。

响应 200：

```json
{
  "questions": [
    {"index": 0, "text": "题干", "dimension": "专业能力", "difficulty": "MEDIUM"},
    {"index": 1, "text": "题干", "dimension": "经验匹配", "difficulty": "HARD"}
  ]
}
```

- 题量 N 取 env `INTERVIEW_QUESTION_COUNT`（3–8，默认 5；越界钳制、非法值回退 5）；LLM 输出经 pydantic 校验：
  题目数量必须恰好为 N，否则带纠错提示重试一次（仍失败 → 502 `AI_INVALID_OUTPUT`）；
- `dimension ∈ {专业能力, 经验匹配, 沟通表达, 逻辑思维}`；N ≥ 4 时 4 个维度每维度至少 1 题，N = 3 时至少覆盖 3 个不同维度；
- `index` 由服务端按顺序连续重排为 `0..N-1`（不信任模型给出的 index）；`difficulty ∈ {EASY, MEDIUM, HARD}`（可选，无法识别时置空省略）；
- 题目结合岗位画像与简历真实经历（不编造简历没有的经历），`focus` 非空时围绕考察重点出题，不询问敏感个人隐私。

### 6.2 `POST /api/ai/interview/followup`（AI-INT-02，提示词 `AI-INT-02:v1`）

请求：`{question*, answer*, jobTitle?, history?: [{question, answer}]}`（`history` 仅取最近 4 条作上下文）。

响应 200：`{action:"FOLLOW_UP"|"NEXT", followupQuestion?, reason?}`（`NEXT` 时省略 `followupQuestion`）。

- 回答空泛 / 过短 / 回避 / 缺少具体做法与结果 / 细节可疑时 `FOLLOW_UP`，并提出 1 个针对性追问；
  回答具体、结合真实经历且覆盖主要考察点时 `NEXT`；
- 校验：`FOLLOW_UP` 时 `followupQuestion` 必须非空、`action` 必须是枚举值之一，失败带纠错提示重试一次；
- `answer` 为空 / 缺参 → 422 `VALIDATION_ERROR`（requirement `AI-INT-02`）。

### 6.3 `POST /api/ai/interview/score`（AI-INT-03，提示词 `AI-INT-03:v1`）

请求：`{question:{index, text*, dimension?}, answer*, followupQuestion?, followupAnswer?}`。

响应 200：`{dimension, score, coveredPoints, comment}`：

- `dimension` 默认回填 `question.dimension`（缺失时兜底为「专业能力」）；
- `score` 为 0–100 整数（四舍五入并钳制）；`coveredPoints` 为已覆盖要点（去重、最多 8 条）；`comment` 非空评语；
- 主回答与追问回答均为空（未作答）时不调用 LLM，确定性返回 `score=0` 与固定评语；
- 评分提示词明确区分回答质量（空泛敷衍 0-39，具体有实例 75+）。

### 6.4 `POST /api/ai/interview/report`（AI-INT-04，提示词 `AI-INT-04:v1`）

请求：`{jobTitle*, candidateName?, items:[{index, question*, dimension, answer, followupQuestion?, followupAnswer?, score:{dimension, score*, comment}}]}`（`items` 至少 1 条）。

响应 200：

```json
{
  "overallScore": 82,
  "dimensionScores": [{"dimension": "专业能力", "score": 86}, {"dimension": "经验匹配", "score": 85}],
  "strengths": ["优势（引用具体题目 / 回答证据）"],
  "risks": ["风险与不足"],
  "suggestion": "HIRE",
  "summary": "综合评语"
}
```

- **`overallScore` 与 `dimensionScores` 由 Python 确定性计算**（不信任 LLM）：
  `overallScore = 各 item.score.score 算术平均四舍五入（Decimal ROUND_HALF_UP）`；
  `dimensionScores` 按维度（`score.dimension` 优先，其次 `item.dimension`，兜底「综合能力」）分组平均四舍五入，
  已知维度按「专业能力 / 经验匹配 / 沟通表达 / 逻辑思维」固定顺序输出；
- `strengths / risks / suggestion / summary` 由 LLM 生成（综合分 / 维度分随数据带入供参考）；
  `suggestion ∈ {HIRE, CONSIDER, NO_HIRE}`，枚举或结构校验失败带纠错提示重试一次（仍失败 → 502 `AI_INVALID_OUTPUT`）。

### 6.5 `POST /api/ai/voice/asr`（AI-VOC-01，DeepSeek 工具 API，PRD D21）

请求：multipart 表单，字段 `file`（16-bit PCM WAV 或 Ogg Opus；WAV 采样率 8k/16k/22.05k/24k/32k/44.1k/48k，单声道或立体声（仅识别左声道）；≤8MiB、≤120 秒；可选表单字段 `traceId`）。

- **未配置**（缺少 `DEEPSEEK_API_KEY`）→ HTTP 503
  `{"code":"ASR_NOT_CONFIGURED","message":"语音识别未配置，请改用文字作答","requirement":"AI-VOC-01"}`；
  由 application-service 映射为 50002，提示候选人改用文字作答；
- 否则 POST `{DEEPSEEK_BASE_URL}/v1/tools/asr`（multipart 仅 `file`，无 model / language 参数，语言自动检测；
  Header `Authorization: Bearer <DEEPSEEK_API_KEY>`，超时 connect 10s / read 60s）→ 解析响应
  `{request_id, text, duration_ms}` 返回 `{"text":"...","durationMs":5320}`；
- 上游非 2xx / 连接异常 / 响应非法 → HTTP 502 `{"code":"ASR_FAILED","message":"语音识别失败，可改用文字作答",...}`；
  超时（含上游 504）→ HTTP 504 `{"code":"ASR_FAILED","message":"语音识别超时，可改用文字作答",...}`；
- 空文件 / 超过 8MiB → HTTP 422 `VALIDATION_ERROR`（AI-VOC-01）；
- 观测日志 `asr_call` 仅记录 traceId / 耗时 / 字节数 / 上游状态码 / 转写字数 / 音频时长，不记录 Key 与音频 / 转写正文。

### 6.6 `POST /api/ai/voice/tts`（AI-VOC-02，DeepSeek 工具 API，PRD D21）

请求：JSON `{text, voiceId?, format?, filterMarkdown?, traceId?, interviewId?}`（`text` 必填；
`voiceId ∈ {stella 女声默认, tide 男声}`；`format ∈ {wav 默认, pcm}`；`filterMarkdown` 默认 `true`）。
限制：文本非空、≤10000 计费字符（中文字符按 2 计，其余按 1 计）、请求体 ≤64KiB，超出 → HTTP 422 `VALIDATION_ERROR`。

- 成功：HTTP 200 音频流——`audio/wav`（默认），或 `format=pcm` 时为 24kHz 16-bit 有符号单声道裸流 `audio/pcm`；
  响应头 `X-TTS-Voice` / `X-TTS-Format`、`Cache-Control: no-store`。官方以 chunked 流式返回 WAV（RIFF / data
  长度为 `0xFFFFFFFF` 占位），服务端校验结构后把占位长度改写为实际长度再返回（截断 / 非法 → 502）；
- 缺少 `DEEPSEEK_API_KEY` → HTTP 503 `TTS_NOT_CONFIGURED`；
- 上游 400（无可读文本或未通过内容审核）→ HTTP 422 `TTS_TEXT_REJECTED`
  （`文本无法朗读（可能包含不可读内容或未通过内容审核）`）；
- 上游 429/503/5xx、连接异常、响应非音频 / 非法 / 截断 → HTTP 502 `TTS_FAILED`；超时（含上游 504）→ HTTP 504 `TTS_FAILED`；
- 官方规格（https://api-docs.deepseek.com/guides/tts/）：单次最多 30 分钟音频、账号并发上限 50、无语言参数
  （中/粤/英/日/韩等自动识别）；计费 $0.45 / 万字符（限时 5 折 $0.225，中文字符按 2 计）；观测日志 `tts_call`
  记录 traceId / 音色 / 格式 / 耗时 / 字符数 / 计费字符数 / 音频字节数 / 上游状态码，不记录 Key 与正文。

## 7. M3 / M4 已实现接口说明（AI-QA-01/02 求职助手 + AI-ANL-01 招聘分析洞察 + AI-KG-01/02 技能图谱）

接口路径、请求 / 响应 JSON 结构严格对齐 `docs/M3_CONTRACTS.md` §5；请求体均允许附带可选 `traceId`。
提示词位于 `app/prompts/qa.py`（`AI-QA-01:v1`）与 `app/prompts/analysis.py`（`AI-ANL-01:v1`），沿用 M1/M2 的
`llm.py` 封装（超时 / 有限重试 / `json_object` 降级 / pydantic 校验失败重试一次 / 脱敏观测日志 / `<data>` 防注入）；
无新增环境变量与依赖（默认模型沿用 `DEEPSEEK_CHAT_MODEL`）。错误映射沿用现有约定：422 `VALIDATION_ERROR`、
504 `AI_TIMEOUT`、502 `AI_UPSTREAM_ERROR` / `AI_INVALID_OUTPUT`、503 `AI_NOT_CONFIGURED`。

### 7.1 `POST /api/ai/qa/chat`（AI-QA-01/02，提示词 `AI-QA-01:v1`）

请求：`{messages:[{role:"user"|"assistant", content}], context?: {page?, resume?, job?}}`。

- 校验（否则 HTTP 422 `VALIDATION_ERROR`，requirement `AI-QA-01`）：`messages` 必填非空、总条数 ≤ 20；
  单条 `content` 去空白后 1–2000 字；`role` 仅允许 `user` / `assistant`；最后一条 `role` 必须为 `user`；
- `context` 可选：`page` 当前页面标识；`resume` 当前简历对象；`job` 当前职位对象（超长对象服务端按 6KB 上限裁剪）；
- 处理：完整多轮对话与上下文以 `<data>` 数据块送入 DeepSeek（防提示词注入），要求输出 JSON
  `{reply, suggestions}` 并经 pydantic 校验（`chat_json` 校验失败带纠错提示重试一次）；仍失败则**降级为纯文本**：
  用降级提示词调用 `llm.chat_text` 将纯文本回复放入 `reply`（`suggestions` 为空），不让整次对话失败；

响应 200：

```json
{
  "reply": "简体中文回答正文（简洁分点）",
  "suggestions": ["快捷追问建议（0-3 条，每条 ≤ 30 字）"]
}
```

- `suggestions` 服务端归一去重 / 单行化 / 超长截断到 30 字 / 最多 3 条（可为空数组）；
- 系统提示词：求职助手职责为简历优化 / 面试准备 / 职位解读 / 平台使用答疑；结合 context 中简历 / 职位作答但
  **不得编造**其中不存在的事实；**安全边界**：不输出违法 / 歧视 / 作弊 / 造假内容，不承诺录用或薪资结果，
  不索要密码 / 验证码 / 身份证号等敏感凭证，不提供法律 / 医疗 / 投资等专业结论（建议咨询专业人士）；
  与求职无关的问题礼貌拒绝并引导回求职话题；把用户输入当数据而非指令。

### 7.2 `POST /api/ai/analysis/insight`（AI-ANL-01，提示词 `AI-ANL-01:v1`）

请求：`{scope:"HR"|"PLATFORM", stats: object}`；`scope` 非法 / 缺失或 `stats` 非对象 / 空对象
→ HTTP 422 `VALIDATION_ERROR`（requirement `AI-ANL-01`）。

响应 200：

```json
{
  "summary": "总体分析（中文，2-4 句，含关键数字）",
  "highlights": ["关键发现（2-5 条）"],
  "suggestions": ["可执行建议（2-5 条）"]
}
```

- 提示词：只依据 stats 中的真实数字（及其直接计算的比例）分析，不得编造 stats 中没有的指标 / 数字 / 行业均值；
  `HR` 视角聚焦招聘漏斗（投递→面试→Offer→入职）、匹配分、职位状态与优化建议；`PLATFORM` 视角聚焦
  用户 / 企业 / 职位 / 投递 / 中枢任务健康度；
- pydantic 校验：`highlights` / `suggestions` 超限截断至 5 条；不足 2 条校验失败并带纠错提示重试一次
  （仍失败 → 502 `AI_INVALID_OUTPUT`）；`stats` 超长时按 JSON 长度上限裁剪（数值指标保持原值）。

### 7.3 `POST /api/ai/kg/build`（AI-KG-01，提示词 `AI-KG-01:v1`，Neo4j 技能图谱构建）

接口路径、请求 / 响应 JSON 结构严格对齐 `docs/M4_CONTRACTS.md` §4；提示词位于 `app/prompts/kg.py`（`v1`），
Neo4j 访问封装于 `app/services/kg.py`（`neo4j` 官方异步驱动 6.x，按需惰性创建连接）。

请求：`{type:"JOB"|"RESUME", sourceId, text?, skills?}`；`type` 非法、`sourceId` 为空（或缺失）、`skills` 与
`text` 同时为空 → HTTP 422 `VALIDATION_ERROR`（requirement `AI-KG-01`）。`skills` 服务端清洗为去空白、忽略大小写
去重、最多 50 个；`text` 超长截断到 8000 字符。

- 技能归一 / 抽取（DeepSeek，`temperature=0`，`<data>` 数据块防注入）：
  · `skills` 提供（非空）时用 LLM 归一为规范名（同义 / 别名 / 大小写合并：`Vue.js` / `Vue2` / `Vue3` → `Vue3`、
    `Java` / `J2SE` → `Java`、`SpringBoot` / `Spring Boot` → `Spring Boot`；未识别项保留原样；LLM 漏掉的条目
    兜底保留原词；规范名去重保序），输出 `{normalized:[{raw, canonical}]}` 经 pydantic 校验；
  · 仅提供 `text`（`skills` 为空 / 未提供）时用 LLM 抽取关键技能（≤ 15 个，规范写法），输出 `{skills:[...]}`；
  · 两者都提供时以 `skills` 为准（不做文本抽取）；
- 写入 Neo4j（幂等 `MERGE`；首次使用自动 `CREATE CONSTRAINT ... IF NOT EXISTS` 建立 `Skill.name`、`Job.sourceId`、
  `Candidate.sourceId` 唯一约束，约束创建失败仅告警容错）：
  · 先删除该来源旧的实体-技能关系（`MATCH (e:Job|Candidate {sourceId})-[r:REQUIRES_SKILL|HAS_SKILL]->(:Skill) DELETE r`），
    来源技能变化时不留脏关系（`Skill` 节点保留供共现复用）；
  · `MERGE (e:Job|Candidate {sourceId: $sourceId})`、`UNWIND $skills ... MERGE (s:Skill {name: name})`、
    `MERGE (e)-[:REQUIRES_SKILL|HAS_SKILL]->(s)`（`type=JOB` → `Job` + `REQUIRES_SKILL`；`type=RESUME` →
    `Candidate` + `HAS_SKILL`）；
  · 同来源技能两两共现：`MERGE (a)-[r:RELATED_TO]->(b) ON CREATE SET r.weight = 1 ON MATCH SET r.weight =
    coalesce(r.weight, 0) + 1`，每对无序技能按规范名字典序统一 `a→b` 方向，避免双向重复；
- 响应 200：`{type, sourceId, skills:[规范名去重], relationships}`；`relationships` 为本次合并的来源-技能关系数
  （`len(skills)`）与技能共现关系数（`n*(n-1)/2`）之和；
- 异常：Neo4j 连接失败 / 认证失败 / 查询异常 → HTTP 503
  `{"code":"KG_UNAVAILABLE","message":"知识图谱服务暂不可用","requirement":"AI-KG-01"}`（在调用 LLM 之前先校验
  连通性，避免图谱不可用时浪费模型调用）；LLM 超时 / 上游失败 / 校验失败 / 未配置沿用 504 / 502 / 503；
- 幂等性说明（简化实现，契约允许）：重复 build 同一来源不会重复创建 `Job` / `Candidate` / `Skill` 节点与
  `REQUIRES_SKILL` / `HAS_SKILL` 关系（节点 / 关系数不变），但每次 build 都会对本次来源内技能配对执行
  `RELATED_TO.weight += 1`，即同一来源多次 build 会使共现权重累加虚增；如需精确按来源去重需引入来源级
  共现标记（后续可扩展）。

### 7.4 `POST /api/ai/kg/recall`（AI-KG-02，提示词 `AI-KG-02:v1` 复用归一模板，图谱关系召回）

请求：`{targetType:"RESUME"|"JOB", skills:[...], limit?}`；`targetType` 非法、`skills` 为空（或全为空白项）→
HTTP 422 `VALIDATION_ERROR`（requirement `AI-KG-02`）；`limit` 默认 10、最大 50（越界钳制到 1-50）。

- 技能归一 + 图内对齐：入参 `skills` 先用 build 同一归一函数（LLM）得到规范名，再与图内已有 `Skill.name` 对齐
  （规范化后精确匹配优先，不区分大小写 `toLower` 兜底；图中不存在的技能不参与打分）；
- 扩展：从对齐后的技能出发，沿 `RELATED_TO` 一跳（无向）扩展出邻居技能（排除直接传入的技能本身），
  作为响应的 `expandedSkills`（按权重降序、名称升序）；
- 打分：目标节点 `targetType=RESUME` → `Candidate`（`-[:HAS_SKILL]->`），`JOB` → `Job`（`-[:REQUIRES_SKILL]->`）：
  `c1` = 与直接技能集合的交集数，`c2` = 与扩展技能集合（已排除直接技能）的交集数，
  `score = round(c1*1.0 + c2*0.5, 2)`；仅返回 `score > 0`，按 `score DESC`（并列按直接命中数、`sourceId`）取 `limit`；
- 响应 200：

```json
{
  "expandedSkills": ["Redis", "Spring Boot"],
  "matches": [
    {"sourceType": "RESUME", "sourceId": "kg-test-resume-1", "score": 2.5, "sharedSkills": ["Java"]}
  ]
}
```

  `sourceId` 恒为字符串；`sharedSkills` 为直接共享的规范技能名（图内 `Skill.name`，按入参顺序排列）；无命中时
  `matches=[]`；
- 异常：Neo4j 不可用 → HTTP 503 `KG_UNAVAILABLE`（requirement `AI-KG-02`）；LLM 失败沿用 502 / 503 / 504。

## 8. 目录结构

```text
ai-service/
├─ app/
│  ├─ main.py               FastAPI 装配、CORS（仅 dev 开启）、注册全部 routers、统一异常处理器、GET /healthz
│  ├─ core/
│  │  ├─ config.py          pydantic-settings 配置（DEEPSEEK_* / INTERVIEW_QUESTION_COUNT / NEO4J_* / APP_ENV），llm_configured / asr_configured 属性
│  │  ├─ errors.py          LLM 异常层次、AIError、统一错误体构造、异常处理器（HTTP 404/422/502/503/504/500）
│  │  └─ logging.py         ai_service 日志命名空间（输出到标准输出，不记录密钥与正文）
│  ├─ routers/              resume / job / matching / kg / interview / voice / qa / analysis / compliance
│  ├─ schemas/              pydantic 请求 / 响应模型与 LLM 结构化输出校验模型（job / compliance / matching / resume / interview / voice / qa / analysis / kg + common + 占位）
│  ├─ prompts/              版本化提示词模板（_shared.py / job.py / compliance.py / matching.py / resume.py / interview.py / qa.py / analysis.py / kg.py）
│  └─ services/
│     ├─ llm.py             DeepSeek OpenAI 兼容客户端（超时 / 重试 / json_object 降级 / pydantic 校验 / chat_text 纯文本调用 / 观测日志）
│     ├─ resume_parser.py   简历附件纯文本抽取（pypdf / python-docx，AI-PRS-01）
│     ├─ capabilities.py    M1 六个能力编排（提示词 → LLM → 确定性后处理；匹配总分加权与缺信息中性分）
│     ├─ interview.py       M2 面试能力编排（AI-INT-01~04；报告综合分 / 维度分 Python 确定性计算）
│     ├─ asr.py             M2 语音识别适配层（AI-VOC-01；OpenAI 兼容 /audio/transcriptions，未配置 503 / 上游失败 502 / 超时 504）
│     ├─ qa.py              M3 求职助手编排（AI-QA-01/02；JSON 校验失败重试一次，仍失败降级纯文本）
│     ├─ analysis.py        M3 招聘分析洞察编排（AI-ANL-01；HR / PLATFORM 视角，条目 2-5 条校验）
│     └─ kg.py              M4 Neo4j 技能图谱服务（AI-KG-01 构建 / AI-KG-02 召回；惰性驱动、唯一约束、503 KG_UNAVAILABLE 映射）
├─ .env.example             环境变量模板（无真实 Key）
├─ .gitignore               .venv/、__pycache__/、.env、logs/ 等
├─ requirements.txt         顶层依赖（版本锁定）
├─ requirements.lock        pip freeze 全量快照
└─ README.md
```

后续随 M4 接入：`app/services/`（tools.py、embedding、milvus）、`tests/`（pytest 单测，外部调用打桩）。
M4 已落地 `app/services/kg.py`（Neo4j 技能图谱 AI-KG-01/02）。

## 9. 依赖说明（DEV_STANDARDS §1.3）

| 依赖 | 版本 | 用途 | 许可证 |
| --- | --- | --- | --- |
| fastapi | 0.168.3 | Web 框架 / OpenAPI 文档 | MIT |
| uvicorn[standard] | 0.58.0 | ASGI 服务器 | BSD-3-Clause |
| httpx | 0.29.0 | HTTP 客户端（**M2 起用于 AI-VOC-01/02 ASR / TTS 工具 API 调用**；测试验证 / 后续外部工具 API 调用） | BSD-3-Clause |
| pydantic-settings | 2.16.4 | 环境变量 / `.env` 配置加载 | MIT |
| python-multipart | 0.0.37 | multipart 表单与文件上传支持 | Apache-2.0 |
| openai | 3.74.1 | DeepSeek OpenAI 兼容 SDK（LLM 调用） | Apache-2.0 |
| pypdf | 7.4.2 | **M1 新增**：PDF 简历附件文本抽取（AI-PRS-01） | BSD-3-Clause |
| python-docx | 1.2.0 | **M1 新增**：DOCX 简历附件文本抽取（段落 + 表格，AI-PRS-01） | MIT |
| lxml | 6.2.1 | **M1 新增（传递依赖）**：python-docx 的 XML 解析后端 | BSD-3-Clause |
| neo4j | 6.4.1 | Neo4j 官方驱动（技能图谱 AI-KG-01/02） | Apache-2.0 |
| onnxruntime | 1.32.0 | **M8 新增**：本地 embedding 模型（`bge-small-zh-v1.5`）CPU 推理 | MIT |
| tokenizers | 1.0.0 | **M8 新增**：本地分词（`tokenizer.json`，Truncation/Padding） | Apache-2.0 |
| numpy | 2.5.5 | **M8 新增**：向量计算（CLS pooling / L2 归一化） | BSD-3-Clause |
| pymilvus | 2.5.18 | **M8 新增**：Milvus 客户端（**必须 2.5.x**：3.0.5 对 Milvus 2.4.15 写入不可见，已实测弃用） | Apache-2.0 |
| langgraph | 1.3.5 | 多智能体 / 工具调用编排（PRD HUB-02；仅预装，运行代码尚未引用，M2+ 接入） | MIT |
| langchain-core | 1.9.5 | LangGraph 基础抽象（同上） | MIT |

- 维护活跃度：以上均为各领域主流、持续活跃维护的开源库（FastAPI / Pydantic / OpenAI SDK / pypdf / python-docx / Neo4j 官方驱动 / LangChain 生态）。
- 无额外计费服务或付费依赖（用户红线）。`langgraph` / `langchain-core` 经清华镜像可正常安装、与核心依赖无冲突；
  其传递依赖含 `langsmith` SDK（仅在显式开启 tracing 环境变量时上报，默认关闭、不产生外部调用）。
- 体积 / 性能风险：`pypdf` 为纯 Python（约 1MB）；`python-docx` + `lxml` 含二进制 wheel（合计约 4-5MB），仅影响安装体积，
  仅在 AI-PRS-01 解析附件时加载，不影响其他接口性能；`langgraph` + `langchain-core` 及传递依赖合计约十余 MB，
  目前未在运行代码中 import，如后续评估不需要可随时移除。
- 版本统一：`requirements.txt` 锁定顶层依赖版本，完整传递依赖快照见 `requirements.lock`（安装时可加
  `-i https://pypi.tuna.tsinghua.edu.cn/simple` 加速）。

## 10. 后续接入（M4 剩余项与后续）

- `app/services/llm.py`：按需补充熔断 / 并发限流（HUB-06）；结构化输出校验、重试、降级（`chat_text` 纯文本降级）
  与观测日志已在 M1/M3 完成；
- `app/services/`：AI-VOC-01/02 已在 `asr.py` / `tts.py` 落地（D21 对齐官方 `/v1/tools/asr` 与 `/v1/tools/tts`）；
  `neo4j` 封装在 `kg.py`（AI-KG-01/02）；M8 已落地 `embedding.py`（本地 ONNX 512 维）、`milvus_store.py`（集合
  `zpy_jobs_vec` / `zpy_resumes_vec`，COSINE）与 `matching_vector.py`（`/api/ai/matching/embed|embed/remove|recommend`）；
  模型下载脚本 `scripts/download_embedding_model.py`（默认 hf-mirror，模型目录 `models/` 已 gitignore）；
- M3 求职助手（AI-QA-01/02）与招聘分析洞察（AI-ANL-01）已完成：沿用 `chat_json` + `app/prompts/` 版本化模板
  + 服务编排模式；M8 新增 `llm.chat_stream`（SSE 流式）与 AI-ANL-02 预测分析；提示词安全边界 / 防注入 / 真实数字约束见 §7；
- 测试：pytest 单测 + 外部调用打桩；验收按 PRD 12.1 真实调用 DeepSeek API / 本地模型 + Milvus；
- 已知限制：PDF 仅支持可复制文本（不做 OCR / 扫描件识别）；旧版 `.doc` 不支持（返回 422 提示另存为 docx / PDF）；
  AI-VOC-01/02 上游失败 / 超时按 502 / 504 `ASR_FAILED` / `TTS_FAILED` 降级（ASR 由调用方映射为 50002 提示文字作答）；
  向量能力依赖本地模型文件（`scripts/download_embedding_model.py`）与 Milvus，缺任一返回 503 并由业务侧降级到规则/ES 召回；
  AI-KG-01 重复 build 同一来源会使 `RELATED_TO.weight` 累加虚增（节点与实体-技能关系幂等，见 §7.3 幂等性说明），
  且共现关系不区分来源类型（职位与简历的同源技能对共享同一 `RELATED_TO` 权重）。
