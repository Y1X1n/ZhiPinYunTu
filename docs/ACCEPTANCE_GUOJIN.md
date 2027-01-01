# 智聘云图 · 国金证券「识人 · 盘点 · 发展」命题改造验收报告

> 验收原则：**只写真实跑过、可复跑的实测数字与截图证据**；宿主机进程模式与 Docker 全栈容器模式分开记录、绝不混口径；任何 AI 生成内容均带防虚构守卫与边界声明，离线规则模式明确标注 `OFFLINE_RULE_ENGINE` / `RULE_TEMPLATE`，绝不冒充大模型。
>
> - 交付分支：`guojin`（`main` 保持原招聘平台代码不变）
> - 对应方案：`docs/PRD_GUOJIN_ADAPTATION.md`（T-01~T-18 追溯矩阵、D23–D34 决策）、`docs/TALENT_CONTRACTS.md`
> - 配套手册：`docs/guojin/实施方案.md`、`规则与数据字典手册.md`、`语音情绪与非语言表达边界说明.md`、`演示逐字稿与评委问答QA.md`

---

## 1. 命题五项评价标准逐项对照（原文引用）

| # | 命题原文评价标准 | 实现落点 | 实测证据（全部为真实运行结果） | 结论 |
| --- | --- | --- | --- | --- |
| 1 | **功能完整性**：覆盖模拟面试、人才盘点、发展建议三个环节，流程可连贯演示。 | 独立微服务 `zpy-talent-service`（8110，`talent_svc` schema，25 张 PG 表 Flyway 迁移）；14 个新前端页面 + 工作台三环节导览 `/talent/dashboard`；跨环节统一岗位序列与知识版本贯通；端到端串联脚本 `e2e_talent_flow.py` | `e2e_talent_flow.py` 跨域串联通过（详见 §4）；UI 检查 33 项全过、14 页面真实接口渲染截图；原 M1–M8 E2E 回归 **351/351** 全过 | 达标 |
| 2 | **面试训练效果**：能根据岗位标准和简历进行针对性问答、追问，指出遗漏的考察点和改进建议。 | 脱敏简历 + 分层隐藏剧本 AI 候选人（LangGraph `coach_turn_graph` 真实 `StateGraph`）；触发标签确定性解锁（物理裁剪未解锁层不进 LLM prompt，防剧透）；STAR 方法卡/1–5 分行为锚点/人才吸引顾虑五类知识入 PG+Milvus；评估图 `coach_eval_graph` 输出五维评分、逐字证据 quote、示范追问、遗漏考察点与改进建议；回放含时间线与真人原声/合成 TTS 区分 | 对练 E2E `e2e_talent_g2_coach.py`（真实 DeepSeek）通过；`coach_turn_graph` 与 `coach_eval_graph` 单测全绿；G2 实测覆盖触发解锁、自由提问、quote 子串校验、遗漏考察点输出、示范追问引用方法卡、回放原声/TTS 标记与非语言边界声明 | 达标 |
| 3 | **盘点准确性**：能发现数据缺失、人数不一致、比例异常等问题，统计结果与原始数据一致，清楚展示人才分布和梯队缺口。 | 纯 Java 确定性解析器与 `InventoryRuleEngine`（12 规则 R01–R12）+ `InventoryStatsCalculator`（5 档绩效/3 档潜力/9 宫格/职级梯队/后备矩阵，比例带分子分母，分母 0 为 null）；`raw_json` 原样不改；三套内置受控测试包（`NORMAL_SEED` 120 人、`HEADCOUNT_MISSING_ISSUES`、`RATIO_SUCCESSOR_ISSUES`）；CSV 导出；AI 三栏洞察（数据事实/分析线索/待核实）只读不写正式评价 | `e2e_talent_g3_inventory.py` 在宿主机与 Docker 容器各跑通（Docker **56/56**），含独立脚本重算核对、人数双列展示、九宫格与后备矩阵一致性、导入导出 CSV 对账、敏感列不入库与 CSV 公式中和 | 达标 |
| 4 | **建议可用性**：发展建议结合历史评价、项目经历和员工意愿，提出培训、轮岗、项目历练等具体措施，可供管理者修改使用。 | 证据门禁 Java 确定性计算（只取已审批正式评价表 19 + 已核实项目经历 + 有效本人意愿）；LangGraph `dev_plan_graph` 按短/中/长期与培训/轮岗/项目历练/导师辅导生成带证据引用与前置条件的草稿；左 AI 原稿只读 + 右管理者修改稿（`revision` + `diffSummary`，AI 原稿永不被覆盖）；确认定稿后共享员工并可收到沟通反馈；证据不足进 `NEED_MORE_EVIDENCE` 只给补充清单与访谈提纲；主档无永久标签字段 | 发展 E2E `e2e_talent_g4_dev.py`（真实 DeepSeek 走 Kafka→Hub→LangGraph→回写）通过；实测覆盖 DRAFT 生成、证据引用白名单、管理者改稿后 `aiDraft` 完全不变、版本并发守卫、非本人/未共享不可见、确认后员工可见与反馈、`NEED_MORE_EVIDENCE` 禁直接确认（`46004`） | 达标 |
| 5 | **安全与可控性**：运行稳定、操作简便，评价建议可查看依据并由人工确认，不虚构信息，不自动作出人事决定，具备数据权限控制。 | `TalentAccessGuard` 23 权限点 + 部门树数据范围（按角色权限行计算，HR Token `permissions=null` 不误判放行）；`InternalBoundaryFilter` 网关阻断内部接口与 AI 内部路径；AI 7 端点 `X-Internal-Token` 常量时间比较且优先于参数校验返回 403；五道防虚构防线；6 张表触发器拒 UPDATE/DELETE；正式评价只由审批事务写入且表 19 只 INSERT；无任何自动录用/晋升/调薪/淘汰接口；一键 Docker Compose / 本地脚本；显式离线规则模式 | 鉴权扫描 **89/89** 未登录拦截 + **6/6** 内部接口外部 403（宿主机与 Docker 双环境均过）；I06/I07 禁自审、并发审批幂等与触发器实证通过；原 M1–M8 回归 351/351；一键脚本真实拉起 23 容器并跑通容器态 E2E | 达标 |

### 1.1 命题运行条件与公开保密要求对照

- **本地文件或受控测试包运行，不连真实人力资源生产系统（T-15）**：
  - 导入入口只接受浏览器 `multipart` 上传（`.xlsx`/`.csv`，大小与行数上限校验）或后端白名单枚举的三个受控测试包编码（`GET /api/talent/inventory/samples` 列表、`GET /samples/{code}/file` 下载），**不存在任意服务器文件路径参数接口**。
  - 模板下载 `GET /api/talent/inventory/template` 返回模板 zip（xlsx/csv）；所有盘点批次数据只落本系统 PostgreSQL `talent_svc`，代码中无任何外部 HR/OA/社保/薪酬生产系统连接器。
