# 智聘云图 · M0–M3 实施验收报告

| 项 | 内容 |
| --- | --- |
| 验收日期 | 2026-12-21 |
| 验收范围 | PRD v1.0–v1.5 的 M0（骨架）→ M6（收尾加固） |
| 依据 | [PRD.md](../PRD.md)、[M1_CONTRACTS.md](../M1_CONTRACTS.md)、[M2_CONTRACTS.md](../M2_CONTRACTS.md)、[M3_CONTRACTS.md](../M3_CONTRACTS.md) |
| 环境 | Windows 11 · JDK17 · Maven 3.9.9 · Node 24 + pnpm 12 · Python 3.13 · Docker Desktop（10 中间件容器）· DeepSeek API（真实调用） |

---

## 1. 结论摘要

- **M0–M3 全部里程碑功能实现并通过运行期验收**：三端（招聘端 PC / 应聘端 H5 / 管理端 PC）+ 网关 + 9 个业务微服务 + 智能调度中枢 + AI 服务 + 10 个中间件容器。
- 后端 `mvn test`：各模块合计 **653** 个单测全绿（common 36 / gateway 12 / user 22 / company 48 / notify 19 / job 134 / resume 36 / application 179 / hub 56 / analytics 42 / fair 69）。
- 运行期（真实中间件 + 真实 DeepSeek + 真实浏览器）：
  - **M1+M2 全链路 E2E：35 / 35 通过**（`scripts/e2e/e2e_m1_m2.py`，经网关 18080；2026-12-21 语音补齐后 J 步扩展为 J1–J3，原 33 项，见 §3.5）
  - **M3 E2E：19 / 19 通过**（`scripts/e2e/e2e_m3.py`，经网关 18080）
  - **前端 UI 检查：31 / 31 + 8 / 8 通过**（Headless Chrome 159 CDP；含真实登录表单点击登录；`scripts/e2e/ui_check_routes.mjs`、`ui_check_detail.mjs`）
  - 10 个服务全部在 Nacos 健康注册；网关 10 条路由（9 业务 + `/api/ai/**`）转发通过。

---

## 2. 提交记录（M0–M3，main 分支，均已推送 GitHub `Y1X1n/ZhiPinYunTu`）

| 提交 | 内容 |
| --- | --- |
| `ff38dea` `37e6acc` `54a7681` `c2fcfc6` | M0：工程初始化、后端 12 模块骨架（网关 18080）、前端三端骨架、AI 服务骨架 |
| `bd8811e` `55deff8` `66012e6` | 文档/镜像源适配：GitHub 仓库、compose `*_IMAGE` 覆盖、对象存储 RustFS（MinIO 镜像不可得） |
| `253cf69` `60e0b5c` | M0 收尾：用户注册登录 / JWT / 网关路由 / 6 服务 Flyway 核心表；三端登录接真实接口 |
| `5c43741` `16afd33` `973fc37` `a137af4` `d0b78c4` `da38473` `f5614e4` | M1：AI 六能力、common 基础（InternalApi/S3/EventPublisher）、company+notify、job、resume+application+hub、三端 M1 页面 |
| `db53864` | M2 契约、PRD v0.8、D20、错误码 40040–40050 |
| `9202f0c` `6bb8976` `723b11b` `ee3d769` `9dd2a3c` `7b0ed24` | M2：hr-web/h5-web 回程页面、AI 面试能力、网关 `/api/ai/**` 路由+强制 JWT、application+hub M2 扩展 |
| `b3b964a` | M3 契约、PRD v0.9、错误码 21001/40060-40061/42001-42007 |
| `70f1ddc` `e6b41db` `825c4aa` `ef4ff17` `9fde7f5` `718d934` `e6e8ebb` `2831b4b` `e1d148c` | M3：hr/h5/admin 前端页面、job 举报、ai 问答+洞察、user 管理、analytics、fair 服务、job 健康指示器修复 |

---

## 3. 功能验收对照（PRD 需求域）