- **公开及保密要求（T-18，原文要求真实简历、员工身份信息、绩效评价、个人发展记录、内部岗位标准和未公开组织数据不对外公开）**：
  - 种子数据全部由 `TenantSeedService` 及各域 `SeedContributor` 程序内生成，姓名（王人力/李投行等）、组织（投行/研究等业务线泛化编码）、工号、绩效、评价与发展记录、岗位标准均为**虚构「证券风格」模拟数据**，代码注释与界面明确声明「非国金证券真实制度或真实员工数据」。
  - 解析器遇到身份证号、手机号、银行卡号、家庭住址等敏感列时**值绝不写入 `rawMap` 或 `parsedMap`（只丢弃不入库）**（G3 `I05` 实证）。
  - `private-samples/`、`guojin-demo-dist/`、`.env`、`models/` 已列入 `.gitignore`；`private-samples`、`.env` 同时列入根 `.dockerignore`，不会被打进 Web 镜像；仓库内无 DeepSeek Key（Key 只从本地 `ai-service/.env` 注入进程或容器环境变量）。
  - 权限控制：员工本人仅能看自己的发展意愿与已确认共享给自己的计划；未确认草稿对员工不可见；跨部门 `BIZ_MANAGER` 导入非管辖部门行被 `R12` 整批拒绝（`45012`，staging 零写入）。

---

## 2. 架构与关键技术落地核验

| 维度 | 命题期望 | 实测核验方式与结果 |
| --- | --- | --- |
| 规则 / RAG / 智能体编排 / 人工复核分工 | 确定性归规则、语义理解归 AI、检索走知识库、过程可编排、结果人复核 | Java `InventoryRuleEngine`（12 规则）+ `InventoryStatsCalculator` 纯代码计算；`CoachRuleEngine` 负责触发词正则解锁与权重算分；Milvus `talent_kb_vec` 集合 + 本地 ONNX `bge-small-zh-v1.5`（512 维 CLS+L2）向量检索（内部 `/talent-kb/search` 如实返回 `retrievalMode`）；Python **LangGraph 1.3.5** 四张真实 `StateGraph`（`coach_turn_graph`、`coach_eval_graph`、`inventory_insight_graph`、`dev_plan_graph`，节点名见实施方案，非 prompt 字符串拼装的伪图）；Hub `AiQuotaGate` 配额/并发/幂等 + Kafka 异步任务 + CAS `taskToken` 防旧结果覆盖（防迟到结果覆盖新状态）；人工审批/复核才写正式评价 |
| 五道防虚构防线 | 不虚构依据、不编数字、不改正式评价 | ① 物理 prompt 裁剪：未解锁隐藏层不进 LLM 输入（G2 实测未触发问题时不出现隐藏事实）；② 引文逐字校验：`quote` 必须是面试官已确认输入文本的连续子串，否则剔除；③ 引用 ID 白名单：`factRefs`/`measureId`/`evidenceRefs` 必须属于输入快照 refId 集合；④ 量化数字 token 守卫：AI 总结中的数字必须在事实白名单数字集合内；⑤ 待核实基线集合守恒 + 正式评价只能由审批事务写表 19（触发器拒 UPDATE/DELETE，6 张只追加表受触发器保护） |
| 语音、情绪与非语言边界 | 明确说明模拟能力边界，不夸大 | 语音仅 ASR 转写与 TTS 朗读（DeepSeek Tools API）；不采集摄像头视频，不做表情/微表情/眼神/姿态/声纹/语调情绪识别，不基于上述维度评分。对练室顶部常驻提示、报告独立边界卡、导出报告页脚固定声明（原文含「不具备真人语气、情绪与非语言表达」「不构成对任何人的正式人事评价」）。单测与 E2E `OFF-1` 均断言声明存在 |

---

## 3. 单元测试与静态检查（真实统计自 surefire XML 与测试运行器）

### 3.1 Java 单元测试（JUnit 5 / Mockito，全部 0 失败 0 错误）

| 模块 | 测试类数 | 用例数 | Failures | Errors | 说明 |
| --- | --- | --- | --- | --- | --- |
| `zpy-talent-service`（本次新增） | 33 | **345** | 0 | 0 | 覆盖权限守卫、知识版本锁定、对练规则与回放/报告守卫、12 盘点规则与解析器/测试包/统计九宫格、校准审批状态机与触发器 SQL、发展证据门禁与动作/反标签守卫 |
| `zpy-gateway` | 7 | **39** | 0 | 0 | 含新增 `InternalBoundaryFilterTest`（`/api/talent/internal/**`、`/api/ai/coach/` 等外部 403） |
| `zpy-hub-service` | 14 | **148** | 0 | 0 | 含新增人才域三类任务 Consumer/Processor/`TalentHubClient` 单测（含新鲜 HttpClient 连接与超时/错误码处理） |
| `zpy-analytics-service` | 7 | **130** | 0 | 0 | 含新增第 7 审计源 `TALENT_AUDIT` 聚合测试（注：130 为该模块全量测试数） |

> 注：除上述 4 个直接改动模块外，原工程其余模块在父 POM 下同样编译打包通过（`mvn -DskipTests package` 全模块成功）；历史原后端全量单测基线为 1618 项通过（见 `README.md` 与 M8 验收报告），本次不重复虚报全仓总数。

### 3.2 Python AI 服务测试（pytest，全部通过）

- 命令：`cd ai-service && .venv/Scripts/python -m pytest tests/ -q`
- 实测：`tests/` 其余测试 **`74 passed`**（`test_coach_talent`、`test_coach_eval`、`test_talent_kb`、`test_talent_insight` 等，覆盖四张 LangGraph 节点流转、防剧透裁剪、quote 子串守卫、数字 token 守卫、向量检索降级如实标注、盘点/发展快照引用守卫） + `tests/test_internal_auth_precedence.py` **`7 passed`**（7 个新 AI 端点空 body `{}` 在无 token / 错 token 时必须返回 403 而非 FastAPI 422） = **81 passed，0 failed**。
- 真实外部冒烟：子代理与 leader 联调阶段对真实 Milvus + 本地 ONNX 向量写入/召回、真实 DeepSeek `coach/turn`、`coach/eval`、盘点洞察与发展计划均做过端到端真实调用（结果亦由下方真实 LLM E2E 覆盖复核）。

### 3.3 前端类型检查与生产构建

- `frontend/apps/hr-web`：`pnpm --filter hr-web build`（脚本含 `vue-tsc --noEmit && vite build`）退出码 **0**，`vue-tsc --noEmit` 单独复跑 **0 错误**（`TSC_EXIT=0`）；`h5-web`、`admin-web` 生产构建同样退出码 **0**。
- 14 个新页面全部走真实后端接口与组件拆分，无 `mock`/写死假数据、无「建设中」占位（UI 自动检查逐页断言「无建设中占位与前端运行异常」）。

---

## 4. 国金人才域端到端（E2E）实测结果

### 4.1 测试脚本与执行顺序

统一入口：`scripts/e2e/run_all_gj_e2e.py`（默认顺序 `bootstrap → g1 → g3 → g4 → g2 → flow`；`g1`/`g3` 为**零 LLM 成本的确定性测试**，若失败会提前中止，避免在确定性底座出错时白烧 DeepSeek token）。盘点在线 AI 洞察单独脚本 `e2e_talent_inv_insight.py` 验证。

### 4.2 宿主机进程联调模式（11 Java 跑宿主机 + AI uvicorn 8200 + Vite，在线 DeepSeek）

| 脚本 | 覆盖内容 | 实测结果 |
| --- | --- | --- |
| `bootstrap_guojin_demo.py` | 纯公开/管理员接口幂等建 5 账号、企业认证与审批、加入成员、初始化种子（120 员工/部门/岗位/五类知识/规则/场景）、分配 5 业务角色并写 `%TEMP%/zpy_guojin_demo.json` | 通过（5 角色权限数：HR_MANAGER 23、BIZ_MANAGER 16、INTERVIEWER 5、REVIEWER 8、审批用 BIZ_MANAGER 17） |
| `e2e_talent_g1_base.py`（G1） | KB 五类版本发布锁定、规则参数与权重非 100% 拦截试跑、网关内部边界与 AI Token、跨角色权限矩阵 | **75/75 通过，0 失败**（当时尚未加 2 条硬 RAG 断言，脚本亦含数据条件分支断言） |
| `e2e_talent_g3_inventory.py`（G3） | 模板/受控包、多 Sheet 解析、12 规则、人数双列、独立重算对账、本部门范围 R12、敏感列丢弃与 CSV 公式中和、校准与禁自审审批、并发审批幂等、表 19 只插与触发器拒改删 | **56/56 通过，0 失败**（Docker 容器态同为 56/56） |
| `e2e_talent_g4_dev.py`（G4） | 证据门禁、有效意愿写入后重算、真实 LLM 计划生成 DRAFT、AI 原稿与管理者修改稿隔离、revision diff、并发确认版本守卫、非本人不可见、员工共享可见与反馈、`NEED_MORE_EVIDENCE` 禁确认 | **35/35 通过，0 失败**（Docker 容器态亦 35/35） |
| `e2e_talent_g2_coach.py`（G2） | 对练创建/开始/自由提问、防剧透解锁、原声/TTS、结束生成报告、逐字证据、遗漏考察点与示范追问、非语言边界声明、越权拦截（含非本人禁读进行中会话与禁下录音——此漏洞即由本 E2E 抓出并修复） | **37/37 通过，0 失败**（Docker 容器态亦 37/37） |
| `e2e_talent_flow.py` | 跨环节端到端串联：识人成果与回放/边界、盘点正式结果不可直接修改、管理端第 7 源 `TALENT_AUDIT` 审计聚合 | 在下方 Docker 容器模式统一实测（**10/10**） |
| `e2e_talent_inv_insight.py` | 盘点在线 AI 三栏洞察（HR 触发 → Kafka → Hub 配额/幂等 → LangGraph `inventory_insight_graph` → 回写 → 三栏查询） | 在下方 Docker 容器模式统一实测（**11/11**） |

### 4.3 Docker 全栈容器模式实测（`deploy/docker-compose.yml` + `deploy/compose.app.yml`）

- **部署形态**：宿主机仅运行 23 个 Docker 容器（10 个中间件 + `ai-service` + 11 个 Java 服务 + Nginx `web`），**无任何宿主机 Java / uvicorn / Vite 业务进程**。11 个 Java 服务在 Nacos 中全部以容器内网 IP（`172.22.0.x`）注册且各恰好 1 个健康实例（`healthyOnly=true` 计数逐个核对 `bad=0`）。
- **Nginx 入口实测**：`http://localhost:5173/`、`5173/login`、`5174/h5/login`、`5175/admin/login` 全部 HTTP **200**；`5173` 带 HR token 调 `/api/talent/coach/scenarios` 返回 HTTP **200 / `code=0` / 真实场景数组**；`5175` 用 admin token 调人才业务接口返回 `code=20003`（管理员无 HR 业务角色，权限隔离正确）。
- **AI 配置实测**：`http://127.0.0.1:8200/healthz` 返回 `{"status":"ok","service":"ai-service","llm_configured":true}`；`zpy-talent-service` 容器环境变量 `TALENT_OFFLINE_RULE_MODE=false`（在线模式）。

| Docker 内执行的套件 | 运行链路与说明 | 实测结果（最终代码构建后） |
| --- | --- | --- |
| `bootstrap_guojin_demo.py` | 经容器网关 18080 幂等初始化：公司 `companyId=50` 审批通过、组织/岗位/120 员工/知识/规则/场景种子就绪、5 业务角色授予 | 成功（5 角色权限点：23 / 16 / 5 / 8 / 17） |
| `e2e_talent_g1_base.py`（加强后） | 原权限/KB 版本/规则试跑测试 + **2 条新增强硬 RAG 断言**（向量重灌全 `SYNCED`、Milvus `VECTOR` 检索 `items` 非空） | **79 / 79 通过，0 失败** |
| `e2e_talent_g3_inventory.py` | 12 规则、对账重算、部门越权、敏感列、审批与触发器（纯确定性，零 LLM） | **56 / 56 通过，0 失败** |
| `e2e_talent_g4_dev.py` | 真实 DeepSeek 发展建议：talent 容器 → Kafka `kafka:19092` → Hub 容器消费/配额/重试 → AI 容器 `dev_plan_graph` → Hub 回写 `http://zpy-talent-service:8110` 内部 CAS 接口 → 管理者改稿/确认/员工共享与反馈 | **35 / 35 通过，0 失败**（13.5s） |
| `e2e_talent_g2_coach.py` | 真实 DeepSeek 候选人应答与报告 + 真实 DeepSeek TTS 合成 WAV + ASR 转写 + 录音回放下载 + 异步报告 LangGraph | **37 / 37 通过，0 失败**（17.0s） |
| `e2e_talent_flow.py` | 三环节成果串联、正式评价不可直接改、管理端第 7 源人才审计聚合 | **10 / 10 通过，0 失败** |
| `e2e_talent_inv_insight.py` | 盘点在线 AI 三栏洞察全异步链路（`inventory_insight_graph`），断言 `insightStatus=DONE`、三栏非空与来源标识 | **11 / 11 通过，0 失败** |
| **国金后端 E2E 合计（Docker）** | G1+G3+G4+G2+flow+inv_insight 六个套件 | **228 / 228 断言全部通过，0 失败** |
| `auth_sweep_guojin.py` | 未登录 89 端点 + 内部接口 6 端点过容器网关 | **89/89 + 6/6 全部通过**（离线测试切回在线后复跑仍全过） |
| `ui_check_talent.mjs` | 走容器 Nginx `http://localhost:5173` 与 `5175`（非 Vite dev），独立 CDP 9231 | **33 / 33 通过，0 失败**，21 张截图存 `talent-docker/` |
| `offline_mode_smoke.py` | 仅将容器 `zpy-talent-service` 以 `TALENT_OFFLINE_RULE_MODE=true` 重建（其余 22 容器不动） | **20 / 20 通过，0 失败**；随后切回 `false` 并确认健康 |

> 运行成本实测：本轮在 Docker 容器上跑完 G4 + G2 + flow + inv_insight 全套真实 LLM/语音调用后，DeepSeek 账户余额由 **7.09 CNY 变为 7.06 CNY**（消耗约 **0.03 CNY**，仅供参考；正常单次 15 分钟人工演示成本在数分钱量级）。

### 4.4 首轮 Docker 实测失败与根因闭环记录（如实保留，非一次造假全绿）

Docker 首轮在线 E2E **并非直接通过**：首轮结果为 `flow` 10/10 通过、`g3` 56/56 通过，但 `g4` 18/19（发展 `GENERATE_FAILED`）、`g2` 8/19（对练轮次未通过校验、TTS 返回 503）、`inv_insight` 2/3（洞察任务 `FAILED`）。我们没有改测试迁就失败，而是顺日志逐层挖根因，连挖出两个此前被宿主机环境与宽松断言掩盖的真实缺陷：