| 需求域 | 状态 | 证据 |
| --- | --- | --- |
| ACC 账号 / 三端登录 / 角色隔离 / JWT / 网关双层校验 | ✅ | 单测 + E2E A0/A1/B1 + UI 真实登录表单 |
| HR-ENT 企业认证入驻（资料/资质上传 S3/审核/驳回重提/主页） | ✅ | company 48 单测 + E2E B2 + 预签名 URL 实测 |
| HR-JOB 职位管理（草稿/AI 生成 JD+画像/提交风控/AI 机审/审核/上下架/ES 搜索/Redis 缓存/推荐） | ✅ | job 134 单测 + 77 项运行期 + M1 E2E + B3 |
| JS-RES 在线简历 / 附件解析（PDF/DOCX）/ AI 诊断 | ✅ | resume 36 单测 + 真实 AI 诊断/解析 |
| JS-JOB 搜索 / 推荐（ES+意向规则，D19）/ 详情 / 投递 / 进度跟踪 | ✅ | E2E + H5 UI |
| AI-MTC-02 匹配评估（中枢 Kafka→AI→回写，5 维加权） | ✅ | M1/M2 E2E：93 分、90 分两次真实评分 |
| ADM 企业审核 / 内容风控队列（AI 风险等级 + 全量人工） | ✅ | company/notify 单测 + E2E + admin UI |
| NTF 站内信（Kafka `zpy.notify.event`、未读/已读/全部已读） | ✅ | 多类通知实测（认证/职位/投递/邀约/Offer/沟通/招聘会/驳回） |
| 沟通（会话/消息增量/未读/已读/通知） | ✅ | application 179 单测 + E2E（HR↔候选人双向） |
| 面试邀约（状态机/懒过期/确认/拒绝/撤回） | ✅ | E2E + hr/h5 页面 |
| AI 面试（出题/追问/作答/评分/报告，Mongo `interview_sessions`） | ✅ | 真实 10 轮作答 + 报告 10s 就绪（overallScore/suggestion/维度分） |
| Offer 决策（D9 无面试拦截 40046 / 接受 / 拒绝 / 过期 / 入职结案） | ✅ | E2E：40046 拦截 → 发放 → 接受 → ACCEPTED + 通知 |
| 语音：ASR 真实调用 + 失败 50002 降级文字；TTS 合成与开关式播报（D1/D21，见 §3.5） | ✅ | E2E J1–J3：TTS 200 audio/wav → ASR 回环转写一致 → 非法音频 50002；H5 无头浏览器实测播报开关 / 重播 / 录音转写 |
| 招聘会（三端：发布/报名/审核/关联职位/公开浏览） | ✅ | fair 69 单测 + 167 项运行期 + M3 E2E C1–C4 + UI |
| 数据看板（HR / 管理端）+ AI 招聘分析洞察 | ✅ | analytics 42 单测 + M3 E2E F1/F2/F4 + UI 截图 |
| 求职助手智能问答（多轮 + 上下文 + 安全边界） | ✅ | M3 E2E F3 + AI 真实调用（越界拒绝） |
| 职位举报 + 管理端处置（DISMISS/RESOLVE 联动下架） | ✅ | job 134 单测 + M3 E2E D1/D2 |
| 管理端用户管理（列表过滤/禁启用/禁止操作 ADMIN） | ✅ | user 22 单测 + M3 E2E E1–E4 |
| 智能调度中枢（匹配评估 / 面试出题 / 面试评估三条 Kafka 链路 + 幂等/重试/任务记录） | ✅ | hub 56 单测 + E2E + hub_tasks 统计 |

### 截图（`docs/acceptance/screenshots/`）
- `hr_candidate_detail.png`：HR 候选人详情（90 分匹配评分 + 五维进度条 + 推荐理由 + 简历快照）
- `hr_analytics.png`：HR 招聘数据看板
- `admin_analytics.png`、`admin_users.png`：管理端数据分析与用户管理
- `h5_home.png`（375px）：H5 首页（招聘会入口 + 为你推荐 意向匹配）
- `h5_application_detail.png`：H5 投递详情

---

## 3.1 M4 P1 收尾验收（2026-12-21 追加）

**M4 交付**：收藏职位（JS-JOB-07）、多份简历设默认/可见性开关（JS-RES-04/05）、HR 人才搜索（HR-CAND-06，仅开放简历+脱敏摘要）、管理端操作日志（ADM-SYS-03，四源聚合）、中枢任务观测（HUB-05）、Neo4j 技能图谱接口（AI-KG-01/02 真实实现，容器 Neo4j 5.26）。

- 后端单测合计更新为约 **751**（job 144、resume 82、user 23、analytics 65、hub 74，其余同前）。
- **M4 E2E：18 / 18 通过**（`scripts/e2e/e2e_m4.py`，经网关）：多份简历+默认唯一、可见性 PUT 不可覆盖、人才搜索脱敏命中/未开放不出现/城市+类别过滤/SEEKER 20003、收藏/幂等/取消/40010、操作日志聚合+类型过滤+禁用用户留痕、中枢任务列表+FAILED 过滤+越权 20003、网关带 token 调 `/api/ai/kg/recall` 返回匹配（2.5 分）且无 token 401。
- **M4 UI 检查：6 / 6 通过**（`scripts/e2e/ui_check_m4.mjs`，Headless Chrome）：hr `/talent`、h5 `/h5/favorites`、`/h5/resume`（多份 chips+可见性开关）、职位详情已收藏态、admin `/admin/logs` 双 Tab 均有真实数据。
- 新增截图：`hr_talent.png`、`h5_favorites.png`、`h5_resume_multi.png`、`admin_logs_tasks.png`。
- 相关提交：`ba57336`（admin 日志页）、`710611b`（hr 人才搜索）、`6b7b914`（job 收藏）、`d0f2c13`（h5 收藏+简历 UI）、`f09edc9`（resume 可见性/人才搜索）、`6af925d`（AI KG）、`67d3446`（OPS 后端）、`8c47c73`（M4 契约）。
- Neo4j 实测：Skill 8 / Job 1 / Candidate 2，recall `["Java","MySQL"]`→score 2.5、JOB recall 3.5，非法入参 422。

## 3.2 M5 收口验收（2026-12-21 追加）

**M5 交付**：企业成员协作（HR-ENT-05：邀请/移除成员、`/mine` 带 myRole、成员共享同企业职位与候选人数据、owner-only 写操作）+ 按职位推荐候选人（HR-CAND-07 规则版：职位快照关键词匹配开放简历打分，脱敏摘要 + matchedSkills/matchCount；D19 规则版）。