| 阶段 | 真实失败现象 | 根因定位（有实验与日志证据） | 固化修复与回归防线 |
| --- | --- | --- | --- |
| 第一轮失败（缺 Key） | AI 返回 `503 {"code":"AI_NOT_CONFIGURED","message":"AI 服务未配置模型密钥（DEEPSEEK_API_KEY）"}`；TTS 日志 `status=not_configured`；容器内 `DEEPSEEK_API_KEY` 长度实测为 **0** | `ai-service/.env` 为无 BOM UTF-8 且含中文注释，Windows PowerShell 5.1 `Get-Content` 不带 `-Encoding UTF8` 按 GBK 解码时**把 `DEEPSEEK_API_KEY` 所在行吞进上一行以 `#` 开头的注释行**（行数由 12 变 10，`Get-Content` 输出实证），`start-docker-demo.ps1` 正则因此完全没匹配到 Key 行 | ① `compose.app.yml` `ai-service` 增加 `env_file: [{path: ../ai-service/.env, required: false}]` 直接由 Compose 读 `.env` 进容器环境，并从 `environment:` 移除会用空默认值覆盖 `env_file` 的 `DEEPSEEK_API_KEY` 项（即使评委直接敲 `docker compose up` 也能自动带 Key）；② `start-docker-demo.ps1` 与 `start-local.ps1` 改用 `[IO.File]::ReadAllLines(..., UTF8)` 读取并加未加载告警。修复后容器 Key 长度 = **35** |
| 第二轮排障新发现（知识向量全部同步失败） | PG `talent_kb_items.vector_status` **305 条全部为 `FAILED`**，向量检索 `hits=0`；Java `KbAiClient` 调 `/api/ai/talent-kb/embed` 报 `HTTP 422`，而原 G1 只断言 `retrievalMode` 标签合法故未失败 | 给 `KbAiClient` 补响应体摘要与给 `errors.py` 补 `locs`/`body_keys` 日志后看到 `locs=[('body',)] type=missing`（服务端收到**空请求体**）；JDK 17 单文件对照实验证实：**默认 `HTTP_2` 的 `HttpClient` 对明文 `http://` 发 h2c 升级头，uvicorn/h11 将其视为升级请求而丢弃 body**（5KB 小包也 422；强制 `HTTP_1_1` 同 body 立刻 200 `upsertedCount=61`）。同模块 `CoachAiClient` 用 Spring `RestClient`（HTTP/1.1）、Hub 4 个 client 原本已写 `HTTP_1_1`，均不受影响 | ① `KbAiClient` 与 `CompanyTenantResolver` 的 `HttpClient` 强制 `.version(HttpClient.Version.HTTP_1_1)`（注释说明原因）；② `KbAiClient` 非 2xx 异常携带响应体前 500 字符摘要，`errors.py` 校验失败日志记录字段位置与顶层键名（不记值）；③ G1 新增强硬断言：`vector/rebuild` 必须 `failedCount==0 && syncedCount==itemCount>0`、`search` 必须 `retrievalMode=="VECTOR"` 且 `items` 非空；④ 全量 5 个已发布知识包重灌，305 条全部变 `SYNCED` |
| 前端演示体验补齐 | 检查生产 dist 发现 `LoginView` 演示填充卡原受 `VITE_DEMO_LOGIN_FILL==='true'` 控制而仓库未配 `.env`，导致本地 Vite dev 与 Docker Nginx 默认都不显示演示账号一键填充卡；发展详情 `modelLabel` 漏读 `guardReport.model` | 代码走查 + 构建产物核对 | `LoginView` 改为默认显示（`VITE_DEMO_LOGIN_FILL !== 'false'` 可隐藏），文案明确「虚构演示账号，点击后仍走真实登录」；`ui_check_talent.mjs` 新增第 33 项点击回填断言并保存截图；发展详情 `modelLabel` 补读 `guardReport.model` 并在标题行显示离线来源标签 |

修复后质量门禁复跑：`zpy-talent-service` 全量单测 **345/345**（0 失败）、AI 全量 pytest **81 passed in 12.34s**、Docker 国金后端 E2E **228/228**、Docker Nginx UI **33/33**、Docker 离线 smoke **20/20**。

---

## 5. 显式离线规则模式实测（D34，`TALENT_OFFLINE_RULE_MODE=true`）

目的：在完全无 LLM 调用、无外部网络依赖下，验证三环节业务闭环仍可用，且**每一处来源都明确标注模板/离线规则引擎**，绝不静默拿预置文本冒充大模型。

- 执行方式：将 `zpy-talent-service` 以 `TALENT_OFFLINE_RULE_MODE=true` 重启（一键脚本加 `-OfflineRuleMode`，或 Docker `TALENT_OFFLINE_RULE_MODE=true`），运行 `python scripts/e2e/offline_mode_smoke.py`。
- 实测结果：宿主机进程模式 **`20/20 assertions passed, 0 failed`**；**Docker 容器模式**（仅将 `zpy-talent-service` 容器以 `TALENT_OFFLINE_RULE_MODE=true` 重建，其余 22 个容器不动）同样 **`20/20 assertions passed, 0 failed`**。两种模式测完均已切回在线模式并确认健康（容器 `TALENT_OFFLINE_RULE_MODE=false`、AI `llm_configured: true`）、复跑鉴权扫描仍 **89/89 + 6/6** 全过。
- 覆盖断言明细：
  1. **对练离线**：候选人轮次 `responseSource == "RULE_TEMPLATE"` 且 `candidateText` 非空；第 2 轮 `turnCount == 2`；进行中会话不泄露隐藏层 `layerText`/`revealedPlaybook`；结束对练后报告快速 `status=COMPLETED, reportStatus=DONE`；报告含非空维度评分与报告体；`model == "OFFLINE_RULE_ENGINE"`；`boundaryNotice` 同时含「非语言表达」与「不构成对任何人的正式人事评价」。
  2. **盘点离线洞察**：`POST /insights {force:true}` 同步 `DONE`；`summarySource == "RULE_TEMPLATE"` 且 `model == "OFFLINE_RULE_ENGINE"`；`analysisClues` 与 `pendingVerification` 均非空（仍区分分析线索与待核实事项）。
  3. **发展离线**：离线 `POST /plans` 同步生成（不发 Kafka、不等 LLM）；至少命中 1 个 `DRAFT` 分支（`aiDraft.model == "OFFLINE_RULE_ENGINE"` 且短中长期阶段非空）与 1 个 `NEED_MORE_EVIDENCE` 分支（`guardReport.model == "OFFLINE_RULE_ENGINE"`，产出补充材料清单与访谈提纲而非硬编处方）。
- **前端同步展示**：
  - 全站/工作台离线模式提示横幅；
  - 对练房间与回放报告对 `responseSource === 'RULE_TEMPLATE'` 显示「规则模板应答（离线）」黄色标签；
  - 盘点分析页显示「规则模板摘要」与 `summarySource` 代码；
  - 发展详情页读取 `guardReport.model` / `aiDraft.model`，凡为 `OFFLINE_RULE_ENGINE` 在标题行展示醒目深色标签 **「离线规则引擎生成（非大模型）」**（`data-testid="offline-plan-source-tag"`）。本次实测发现证据不足分支 `model` 只存在 `guardReport` 而前端原先漏读该字段，已一并修复并通过 `vue-tsc` 验证。

---

## 6. 安全、权限与数据完整性专项实测

| 检查项 | 实测脚本 / 阶段 | 实测结果 | 说明 |
| --- | --- | --- | --- |
| 未登录业务接口拦截 | `scripts/e2e/auth_sweep_guojin.py` | **89/89 通过**（宿主机与 Docker 容器网关均为 89/89） | 扫描 `zpy-talent-service` 全部非 `@InternalApi` Controller 端点，无 JWT 过网关必须 HTTP 401 或业务码 `20001`，绝不返回数据 |
| 内部接口网关外部阻断 | 同上 | **6/6 通过**（宿主机与 Docker 均为 6/6） | 标注 `@InternalApi` / `/api/talent/internal` 端点从网关外部访问返回 HTTP 403；AI 侧 `/api/ai/coach/`、`/api/ai/talent-kb/`、`/api/ai/talent-insight/` 亦由网关 `InternalBoundaryFilter` 拦截（G1 K05 覆盖） |
| AI 内部端点直连鉴权顺序 | `test_internal_auth_precedence.py` + G1 K05 | **7/7 + K05 通过** | 无/错 `X-Internal-Token` 一律 403（装饰器 `internal_guard` 先执行，`hmac.compare_digest` 比较，空 body 也返回 403 而非 422） |
| 跨角色与跨部门越权矩阵 | G1 K06、G3 I04、G2、G4 | 全部通过 | 面试官访问盘点接口/路由被拒；业务主管只看本部门，跨部门员工详情/批次/文件返回 `20003`（绝不返回 `20001` 导致前端误登出）；发展非本人草稿不可见、未确认共享对员工不可见；对练非本人进行中会话与 WAV 录音不可读（修复后实测） |
| 敏感个人信息与 CSV 注入 | G3 I05 | 通过 | 身份证/手机号等敏感列值不进 `raw_json`/`parsed_json`；导出 CSV 对 `= + - @` 开头单元格做公式中和（防 Excel 公式注入） |
| 人数不一致与统计一致性 | G3（I02/I03/I06） | 通过 | 同时展示底表实际人数与上报人数、差值入 `detail`；比例展示分子/分母；测试脚本用独立逻辑重算统计并与接口对比 |
| 审批状态机与并发幂等 | G3 I06/I07 | 通过 | `BLOCKER` 不可 ACK 跳过（`45023`）、OPEN BLOCKER/WARNING 未清零禁提交（`45020`）、禁止自审、提交快照 hash 校验（`submitSnapshotHash`）、并发重复审批只生效一次；数据库触发器直接执行 UPDATE/DELETE 被拒（SQL 层实证） |
| 只追加审计与操作留痕 | 表 25 审计 + `TALENT_AUDIT` | 通过 | 关键动作写 `talent_operation_audit`；管理端「操作日志」第 7 源「人才管理操作」可查询（截图 `ui_10_admin_talent_logs.png`） |
| 不自动作出人事决定 | 全 Controller 扫描与业务流 | 通过 | 系统没有任何自动晋升/调薪/淘汰/录用接口；对练报告只给训练评分，盘点正式评价必须人工审批，发展建议必须管理者修订确认后才共享给员工，共享后仍只是沟通参考 |

---

## 7. UI 真实浏览器验收与截图索引

### 7.1 自动化 UI 检查

- 脚本：`scripts/e2e/ui_check_talent.mjs`（自启自灭 headless Chrome，独立 CDP 端口与临时 profile，不弹可见窗口、不抢用户鼠标键盘，跑完自动杀净浏览器进程）。
- 覆盖：5 角色登录 → 4 类业务角色侧栏菜单精确匹配（必须出现的菜单全部出现、禁止出现的菜单一个都没有）→ 面试官直访无权限 URL 被前端守卫重定向 → 演示账号一键填充卡 5 按钮点击回填手机号与密码 → 对练大厅、报告回放（滚动内层容器断言 `scrollTop > 100` 并截不同区域：证据引文、揭示剧本）→ 盘点批次、导入对账、九宫格与在线 AI 三栏洞察（截图前真实触发在线洞察并等待 `DONE`）、校准审批表单 → 发展总览、证据门禁详情、员工本人我的发展意愿 → 知识库锚点、规则权重拦截配置、角色权限分配 → 管理端人才审计日志。

### 7.2 截图清单（已逐张人工查看确认画面清晰、有真实数据、无报错遮罩）

目录 `docs/acceptance/screenshots/talent/`（宿主机模式在线实测，32/32 通过时生成）：

| 文件名 | 画面内容 | 对应命题点 |
| --- | --- | --- |
| `ui_01_menu_hr.png` / `ui_01_menu_biz.png` / `ui_01_menu_itv.png` / `ui_01_menu_rev.png` | HR 管理者 / 业务管理者 / 面试官 / 复核员四种角色侧栏菜单差异 | 数据权限与角色分工（T-14、标准 5） |
| `ui_02_coach_hall.png` | 识人对练大厅：场景卡片、岗位序列、脱敏候选人选择 | 面试训练入口（标准 2） |
| `ui_04_coach_report_top.png` | 对练报告顶部：五维评分与雷达/分数、维度反馈、语音与非语言边界声明卡 | 明确维度反馈 + 能力边界（T-06、T-07） |
| `ui_04_replay_evidence.png` | 时间线回放与逐字证据引用：候选人回答、面试官原问、证据定位（界面文案已清理代码字段名） | 可查看依据、不虚构（标准 5） |
| `ui_04_revealed_playbook.png` | 结束后揭示的隐藏剧本与解锁状态（进行中绝不显示） | 防剧透与分层考察（T-04、T-06） |
| `ui_05_inventory_list.png` | 人才盘点批次列表：全公司/部门口径、状态、异常统计、受控测试包入口 | 盘点批次与组织口径（T-08） |
| `ui_05_headcount_reconcile.png` | 盘点导入与异常检查：上报人数 vs 底表人数对账、规则异常明细 | 数据缺失/人数不一致检查（标准 3） |
| `ui_06_ninebox.png` | 绩效-潜力九宫格分布、职级梯队与关键岗位后备矩阵 | 人才分布与梯队缺口（标准 3） |
| `ui_06_ai_three_columns.png` | 盘点在线 AI 三栏洞察（`DONE`）：数据事实 / 分析线索 / 待核实事项 | AI 区分事实与线索、不直接改正式评价（标准 3、5） |
| `ui_07_calibration_form.png` | 盘点校准与审批工作台：原值/拟调整值、校准理由与依据必填、审批流记录 | 人工补充依据与审批留痕（T-10） |
| `ui_08_dev_list.png` | 员工发展总览：证据完备度、正式评价/项目/意愿覆盖情况 | 发展证据概览（T-11） |
| `ui_08_dev_evidence_gate.png` | 员工发展详情与证据门禁：已审批正式评价、已核实项目、本人意愿及门禁判定 | 结合历史/项目/意愿（标准 4） |
| `ui_09_my_wish.png` | 员工本人「我的发展意愿」页（员工只能维护自己的意愿与查看共享建议） | 本人意愿与员工参与（T-11） |
| `ui_09_kb_anchors.png` | 知识库五类配置：STAR 方法卡与 1–5 分行为锚点、版本状态 | 经验沉淀为可配置知识（T-02、T-05） |
| `ui_09_rule_weight_block.png` | 规则权重配置与试跑：权重和 ≠100% 拦截提示 | 确定性规则可配置且防错（T-03） |
| `ui_09_access_assign.png` | 业务角色与数据权限分配页（角色-权限点-部门数据范围） | 细粒度数据权限（T-14、标准 5） |
| `ui_10_admin_talent_logs.png` | 管理端操作日志第 7 源「人才管理操作」审计列表 | 操作留痕可追溯（标准 5） |

### 7.3 Docker 容器 Nginx 模式截图（`docs/acceptance/screenshots/talent-docker/`）

在纯 Docker 全栈（页面由容器 Nginx 5173/5175 提供、接口走 Nginx 反代到容器网关）实测 **33/33** 时生成，共 **21 张**：