- 后端单测合计更新为约 **856**（user 29、company 79、job 155、resume 139、其余同前）。
- **M5 E2E：26 / 26 通过**（`scripts/e2e/e2e_m5.py`，经网关）：邀请 SEEKER→30012、邀请 HR2 成功（脱敏手机号）、重复→30010、成员收到「已加入企业」站内信、成员 `/mine` 同公司 MEMBER、共享看/管理职位、成员新建职位进入企业共享列表、成员改企业资料/提交认证/邀请/移除均 20003、外部 HR 20003、推荐候选人命中开放简历（matchedSkills Java/Spring Boot、姓名脱敏）、SEEKER 调推荐 20003、职位不存在 40010、移除成员成功/再删 30011/归属消失、HR 候选人列表回归可用。
- **M5 UI 检查：3 / 3 通过**（`scripts/e2e/ui_check_m5.mjs`）：`/members` 企业成员页（OWNER 视角）、`/talent` 按职位推荐 Tab 切换、选择职位点击推荐出结果。
- 新增截图：`hr_members.png`、`hr_talent_recommend.png`。
- 相关提交：`bd852e1`（M5 契约）、`55fdd23`（hr-web 成员页+推荐）、`a1502de`（company/user/job 成员后端）、`156d4ca`（resume 推荐接口）。

## 3.3 M6 收尾加固验收（2026-12-21 追加）

**M6 交付**：面试邀约撤回（HR-INT-02 撤回：PENDING/CONFIRMED→WITHDRAWN、投递退回 CHATTING + timeline、通知候选人、hr-web 撤回按钮）；企业冻结/解冻（ADM-USR-04：V4 frozen 字段、冻结/解冻接口+通知、公开主页隐身 30003、job submit 拦截 30013、admin-web 列表/详情冻结操作与已冻结标签）；职位到期自动过期（HR-JOB-06：`@Scheduled` 每 30 分钟 + ADMIN `POST /api/job/admin/jobs/expire-scan`、置 EXPIRED、ES/Redis 清理）。

- 后端单测合计约 **891**（application 187、company 94、job 167、resume 139、其余同前）。
- **M6 E2E：18 / 18 通过**（`scripts/e2e/e2e_m6.py`，经网关）：新建职位发布→投递→匹配 69 分→邀约 PENDING→撤回 WITHDRAWN→投递退回 CHATTING+timeline→再撤 40041；冻结→公开主页 30003 / mine frozen / 冻结企业 submit 30013→解冻恢复；deadline 置昨日→expire-scan 过期→详情 40002 / 搜索消失 / manage EXPIRED / HR 调 expire-scan 20003。
- **M6 UI 检查：2 / 2 通过**（`scripts/e2e/ui_check_m6.mjs`）：hr 候选人详情显示「撤回邀约」按钮（PENDING 邀约）；admin 企业认证审核「已通过」Tab 行内显示冻结操作。
- 新增截图：`hr_candidate_withdraw.png`、`admin_company_audits_freeze.png`。
- 相关提交：`fb2858b`（M6 契约）、`948656c`（M6-A 撤回）、`61d10c8`（M6-B 冻结+过期）。

## 3.4 前端视觉重设计（unslop，2026-12-21 下午）

- 依据 `docs/DESIGN_SYSTEM.md`：方向「云图与坐标纸」——暖纸底 `#f5f2eb`、三级墨色、唯一强调色墨蓝 `#2946c4`、低饱和语义色、发丝线、宋体品牌/页题、等宽数字、云图坐标环 `.zpy-mark` + 等高线纹理 `.zpy-contour`。
- 共享主题 `frontend/packages/shared/src/theme.css`（Element Plus / Vant 变量全量覆盖 + 工具类），三端 `main.ts` 引入。
- hr-web：分屏品牌登录页、232px 分组侧栏（移除 M1 调试徽标）、看板定制图表（KPI 等宽大数字/状态排行细条/墨蓝趋势柱/双转化块）、候选人详情 SVG 环形分数仪 + 五维细条 + 点线时间线、全站页面头/表格/自绘空态。
- admin-web：分屏登录、三分组侧栏、数据总览/数据报表（不等宽 KPI、中文状态排行、双系列趋势）、审核/风控/举报/用户/招聘会/日志页统一规范、自绘空态。
- h5-web：品牌 hero 登录、首页（宋体主标题/搜索胶囊/墨蓝描边招聘会卡/重构 JobCard）、简历多份 chips + 可见性开关（修复标题重复）、面试房间/聊天气泡/助手/时间线统一、全部自绘空态。
- 验收：三端 `pnpm --filter <app> build` 通过；Headless Chrome 重截 37 张（`docs/acceptance/screenshots/redesign/`，脚本 `scripts/e2e/ui_shots_redesign.mjs`），仅登录页 favicon 404；同时修复实测发现的 analytics 数值 bug（`avg_match_score` numeric→Double 转换异常被吞导致投递统计为 0）与本地 PG 连接上限治理（`max_connections=300` + 各服务 Hikari 池 5）。

## 3.5 语音能力补齐验收（D21，2026-12-21 追加）