- `ui_00_demo_login_fill.png`：**登录页一键演示填充卡**（5 个角色按钮完整展示，点击「王人力」后手机号 `13988000001` 与密码已回填；容器 Nginx 生产包截图）
- `ui_01_menu_hr.png` / `ui_01_menu_biz.png` / `ui_01_menu_itv.png` / `ui_01_menu_rev.png`：四类角色侧栏菜单
- `ui_02_coach_hall.png`：识人对练大厅
- `ui_04_coach_report_top.png`：Docker 在线 LLM 对练报告顶部（本次实测会话 #8「综合完整面试（金融科技场景）」，AI 参考分按权重确定性算分 + 人工复核意见独立留痕 + 底部「AI 参考 · 人事决定归人」固定声明）
- `ui_04_replay_evidence.png` / `ui_04_revealed_playbook.png`：时间线证据回放与完成后揭示的隐藏剧本
- `ui_05_inventory_list.png` / `ui_05_headcount_reconcile.png`：盘点批次与人数对账/异常检查
- `ui_06_ninebox.png` / `ui_06_ai_three_columns.png`：九宫格与 Docker 在线 AI 三栏洞察（`DONE`、摘要标「已过数字校验」、线索中数字 `14.2% (17/120)`/`20.0% (24/120)` 与事实栏一致、附 `f_high_potential_pct` 事实引用与待核实问题）
- `ui_07_calibration_form.png`：校准与审批表单
- `ui_08_dev_list.png` / `ui_08_dev_evidence_gate.png` / `ui_09_my_wish.png`：发展总览、证据门禁详情、员工本人意愿页
- `ui_09_kb_anchors.png` / `ui_09_rule_weight_block.png` / `ui_09_access_assign.png`：知识锚点库、规则权重配置、角色权限分配
- `ui_10_admin_talent_logs.png`：管理端「人才管理操作」审计日志

> 上述截图中的 `ui_00_demo_login_fill.png`、`ui_06_ai_three_columns.png`、`ui_04_coach_report_top.png` 已在生成后由验收人逐张打开人工复核确认画面清晰、数据真实、标签正确（其余截图由 UI 脚本断言路径、核心文案、无「建设中」占位与零前端未捕获异常）。

---

## 8. 原智聘云图（招聘平台 M0–M8）回归无破坏验证

新增 `zpy-talent-service` 采用独立 schema `talent_svc`、独立权限子角色表与独立路由 `/api/talent/**`，不修改投递/简历/职位表结构，网关只新增路由与内部边界过滤器。在原宿主机模式回归实测（日志留存于 `%TEMP%`）：

| 原里程碑 E2E | 脚本 | 实测结果 | 日志摘要原文 |
| --- | --- | --- | --- |
| M1+M2 | `scripts/e2e/e2e_m1_m2.py` | **35 / 35** | `===== E2E 汇总：PASS 35 / 35 =====` |
| M3 | `scripts/e2e/e2e_m3.py` | **19 / 19** | `===== M3 E2E 汇总：PASS 19 / 19 =====` |
| M4 | `scripts/e2e/e2e_m4.py` | **18 / 18** | `===== M4 E2E 汇总：PASS 18 / 18 =====` |
| M5 | `scripts/e2e/e2e_m5.py` | **26 / 26** | `===== M5 E2E 汇总：PASS 26 / 26 =====` |
| M6 | `scripts/e2e/e2e_m6.py` | **18 / 18** | `===== M6 E2E 汇总：PASS 18 / 18 =====` |
| M7 | `scripts/e2e/e2e_m7.py` | **78 / 78** | 78 项全过（与上述各段合计恰为 351） |
| M8 | `scripts/e2e/e2e_m8.py` | **157 / 157** | `===== M8 E2E 汇总：PASS 157 / 157 =====`（`e2e_m8_reg2.log`） |
| **合计** | — | **351 / 351** | 首轮 M8 曾出现 155/157，定位为 Milvus `zpy_jobs_vec` 集合残留了前几轮测试写入的 `m8vec...` 前缀向量挤占 Top-K（非产品代码回归），清理该 14 条测试向量后 157/157 全过 |
| 原 UI 路由回归 | `scripts/e2e/ui_check_routes.mjs` | **34 / 34** | `===== UI 检查汇总 PASS 34/34 =====`（`ui_routes_reg.log`） |
| 原 M7 管理端 UI | `scripts/e2e/ui_check_m7.mjs` | **10 / 10** | `===== M7 UI 检查 PASS 10/10 =====`（`ui_m7_reg.log`） |

> 前端兼容性处理：`hr-web` 顶层角色仍为 `HR` 登录（不破坏三端硬隔离），只有 `/api/talent/context` 返回当前用户具备业务子角色时才在侧栏顶部插入人才管理菜单组，并在无 `redirect` 参数登录成功时跳转 `/talent/dashboard`；无人才业务角色的普通招聘 HR 账号登录后仍进入原招聘工作台，原 34 条路由回归全过即为证明。

---

## 9. 交付物与一键复现指南

### 9.1 一键运行脚本（`scripts/guojin/`，均为纯 ASCII，兼容 Windows PowerShell 5.1）

| 脚本 | 作用 |
| --- | --- |
| `start-docker-demo.ps1` | 一键全栈 Docker 演示：停宿主机本地应用 → 构建 jar 与三端 dist（`-SkipBuild` 跳过）→ 清 Nacos 旧实例 → 注入 `ai-service/.env` Key 并 `docker compose -f docker-compose.yml -f compose.app.yml up -d --build`（23 容器）→ 等待 Nacos 全部健康 → 跑 `bootstrap_guojin_demo.py`。支持 `-OfflineRuleMode`、`-KeepLocalRunning`（调试用，不推荐） |
| `stop-docker-demo.ps1` | 停止 Docker 应用层 13 个容器（保留中间件与数据卷）；加 `-IncludeMiddleware` 执行 `down` 全停 |
| `start-local.ps1` | 宿主机本地进程联调模式：拉起中间件、按需 `mvn package`、停旧进程、启动 11 Java（Nacos 开启、M8 邮件 sink 环境、`job` 允许私网渠道回调）+ AI uvicorn（加载 `.env`）+ 三端 Vite；支持 `-OfflineRuleMode`、`-SkipBuild`、`-NoVite` |
| `stop-local.ps1` | 只停宿主机本地 `zpy-*.jar` Java、`uvicorn app.main:app` 与 5173–5175 端口 Vite，不动 Docker 中间件 |

> 切换注意：Docker 全栈模式给 Kafka 增加了容器内监听 `kafka:19092` 并保留宿主机 `localhost:9092`；`start-local.ps1` 会按 `deploy/docker-compose.yml` 将 Kafka 重置回宿主机单监听。因此从 Docker 模式切回本地模式前，先执行 `stop-docker-demo.ps1` 再执行 `start-local.ps1`（脚本内已自动先清理宿主机进程；若先起本地模式则先 `stop-local.ps1` 再 `start-docker-demo.ps1`，`start-docker-demo.ps1` 已内置调用 `stop-local.ps1`）。

### 9.2 手动复现各验收套件命令（Docker 全栈已启动时）

```powershell
# 1. 启动 Docker 全栈（首次约 5~10 分钟构建镜像，之后增量秒级到分钟级）
powershell -ExecutionPolicy Bypass -File scripts/guojin/start-docker-demo.ps1 -SkipBuild

# 2. 一键跑国金 E2E（先零成本 g1/g3，再真实 DeepSeek g4/g2/flow）+ UI
$py = "ai-service/.venv/Scripts/python.exe"
& $py -X utf8 scripts/e2e/auth_sweep_guojin.py
& $py -X utf8 scripts/e2e/run_all_gj_e2e.py --base-url http://127.0.0.1:18080
& $py -X utf8 scripts/e2e/e2e_talent_inv_insight.py
$env:GJ_GATEWAY_URL="http://127.0.0.1:18080"
$env:GJ_HR_BASE="http://localhost:5173"
$env:GJ_ADMIN_BASE="http://localhost:5175"
node scripts/e2e/ui_check_talent.mjs

# 3. 显式离线规则模式（Docker 中只切 talent 容器，其他容器不动）
#    注：compose.app.yml 已为 ai-service 配置 env_file 读取 ../ai-service/.env，直接执行 docker compose 也会自动带 Key
cd deploy
$env:TALENT_OFFLINE_RULE_MODE="true"
docker compose -f docker-compose.yml -f compose.app.yml up -d --no-deps zpy-talent-service
cd ..
& $py -X utf8 scripts/e2e/offline_mode_smoke.py
# 切回在线
cd deploy
$env:TALENT_OFFLINE_RULE_MODE="false"
docker compose -f docker-compose.yml -f compose.app.yml up -d --no-deps zpy-talent-service
```

### 9.3 方案与设计文档清单

- `docs/PRD_GUOJIN_ADAPTATION.md`：约 1740 行专项 PRD，含 T-01~T-18 追溯矩阵、权限矩阵、P0/P1/不做边界、25 张表字段级设计、14 页面路由与组件拆解、G0–G5 排期、D23–D34 决策与测试包/种子清单。
- `docs/TALENT_CONTRACTS.md`：跨 Java/Python/前端/Hub 接口与 Schema 契约（7 个 AI JSON Schema、内部回写体字段名、Kafka topic 与事件名）。
- `docs/PRD.md`：已升级 v2.0，纳入 D23–D34；`docs/error-codes.md` 已登记 43xxx–46xxx 段 37 个业务错误码；`docs/guojin/规则与数据字典手册.md` 给出字段映射、12 规则参数与阈值、状态机。
- `docs/guojin/语音情绪与非语言表达边界说明.md`：专篇说明 ASR/TTS 能力范围、非语言与情绪不采集不评分的红线、界面/报告/导出三处固定声明位置。
- `docs/guojin/演示逐字稿与评委问答QA.md`：15 分钟分秒演示逐字稿（含离线兜底话术）与 22 条评委高频追问标准回答。
- `docs/guojin/实施方案.md`：技术架构、LangGraph 四图真实节点与边、五道防虚构防线、部署拓扑与容灾说明。

---

## 10. 已知边界与诚实说明（不夸大）

1. **DeepSeek 依赖与配额**：在线 LLM 模式需要有效的 `DEEPSEEK_API_KEY`（在 `ai-service/.env` 配置，Docker 通过 `env_file` 自动读取，本地脚本以 UTF-8 读取注入进程环境）与网络可达；语音 ASR/TTS 调用 DeepSeek Tools API（真人感取决于合成音色，界面明确标注合成朗读）。无 Key 或外部接口不可用时，开启显式离线规则模式可完整跑通三环节业务流程，且所有产物明确标注 `RULE_TEMPLATE` / `OFFLINE_RULE_ENGINE`（详见 §5）。
2. **不模拟情绪/微表情/非语言**：系统不做摄像头采集与表情/语调情绪评分，这是有意遵守命题边界设计，而非功能缺失。
3. **正式人事决定由人作出**：系统内「正式评价」只来源于企业既有人事流程或本系统盘点批次经审批人批准后写入的不可改快照；AI 产出的对练评分、盘点线索与发展初稿均不直接改变员工职级、薪酬、绩效等级或任免状态。
4. **Docker 资源占用**：23 个容器同时运行约需 8–12 GB 内存（Java 各服务已限制 `-Xmx320m`、talent `384m`、Metaspace `128m`）；本次实测宿主机 Docker WSL2 可用内存 15.4 GiB 可稳定跑通。低内存机器建议用宿主机联调模式或仅启动所需 Java 服务。
5. **测试数据性质**：所有内置组织、员工、简历、评价、项目、意愿与岗位标准均为程序生成的虚构演示数据，仅用于比赛演示与验收，不代表国金证券真实组织制度、岗位标准或任何真实员工情况。成果知识产权与后续使用授权按命题约定由各方另行协商。

---

## 11. 2027-01-01 全项目安全与正确性评审修复（`guojin`，基于 `02afc0c`）

6 个只读审查域（对练/规则/知识库、盘点/发展/权限/迁移、中枢/网关/用户/通知/分析、职位/企业/简历/投递/公平、Python AI 服务、前端/脚本/部署/文档）并行评审后，由 leader 逐条读码核实再修复。下表只记录**已核实并修复**的项；测试数字为修复后在 `guojin` 工作区亲自复跑的结果。

### 11.1 实测结果（修复后）

| 套件 | 修复前基线 | 修复后 |
| --- | --- | --- |
| Java 全后端单测（Maven reactor） | 2026 / 2026 | **2064 / 2064**（0 失败、0 跳过；新增 38 条：talent 347、gateway 45、job 343、company 139、hub 148、user 306） |
| AI 服务 pytest（排除需 Milvus 实例的 1 条） | 81 / 81 | **101 / 101**（新增 20 条鉴权顺序/上传限长/脱敏日志/默认 Token 告警/fail-closed 用例） |
| 前端 `hr-web`（`vue-tsc --noEmit && vite build`）、`h5-web`、`admin-web` | 通过 | **全部通过** |

> 容器态 E2E（G1–G4/flow/原 M0–M8）本次**未复跑**：用户要求不启动 Docker 容器。脚本改动（见 11.3）已做语法与逻辑核对，需在下次全栈运行时复测。

### 11.2 已修复问题