**交付**：修正 D20 误判——DeepSeek 官方 Tools API 实际提供 `/v1/tools/asr`（ASR）与 `/v1/tools/tts`（TTS），复用 `DEEPSEEK_API_KEY` 与 `DEEPSEEK_BASE_URL`（不再有 `DEEPSEEK_ASR_*` / `DEEPSEEK_TTS_*` 环境变量，PRD D21）。
- ai-service：`POST /api/ai/voice/tts`（AI-VOC-02）真实实现：JSON `{text, voiceId ∈ stella|tide, format ∈ wav|pcm, filterMarkdown}` → 音频流（`audio/wav` / `audio/pcm`）；校验文本非空 / ≤10000 计费字符 / 请求体 ≤64KiB；规范化官方流式 WAV 的 `0xFFFFFFFF` 占位长度后再返回；上游 400 → 422 `TTS_TEXT_REJECTED`，429/503/5xx/截断/非法 → 502 `TTS_FAILED`，超时 → 504 `TTS_FAILED`，无 Key → 503 `TTS_NOT_CONFIGURED`。`POST /api/ai/voice/asr`（AI-VOC-01）对齐官方 `/v1/tools/asr`（multipart 仅 `file`，16-bit PCM WAV / Ogg Opus，≤8MiB、≤120 秒，返回 `{text, durationMs}`）；无 Key → 503 `ASR_NOT_CONFIGURED`，上游失败 / 超时 → 502 / 504 `ASR_FAILED`（application-service 统一映射 50002 提示改用文字作答）。
- h5-web 面试房间：录音改为浏览器端 `decodeAudioData` + `OfflineAudioContext` 重采样为 16kHz 单声道 16-bit PCM WAV（`utils/wav.ts`，120 秒自动停止）后上传；新增「语音播报」开关（JS-INT-04，默认关、偏好存 localStorage）：开启后题目 / 追问变化自动调用 `/api/ai/voice/tts`（经网关 JWT）合成并播放，播完 / 自动播放被拦截 / 停止后可点击重播（不重复请求），失败显示「语音播报暂不可用，可直接查看文字」静默降级。

**验证（真实调用，非打桩）**：
- AI 服务直连（8200）：TTS stella 200 `audio/wav` 255,404 B（24kHz 单声道 16-bit，5.32s，延迟 1.65s）、tide 200（2.76s）、pcm 200 `audio/pcm` 92,160 B（偶数，1.92s）；空文本 / 空白 / 非法音色 / 超长（5001 个中文 = 10002 计费字符）→ 422；ASR 回环：stella 音频 → 「你好，欢迎参加本次A I面试，请先做一个简单的自我介绍。」（durationMs 5320），tide 音频 → 「请介绍一下你最近负责的一个项目。」（durationMs 2760）；非法音频 → 502 `ASR_FAILED`，空文件 → 422。
- E2E M1+M2（`scripts/e2e/e2e_m1_m2.py`，经网关 18080）：**35 / 35 通过**（原 33 项，J 步扩展为 J1–J3）：J1 经网关 JWT 调 TTS → 200 `audio/wav`（236,204 B）；J2 将合成音频上传 `/api/application/interviews/{id}/transcribe` → 真实 ASR 转写与原文一致、录音入 S3（`interview/audio/{inviteId}/{uuid}.wav`）；J3 非法音频 → 50002「语音识别失败，可改用文字作答」。
- H5 浏览器实测（Headless Chrome 159 CDP 375×812，真实账号 / 真实面试邀约 / 假麦克风喂入 TTS 合成语音）：开关默认关 → 打开即请求 `/api/ai/voice/tts` 200 `audio/wav` 并进入「停止播放」；停止 →「播放题目」，再次点击重播且不重复请求 TTS；点击「语音作答」→ 录制 → 本地转 WAV → `/transcribe` 200 → 文本框自动填入「你好，欢迎参加本次AI面试，请先做一个简单的自我介绍。…」并提示「语音识别完成，已填入回答」；无 JS 异常。截图：`docs/acceptance/screenshots/voice/h5_interview_tts_on.png`、`h5_interview_voice_answer.png`。
- 前端构建：`pnpm --filter h5-web build`（vue-tsc + vite）通过；`encodeWavPcm16` 以 Node 直跑 + Python `wave` 校验（16kHz / 单声道 / 16-bit / 1.00s，峰值 ±16384）。

## 3.6 管理端「用户与系统」补全验收（M7，2026-12-21 晚追加）

**交付**：`/admin/roles` 管理员与角色（ADM-USR-02/03）+ `/admin/settings` 系统配置（ADM-SYS-01/02/04），按 `docs/M7_CONTRACTS.md` 实现：
- **RBAC**：10 个权限点（总览 2 / 审核与风控 4 / 用户与系统 4）+ 通配 `*`；内置角色 超级管理员（`*`）/ 审核员 / 运营；JWT 增加 `perms` claim（`AuthUser.permissions` 为 null 的旧 Token/单测构造视为不受限）；`AdminPermissions` 守卫接入 company / job / fair / analytics / hub / user 全部管理端接口（缺权限点 → 20003「无权限访问该功能」）；admin-web 通过 `GET /api/user/admin/me` 过滤菜单并做路由守卫，顶栏显示角色名。
- **管理员账号**：管理员列表 / 创建 / 启禁用 / 改角色 / 重置密码；自身与 SUPER_ADMIN 账号保护（21006，SUPER_ADMIN 账号仅本人可重置自己密码）；角色 CRUD（内置保护 21004、被引用 21005、编码重复 21003、角色不存在 21002）。
- **系统配置**：数据字典（5 类 52 项种子，增删改 / 排序 / 启停；公开 `GET /api/user/dicts` → hr-web 职位编辑 4 字段与企业入驻行业/城市改为 `el-select filterable allow-create` 消费）；公告管理（公告 NOTICE / 横幅 BANNER，启停、排序、生效时间窗；公开 `GET /api/user/announcements/active` → h5 首页展示横幅卡片 + 公告条）；风控规则（本地敏感词检测开关 + 命中高风险禁止提交开关；敏感词库单增 / 批量 / 启停；内部 `GET /api/user/internal/risk/sensitive-words` 供 job-service 调用）。
- **职位提交联动**：job-service `RiskClient`（失败降级 Optional.empty 不阻塞）→ `JobService.submit` 本地扫描 `title+description`，`blockOnHigh=true` 且命中 HIGH → 40015（不调 AI、不改状态、不写 review）；否则与 AI-CRC-01 合并：hitItems 去重追加（`{category, keyword, reason: 命中平台敏感词库（…）}`）、riskLevel 取最高等级、summary 追加本地命中数 / 降级文案。
- 迁移 `V3__admin_rbac.sql`、`V4__system_config.sql`；新错误码 21002–21007、40015（docs/error-codes.md）。