| 级别 | 位置 | 问题 | 修复 |
| --- | --- | --- | --- |
| High | `InventoryApprovalRepository`/`InventoryCalibrationService`/`InventoryApprovalFlowService`/`InventoryInsightRepository(+Service)` | 审批/校准/洞察链路按 `id` 直查批次，不比对 `company_id`，`approve()` 不检查部门范围 → 跨租户 IDOR、部门审批人可批任意批次 | 用户态查询一律带 `company_id`（内部回调保留按 id 查）；`checkBatchScope` 增加租户比对；`approve()` 在幂等返回前校验范围 |
| High | `InventoryImportService.export` | 部门范围用户可导出全公司批次（`scopeOrgId==null` 跳过校验） | 与批次详情同口径：非全公司范围对全公司批次一律 403 |
| High | `InventoryParser` 敏感列 | 缺 PRD 规定的「怀孕」，且不识别英文表头 | 补「怀孕/联系方式/邮箱/护照」及 `Email/Mobile/Phone/IDCard/Passport/BankAccount`，匹配改为忽略大小写 |
| High | `ai-service/routers/kg.py` `/kg/build` | 任意登录用户可清空并覆盖他人技能图谱关系 | 加 `internal_guard("AI-KG-01")`；网关同步拦截 |
| High | `zpy-gateway/InternalBoundaryFilter` | 只拦 talent 与 3 个 AI 前缀，`/api/application/internal/**`、`/api/job/internal/**` 等经网关可达且仅靠公开默认 Token；路径含 `/.`、`//` 可绕过 | 通用拦截 `/api/<service>/internal/**` 与 Hub 专用 AI 写接口（`kg/build`、`matching/evaluate`、`interview/questions|score|report`），路径先归一化；`kg/recall` 与 `matching/embed*|recommend` 保持可达（后者由 AI 服务校验 Token，回归口径不变） |
| High | `ai-service/routers/matching.py`、`interview.py` | `embed/recommend/evaluate` 与 `interview/questions|score|report` 鉴权不在 body 校验之前（无 Token 返回 422 而非 403），`interview/*` 原本完全无内部鉴权 | 全部加装饰器级 `internal_guard`；Hub 的 `AiEvaluateClient`/`AiInterviewClient` 补发 `X-Internal-Token`（测试断言该头存在） |
| High | `zpy-gateway/RateLimitFilter` | 反向代理后所有请求 `remoteAddress` 都是代理 IP，全站共享一个限流键（30 次/分钟即让所有人登录 429） | 直连方为本机/内网代理时信任其覆盖写入的 `X-Real-IP`（仅接受 IP 字面量），外部直连仍按真实地址，伪造头无效 |
| High | `JobService.resume`、`JobAuditService.approve` | 企业冻结后仍可恢复上架职位、管理员仍可审核通过发布 | `resume()` 复用 `submit()` 的冻结校验；新增 company-service 内部状态接口 `GET /api/company/internal/companies/{id}`，`approve()` 发布前反查冻结状态 |
| Medium | `DevRepository.updatePlanAfterCommunication` | 沟通记录回写无 CAS，基于过期读可把已定稿计划回退成草稿 | `WHERE version=:expected AND status=:expected`，不命中返回 40004 |
| Medium | `InventoryCalibrationService` | 拟调整绩效/潜力/准备度接受任意字符串入库并流入正式评价 | 校验枚举 `S–D`、`HIGH/MEDIUM/LOW`、`READY_*/NOT_READY`，非法返回 10002 |
| Medium | `CoachInternalService.extractDimensionScores` | 报告回写信任 AI/Hub 传入的 `weight`，缺维/未知维度不报错，总分可被单维度劫持 | 权重一律取会话锁定配置；缺维、未知、重复维度均拒绝（10002）；原「单维 weight=100 被接受」的测试改写并新增权重篡改/缺维/未知/重维负向用例 |
| Medium | `CoachInternalService.completeWithOfflineReport` + 新增定时任务 | 离线报告异常或中枢回调丢失时会话永久卡在 `GENERATING_REPORT`（该状态禁止重试） | 离线生成异常按 token CAS 落 `REPORT_FAILED`；每分钟把停留超 15 分钟的会话转 `REPORT_FAILED` 供用户重试 |
| Medium | `CoachService.submitTurn` | 离线规则模式仍每轮调用 AI 向量检索（离线环境空等 2–8 秒） | 离线模式跳过 `kbSearch`，测试断言零调用 |
| Medium | `AuthService.issueToken`/`AdminAccountService.me` | ADMIN 角色缺失/已删时兜底 `*` 全权限（误删角色即超级管理员） | fail-closed 给空权限；原 4 条固化 fail-open 的测试改为断言空权限 |
| Medium | `ApplicationRepository.updateMatchFailed` | Hub 成功回写响应丢失后补发的 FAILED 会覆盖已 DONE 的匹配结果 | `WHERE match_status IS NULL OR <> 'DONE'` |
| Medium | `InventoryCsvExporter` | 公式注入中和把数值差值 `-3` 变成文本 `'-3` | 数值类型不中和 |
| Medium | `ai-service` | 校验错误日志带模型输出原文（含简历 PII）；上传先 `read()` 后限长；Milvus 删除循环无上限；`unlockedFactKeys` 为空时 fail-open 放行全部隐藏层；prod 环境默认 Token 无提示 | 日志只记 `type/loc`；按 `file.size` 前置拦截 + 分块读取；循环上限 20；改为 fail-closed；默认 Token 打 WARNING |
| Medium | `frontend/apps/hr-web/src/router/index.ts` | 路由守卫把 `/talent`（原招聘「人才搜索」）误当人才管理页，无人才角色的普通 HR 被静默弹回工作台 | 守卫只对声明 `meta.talentPerm` 的路由生效；14 条 `/talent/**` 子路由均含该 meta |
| Medium | `frontend/apps/hr-web/src/api/talentShared.ts` `fetchBinary` | 后端业务错误为 HTTP 200 + JSON，被当成文件下载（损坏的 xlsx/音频） | `Content-Type` 为 JSON 时抛 `ApiError`（透出后端 message） |
| Medium | `frontend/apps/hr-web/src/stores/talent.ts` | 人才上下文一次加载失败即永久锁定；「我的发展意愿」菜单与守卫口径不一致 | 网络类错误允许下次导航重试，业务性不可用（20003/43001）保持；菜单改用 `hasWishSelfEntry`/`dev:wish_self`（工作台卡片同口径） |
| Medium | `zpy-gateway/application.yml` | 10 条路由共用一个熔断器 `zpyBackend`，某一下游故障全部服务一起 503 | 每条路由独立命名熔断器（集成测试断言） |
| Low | `ai-service/models/.gitkeep` + `.gitignore` | 全新 clone 直接 `compose build` 因 `COPY models` 失败 | 保留占位文件，模型权重仍忽略 |
| Low | `scripts/e2e/e2e_talent_g3_inventory.py` | 触发器测试 `DELETE` 审计事件无租户范围；I07 用部门范围审批人批全公司批次 | DELETE 限定测试租户；I07 改为全公司范围复核人并发，并新增「部门审批人越范围批全公司批次 → 20003」反例 |
| Low | `scripts/e2e/e2e_m1_m2.py` | K1 经网关测内部 Token（网关现已前置拦截） | 保留 K1，新增 K1b 直连 application-service 验证服务级 Token 校验（Docker 模式未映射 8105 时跳过） |

### 11.3 评审发现但本次未修复（记录为后续项）

- **JWT 无撤销**：改密/禁用/降权后旧 Token 在 168 小时内仍有效（所有服务仅验签）。需引入 Token 版本号或 Redis 黑名单并在 `AuthInterceptor` 复查，属跨服务架构改造。
- **事务内持锁做外部 HTTP**：`JobService.submit/create`、`JobQueryService.search`、fair `apply()` 在 `@Transactional` 内调用 company/user/AI/ES（读超时 60s），Hikari 池 5 时易耗尽。需重排为「外部调用在前、短事务 CAS 在后」。
- **渠道回调防重放**：签名仅 `HMAC(body)`，无时间戳/`deliveryId` 去重；渠道枚举（先查渠道再验签）。
- **人才搜索/推荐全量加载**：`ResumeService`/`TalentRecommendService` 对全部开放简历内存过滤，需 Mongo 侧分页/索引。
- **职位描述未净化**：后端原样存储返回，依赖前端无 `v-html`（当前无）；渠道 webhook 转发原文。
- **统计降级不诚实**：`AnalyticsService.safe()` 单段异常静默回退 0，响应无 `degradedSections` 标记。
- **默认凭据**：compose/代码默认值已在 README 标注为仅本机演示；生产需覆盖环境变量（未做启动期强制校验，避免破坏一键演示）。
- **前端未保存离开拦截**、**REJECTED 批次提交按钮与后端状态不一致**、**知识库按钮权限与后端不一致**：PR #1 已有相关实现，待其合并后对齐。
- 其余 Low：`listApprovals` 缺 `snapshotHash/operatorRoleSnapshot` 字段、校准页「查看员工发展详情」按钮按 `employee_id` 匹配不到、`xmin` 作版本号、部署脚本硬编码本机路径、admin 容器以 root 运行等。