**验证（真实中间件 + 真实 DeepSeek + 真实浏览器）**：
- 后端全量 `mvn install`：**1068** 项单测全绿（common 47 / gateway 12 / user 159 / company 96 / job 193 / resume 139 / application 187 / fair 69 / notify 19 / analytics 71 / hub 76）。
- **M7 E2E：78 / 78 通过**（`scripts/e2e/e2e_m7.py`，经网关 18080）：A 管理员登录/权限目录 10 项/3 内置角色；B 角色 CRUD 与校验（21003/21004/21002/10002）；C 创建受限角色+管理员 → 新管理员登录验证跨服务 RBAC（内容风控放行；认证审核/用户管理/系统配置/运营洞察 20003）→ 角色补权后旧 token 仍 20003、重登生效 → 禁用后登录 20005 → 重置密码（旧 20004 / 新成功）→ 自身与 SUPER_ADMIN 账号 21006 → 被引用角色 21005 → 改绑 AUDITOR 后删除自定义角色成功；D 字典增删改启停与公开接口联动（21007/10002）；E 公告生效时间窗、sortOrder、下线、非法 linkUrl/时间区间；F 风控配置读写、敏感词单增（重复大小写不敏感 10002）、批量（created=2/skipped=1）、停用后内部接口不返回、内部接口无 token 403/20003、含敏感词职位提交 40015（状态仍 DRAFT、未写 review）→ 关闭拦截后提交进入 REVIEWING 且 `riskLevel=HIGH`、hitItems 含本地敏感词（AI summary 追加「本地敏感词检测命中 1 项」）；脚本 finally 恢复配置并清理测试数据（已复核：`blockOnHigh=false`、敏感词回到 6 条种子、生效公告为空）。
- 回归：M1+M2 E2E **35 / 35**、M3 E2E **19 / 19** 通过。
- **M7 UI 检查：10 / 10 通过**（`scripts/e2e/ui_check_m7.mjs`，Headless Chrome CDP）：`/admin/roles` 渲染管理员表格（含超级管理员/审核员）、分类权限新建角色对话框（10 权限点）、关闭对话框、无控制台异常；`/admin/settings` 数据字典（城市含上海）、公告管理、风控规则三 Tab 渲染与切换。额外真实浏览器验证：受限角色（审核员）登录后侧栏仅显示 数据总览 / 认证审核 / 内容风控 / 举报处理，无 数据报表 / 招聘会管理 / 用户管理 / 管理员与角色 / 操作日志 / 系统配置，顶栏显示「审核员」，直接访问 `/admin/settings` 被路由守卫重定向到 `/admin/dashboard`；H5 首页展示生效横幅卡片与公告条；hr-web 新建职位「职位类别」下拉展开字典 43 项（技术/产品/设计/运营/市场/销售/人事行政/财务…）。
- 构建：`pnpm --filter admin-web build`、`hr-web`、`h5-web` 全部通过。
- 截图：`docs/acceptance/screenshots/admin_roles.png`、`admin_roles_dialog.png`、`admin_settings_dicts.png`、`admin_settings_announcements.png`、`admin_settings_risk.png`、`admin_auditor_menu.png`、`h5_home_announcement.png`、`hr_job_dict_select.png`。

## 3.7 全量补齐验收（M8，2026-12-21 深夜追加）

**交付**（docs/M8_CONTRACTS.md）：PRD 剩余全部功能一次性落地：
- 个人中心与账号（ACC-02/04/05/06）：`PUT /api/user/me` 扩展邮箱（唯一 21010）、头像上传 + 公开读取、改手机号（密码确认）、修改密码、账号注销（匿名化手机号/清资料/随机密码）；验证码服务（6 位码、60s 冷却 20010、10 分钟有效、错 5 次失效）+ `POST /api/user/auth/code` + `POST /api/user/auth/password/reset`（邮箱走 SMTP、手机号走可配置 Webhook 短信，未配置 21008/21009）+ 注册可选验证码开关；H5「我的」升级个人中心、HR 新增 `/settings`；HR/H5 登录页「忘记密码」。
- 企业主页（HR-ENT-04）：`PUT /api/company/companies/mine/homepage`（owner + 已认证 + 未冻结）、`POST /api/company/files/logo`、公开 `GET /api/company/files/public/{*key}`（仅 `company/logo/`）；hr-web `/company` 页面（Logo 上传 / 6 字段表单 / 主页预览 / 求职端查看）。
- 警告与日志（ADM-CRC-02 / ADM-SYS-03）：`POST /api/user/admin/users/{id}/warn`（写 USER_WARNED + Kafka `PLATFORM_WARNING` 站内信）；新增 `user_svc.admin_audit_events` 记录管理员/角色/字典/公告/风控/敏感词变更；analytics 日志聚合新增 `USER_WARN`、`ADMIN_OP` 来源；admin-web 用户页「警告」、日志页新类型与导出。
- 网关限流熔断（NFR-04）：Redis 固定窗口限流（`auth` 30 次/60s，默认 3000 次/60s，超限 429/60002；Redis 异常 fail-open）+ Resilience4j CircuitBreaker（下游 5xx/异常 → fallback 503/60003，响应超时 90s）。
- 邮件/短信与通知偏好（NTF-03/04/05/06）：notify-service 5 类偏好（GET/PUT `/api/notify/preferences`，消费端按偏好跳过）+ SMTP 邮件通知（默认排除 MESSAGE 类）+ 可选短信通知（Webhook）；user-service 内部联系人接口；H5/HR 设置页偏好开关。
- 中枢限流与优先级（HUB-06）：`AiQuotaGate`（总并发 3、批量匹配 1、面试类优先唤醒、获取超时 120s）+ `GET /api/hub/admin/quota`。
- 流式问答（JS-QA-01 / AI-QA-01）：ai-service `POST /api/ai/qa/chat/stream`（SSE `delta`/`done`/`[DONE]`、流中 error 帧）+ H5 助手增量渲染（首个 delta 前失败自动回退非流式）。
- 录音回放（HR-INT-03 / D12）：`GET /api/application/interviews/{inviteId}/recordings` 与 `.../recording?key=`（HR 本企业、key 前缀校验、40051）；hr-web 报告页逐题「播放录音」。
- 预测分析（HR-ANA-03 / AI-ANL-02）：ai-service `POST /api/ai/analysis/forecast`（demandTrend / recruitmentDifficulty / timeToHire / supplyGap / risks / actions，服务端范围钳制）+ analytics `POST /api/analytics/hr/forecast`、`/admin/forecast`（真实看板 stats + 近 30 天趋势 + avgOfferResponseDays）+ 两端分析页「AI 趋势预测」卡片。
- 报表导出（ADM-ANA-03）：`GET /api/analytics/admin/export?type=overview|audit-logs`（UTF-8 BOM CSV，权限分别 `analytics:view` / `log:view`）+ admin 分析页/日志页下载按钮。
- 渠道分发（CHN-01/02/03）：job-service `dist_channels/dist_deliveries/dist_callbacks`（V5）、HMAC-SHA256 签名推送（PUBLISH/OFFLINE/PING）、回传接口验签、渠道 CRUD/测试/事件分页（`system:manage`）、admin 设置页「渠道分发」Tab；H5 职位分享（复制链接 + 750×1000 canvas 海报下载）。
- 本地 Embedding + Milvus 向量召回（AI-MTC-01/03，D19→D22）：`bge-small-zh-v1.5` ONNX（512 维，hf-mirror 下载脚本，`ai-service/models/` gitignored）+ Milvus 2.4.15（`pymilvus 2.5.18`）；`/api/ai/matching/embed|embed/remove|recommend`；job/resume 发布/保存/可见性变更写向量；求职者职位推荐升级混合召回（向量命中优先 → 意向 → 最新，`strategy=VECTOR_MATCH`），人才推荐规则为主 + 向量补充；`POST /api/job/admin/vectors/reindex`。
- 新错误码 20008–20010、21008–21011、40016、40051 已登记；AI 新 code `EMBEDDING_NOT_CONFIGURED` / `MILVUS_UNAVAILABLE`；ai-service 已无 501 占位（版本 0.7.0）。

**验证（真实中间件 + 真实 DeepSeek + 真实浏览器 + 真实 Milvus / 本地模型）**：
- 后端全量 `mvn install`：**1533** 项单测全绿（common 47 / gateway 37 / user 275 / company 129 / job 293 / resume 166 / application 210 / fair 69 / notify 98 / analytics 114 / hub 95）；较 M7 新增 465 项。
- **M8 E2E：152 / 152 通过**（`scripts/e2e/e2e_m8.py`；前置：`scripts/e2e/m8_channel_sink.py` 本地 SMTP:1025 + HTTP:18081 模拟接收端，user/notify 服务配置 `MAIL_HOST/MAIL_PORT/SMS_WEBHOOK_URL` 等环境变量）：A 个人中心（改资料 / 邮箱唯一 21010 / 头像上传与公开读取 / 改手机号 / 注销 20004+20005）；B 邮箱 EMAIL 验证码重置、SMS 验证码重置、验证码复用 20009、60s 冷却 20010、不存在账号 20008；C 企业主页 Logo / homepage / 公开主页 / 未认证拒绝；D 警告通知到达、warn ADMIN 20003、USER_WARN 与 ADMIN_OP 日志；E 偏好关闭 SYSTEM 后警告不入站内信、恢复后到达；F HR/平台预测结构校验、overview / audit-logs CSV（BOM / 表头 / 行）、受限角色 20003；H 流式问答（SSE、多 delta、done+[DONE]）与非流式回归；I 渠道 PING / PUBLISH / OFFLINE 推送签名校验、事件列表、回传验签 / 20003 / 40016、不返回 secret、删除；J 录音回放全链路（面试 → TTS WAV → transcribe → recordings/recording，SEEKER / 跨企业 20003、非法 key 10002、缺失 40051）；K 向量 embed/recommend（queryId 首位 Java 0.87 > 设计、queryText、NONE、city 过滤、remove）与业务链路 reindex 后 seeker 推荐 `strategy=VECTOR_MATCH` 含本次职位；L 中枢配额快照；G 连续错误密码登录 → HTTP 429 / code 60002。
- 回归全绿（每轮脚本前清理 Redis `zpy:rl:*`）：M1+M2 **35/35**、M3 **19/19**、M4 **18/18**、M5 **26/26**、M6 **18/18**、M7 **78/78**；累计 E2E **346** 项。
- **M8 UI 检查：28 / 28 通过**（`scripts/e2e/ui_check_m8.mjs`，Headless Chrome CDP）：admin 用户警告 / 日志新类型与导出 / 分析预测与导出 / 设置「渠道分发」Tab 与新建渠道对话框；hr `/company` 表单+预览、`/settings`、登录页忘记密码弹窗、`/analytics` 预测入口；h5 登录忘记密码、`/h5/me` 个人中心、求职助手真实流式回复（213 字）、职位详情分享弹层与 750×1000 海报（data:image/png 预览 + 保存按钮）；全部无控制台错误。
- 集成期修复（复现后修复并复测）：notify-service `NotificationMailSender` 多构造器缺 `@Autowired` 导致启动失败；user-service 注销随机密码超 BCrypt 72 字节上限导致 60003（改为 UUID）。
- 截图（14 张，`docs/acceptance/screenshots/`）：`admin_users_warn.png`、`admin_logs_m8.png`、`admin_analytics_m8.png`、`admin_settings_channels.png`、`admin_settings_channel_dialog.png`、`hr_company.png`、`hr_settings.png`、`hr_forgot.png`、`hr_analytics_m8.png`、`h5_login_m8.png`、`h5_me_m8.png`、`h5_assistant_stream.png`、`h5_job_share_sheet.png`、`h5_job_share.png`。
- 运行说明：本地以 `m8_channel_sink.py` 模拟 SMTP / SMS / 渠道接收端（消息落 `%TEMP%/zpy_m8_sink.jsonl`），生产配置真实环境变量即可；`ai-service/models/bge-small-zh-v1.5` 由 `ai-service/scripts/download_embedding_model.py` 下载（不入库）。

## 3.8 代码审查与修复（OCR 审查 6fa0caf，2026-12-22 追加）

- 使用 `ocr review --commit 6fa0caf`（4 分片并行，172 个生产文件；测试/文档自动跳过）审查 M8 提交；原始 58 条评论（critical 1 / high 2 / medium 24 / low 31）逐条对照源码核实、去重后确认 **3 High + 21 Medium** 问题，用户要求「全部修掉」后全部修复（详细说明见 `docs/M8_CONTRACTS.md` §15）。
- **High**：① 共享 `getUser()/normalizeAuthUser()` 丢 `email` + H5 资料未加载时改昵称误清空邮箱；② `/api/ai/matching/embed|embed/remove|recommend` 仅靠网关任意 JWT 可调 → 改为 `X-Internal-Token` 内部鉴权（job/resume 客户端携带）；③ 验证码错误尝试计数被调用方事务回滚导致「错 5 次失效」无效 → 独立 `REQUIRES_NEW` 事务提交。
- **Medium**：验证码原子消费/发码咨询锁占位防冷却竞态、密码 UTF-8 ≤72 字节、换头像/注销删除旧 S3 头像并收紧公开读取、警告通知 afterCommit、偏好查询 fail-open、通知分发异步线程池+日志脱敏、audit-logs CSV 公式注入中和、渠道 Webhook `WebhookUrlGuard`（私网/重定向拒绝，`CHANNEL_ALLOW_PRIVATE_HOSTS` 本地放行）、事件分页 SQL 合并、推荐去 `@Transactional`、过期向量异步删除、ResumeClient profile-only 简历、简历向量字段清洗、`AiQuotaGate` 丢失唤醒/优先级反转、Milvus 客户端锁/upsert load、`queryId` 限长、HR 企业主页 H5 地址可配置、H5 流式地址常量。
- **复验**：后端全量 `mvn install` 单测 **1606** 全绿（较 M8 首验 +73）；**M8 E2E 157/157**（较 §3.7 新增 K0a/K0b/K0c 向量接口 403 越权断言、B17/B18 验证码错 5 次失效断言，K 场景改直连 AI + 内部 Token、并用唯一语义 token 稳定向量排名）；回归 M1+M2 35/35、M3 19/19、M4 18/18、M5 26/26、M6 18/18、M7 78/78（累计 E2E **351** 项）；**M8 UI 28/28**（前端修复后复跑，截图无视觉变化）。
- **Low 等级清理（2026-12-22 追加）**：OCR 的低风险项也已逐项处理——`errors.py` 补 `/api/ai/matching/embed/remove` 路径映射；`milvus_store`/`embedding` 的 `requirement` 归属按操作区分（写/删 AI-MTC-01、检索 AI-MTC-03）；下载脚本 416 校验远端大小；`ChannelDispatchService` 删除未用 import + 有界线程池（2 线程 / 队列 500 / 拒绝丢弃记日志）；`ResumeClient` 取 `startDate` 最近的经历；`TalentRecommendService` 向量候选改批量 `findByIds` 消除 N+1；`AnalyticsExportService` 表头复用常量；`AiInsightClient` 去未用参数；`AuditLogService` 降级导出每来源 `LIMIT 5000`；`CompanyFileService` 存储异常加 warn 日志；`SmsClient` 请求构造移入 try；内部联系人接口对已注销账号返回 `phone=null`；`AccountRecoveryService` 清理不可达 REGISTER 邮件分支；admin 预测失败清空旧结果；HR 预测类型联合收窄；H5 海报保存提示/异步 loading/删除死色值。复验：全量单测 **1618** 全绿；M8 E2E 157/157；回归 35+19+18+26+18+78 全绿（E2E 351）；M8 UI 28/28。
- 集成期注意：本地模拟渠道接收端（127.0.0.1:18081）需 `CHANNEL_ALLOW_PRIVATE_HOSTS=true`（重启脚本已配置）；M8 E2E 的 K 场景需 `X-Internal-Token: zpy-internal-dev-token` 直连 8200。

## 4. 明确未完成 / 延期项（如实记录，M8 后更新）

| 项 | 状态 | 原因/说明 |
| --- | --- | --- |
| 真实第三方供应商账号与平台协议对接（SMTP 服务商 / 短信签名与模板报备 / 社交与招聘平台渠道适配） | 待部署方提供 | 通道与渠道适配层已实现（SMTP / Webhook 短信 / 带签名的渠道 Webhook 协议），缺省未配置时明确报错；本地以模拟接收端验收（§3.7）；提供真实账号或平台协议后配置环境变量或加适配器即可 |
| CI/CD 与业务服务容器化（GitHub Actions、业务服务 Dockerfile / 一键部署） | 未实现（工程化建议） | 本地 compose 仅起中间件，业务服务以 jar / pnpm / uvicorn 运行；不涉及 PRD 功能项，未在本地验证 |

> 说明：PRD 全部功能需求已落地（D20 误判由 D21 修正见 §3.5；D19 向量召回由 D22 以本地 ONNX + Milvus 落地见 §3.7）；既有技术限制：PDF 简历仅支持可复制文本（不做 OCR 扫描件）、旧版 `.doc` 不支持。

---

## 5. 复跑方式

前置：Docker Desktop 已启动且 `cd deploy && docker compose up -d`（10 容器 Up）。

```bash
# 1) AI 服务
cd ai-service && .venv/Scripts/python.exe -m uvicorn app.main:app --port 8200 &

# 2) 10 个 Java 服务 + 网关（全部 NACOS_ENABLED=true）
export JAVA_HOME=/e/Develop/JDK17
for m in user company job resume application fair notify analytics hub; do
  NACOS_ENABLED=true "$JAVA_HOME/bin/java" -jar backend/zpy-$m-service/target/zpy-$m-service-0.1.0-SNAPSHOT.jar &
done
NACOS_ENABLED=true "$JAVA_HOME/bin/java" -jar backend/zpy-gateway/target/zpy-gateway-0.1.0-SNAPSHOT.jar &

# 3) E2E（等全部健康后）
cd ai-service
PYTHONIOENCODING=utf-8 .venv/Scripts/python.exe ../scripts/e2e/e2e_m1_m2.py   # M1+M2 35 项（J1–J3 含真实 TTS→ASR 回环）
PYTHONIOENCODING=utf-8 .venv/Scripts/python.exe ../scripts/e2e/e2e_m3.py      # M3 19 项
PYTHONIOENCODING=utf-8 .venv/Scripts/python.exe ../scripts/e2e/e2e_m7.py      # M7 78 项（RBAC/管理员/字典/公告/风控规则）
# M8 152 项（个人中心/验证码/企业主页/警告日志/偏好/预测/导出/流式/渠道/录音/向量/限流）：
#   1) 启动本地模拟接收端：.venv/Scripts/python.exe ../scripts/e2e/m8_channel_sink.py &
#   2) user-service / notify-service 带 MAIL_HOST=127.0.0.1 MAIL_PORT=1025 MAIL_FROM=noreply@zhipinyuntu.local
#      SMS_WEBHOOK_URL=http://127.0.0.1:18081/sms（notify 另加 NOTIFY_SMS_ENABLED=true）
#   3) 确保 ai-service 模型已下载（../ai-service/scripts/download_embedding_model.py）且 Milvus 运行
PYTHONIOENCODING=utf-8 .venv/Scripts/python.exe ../scripts/e2e/e2e_m8.py      # M8 152 项（G 限流放最后；跑完清 Redis zpy:rl:*）

# 4) 前端（三端 dev）
cd frontend && pnpm --filter hr-web dev & pnpm --filter h5-web dev & pnpm --filter admin-web dev &
# UI 检查需先起 headless Chrome --remote-debugging-port=9222，再 node scripts/e2e/ui_check_routes.mjs
```

演示账号：管理员 `13800000000 / Admin@123456`；HR / 求职者可在登录页注册（或使用本地测试库中已有账号）。
E2E 脚本会生成新手机号数据并在本地库留存测试记录。
