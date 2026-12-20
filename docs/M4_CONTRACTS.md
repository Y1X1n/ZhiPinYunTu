# M4 接口与集成契约（M4_CONTRACTS）—— P1 收尾

| 项 | 内容 |
| --- | --- |
| 版本 | v1.0（2026-12-21） |
| 依据 | [PRD.md](PRD.md) v1.0、[M1_CONTRACTS.md](M1_CONTRACTS.md) §0、[M3_CONTRACTS.md](M3_CONTRACTS.md) §0、[DEV_STANDARDS.md](DEV_STANDARDS.md)、[ACCEPTANCE_M1-M3.md](ACCEPTANCE_M1-M3.md) §4 |
| 范围 | 收藏职位（JS-JOB-07）、简历多份/可见性/设默认（JS-RES-04/05）、HR 人才搜索（HR-CAND-06）、管理端操作日志（ADM-SYS-03）、中枢任务观测（HUB-05）、Neo4j 技能图谱接口（AI-KG-01/02） |

全局约定（Result 信封、JWT/角色 20003、分页 PageResult、ISO 时间、@PublicApi/@InternalApi、错误码登记、env 服务地址）延续 M1/M2/M3。**本契约不新增错误码**（复用已有 10002/20003/40002/40010/41001 等）。

---

## 1. job-service 增量：收藏职位（JS-JOB-07）

迁移 `V4__favorites.sql`（schema `job_svc`，不改 V1–V3）：
```sql
CREATE TABLE IF NOT EXISTS job_svc.job_favorites (
  id BIGSERIAL PRIMARY KEY,
  user_id BIGINT NOT NULL,
  job_id BIGINT NOT NULL,
  created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
  UNIQUE (user_id, job_id)
);
CREATE INDEX IF NOT EXISTS idx_favorites_user ON job_svc.job_favorites (user_id, created_at DESC);
```
| 方法 | 路径 | 权限 | 说明 |
| --- | --- | --- | --- |
| POST | `/api/job/jobs/{jobId}/favorite` | 登录（任意角色） | 职位不存在 40010；职位非 `PUBLISHED` → 40002；幂等插入（已收藏直接成功）；返回 `{jobId, favorited: true}` |
| DELETE | `/api/job/jobs/{jobId}/favorite` | 登录 | 幂等删除；返回 `{jobId, favorited: false}` |
| GET | `/api/job/favorites/mine?page=&pageSize=` | 登录 | 本人收藏列表按收藏时间 DESC：`PageResult<{id(jobId), title, companyId, companyName, city, category, workType, salaryMin, salaryMax, salaryNegotiable, experience, education, status, favoritedAt}>`（含已下线职位，status 原样返回；分页 total 为收藏总数） |

## 2. resume-service 增量：多份简历默认标记 / 可见性 / 人才搜索

- Mongo 文档 `resumes` 增加 `visibility` 字段：`APPLICATIONS_ONLY`（默认，缺省视同）| `OPEN_TO_RECOMMEND`（允许 HR 在人才搜索中发现）。
- 现有 `GET /api/resume/resumes/mine`、`GET /api/resume/resumes/{id}`、POST/PUT 返回体增加 `visibility`（缺省输出 `APPLICATIONS_ONLY`）；PUT 更新时**保留服务器原 visibility**（不允许通过 PUT 改 visibility，走专门接口）。
| 方法 | 路径 | 权限 | 说明 |
| --- | --- | --- | --- |
| POST | `/api/resume/resumes/{id}/default` | 登录（本人） | 将该简历设为默认（同用户其余置 false）；返回简历对象；不存在 41001；非本人 20003 |
| PUT | `/api/resume/resumes/{id}/visibility` | 登录（本人） | body `{visibility: "APPLICATIONS_ONLY"|"OPEN_TO_RECOMMEND"}`（非法 10002）；更新并返回 `{id, visibility}` |
| GET | `/api/resume/talent/search?keyword=&city=&category=&page=1&pageSize=10` | **HR**（非 HR 20003） | 仅检索 `visibility=OPEN_TO_RECOMMEND` 的简历；`keyword` 匹配 skills/experiences/selfEvaluation/basic.name（忽略大小写）；`city` 匹配 intent.expectedCity（精确）；`category` 匹配 intent.expectedCategory（包含）；按 updatedAt DESC；**只返回脱敏摘要**：`PageResult<{resumeId, name(脱敏：保留首字，如 "张*"), expectedCity, expectedCategory, expectedSalaryMin, expectedSalaryMax, workType, skills:[string], latestExperience:{company,title,startDate,endDate}|null, updatedAt}>`（**不返回手机号/邮箱/完整经历**） |

## 3. 管理端操作日志（ADM-SYS-03）+ 中枢任务观测（HUB-05）

### 3.1 user-service：管理端操作留痕
迁移 `V2__admin_operations.sql`（user 服务此前无 V2，按现有 V1 命名延续；schema `user_svc`）：
```sql
CREATE TABLE IF NOT EXISTS user_svc.admin_operations (
  id BIGSERIAL PRIMARY KEY,
  admin_id BIGINT NOT NULL,
  target_user_id BIGINT NOT NULL,
  action VARCHAR(30) NOT NULL,        -- USER_ENABLED / USER_DISABLED
  detail TEXT,
  created_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX IF NOT EXISTS idx_admin_operations_created ON user_svc.admin_operations (created_at DESC);
```
`POST /api/user/admin/users/{id}/status` 成功变更状态时同时插入一条操作记录（detail 如 `status: ACTIVE → DISABLED`）。

### 3.2 analytics-service：聚合操作日志
| 方法 | 路径 | 权限 | 说明 |
| --- | --- | --- | --- |
| GET | `/api/analytics/admin/audit-logs?type=&page=1&pageSize=10` | ADMIN | 跨表只读聚合（按 created_at DESC，统一分页）：来源与 `type`：`COMPANY_AUDIT`（company_svc.company_audits：action SUBMIT/APPROVE/REJECT + reason → summary 如「企业认证审核：通过/驳回/提交」）、`JOB_REVIEW`（job_svc.job_reviews where decision is not null：APPROVE/REJECT + reason + risk_level → summary「职位审核：通过/驳回」）、`REPORT_HANDLE`（job_svc.reports where handled_at is not null：RESOLVED/DISMISSED + note → summary「举报处置：已处理/已忽略」）、`USER_STATUS`（user_svc.admin_operations：USER_ENABLED/USER_DISABLED → summary「用户状态：启用/禁用」）。`type` 空=全部。items：`{id, logType, actorId, targetType, targetId, summary, detail, createdAt}`，其中 `id` 为跨源唯一字符串（如 `"COMPANY_AUDIT-12"`）；`targetType`：`COMPANY`/`JOB`/`REPORT`/`USER`；detail 拼接关键信息。单源查询异常降级跳过并记日志。 |

### 3.3 hub-service：任务观测
| 方法 | 路径 | 权限 | 说明 |
| --- | --- | --- | --- |
| GET | `/api/hub/admin/tasks?status=&taskType=&keyword=&page=1&pageSize=10` | ADMIN（非 ADMIN 20003） | 查询 `hub_svc.hub_tasks`：`status`（PENDING/RUNNING/DONE/FAILED，空=全部）、`taskType`（MATCH_EVALUATE / INTERVIEW_QUESTIONS / INTERVIEW_EVALUATE，空=全部）、`keyword` 对 biz_id 模糊；按 created_at DESC；`PageResult<{id, taskType, bizId, status, retryCount, errorMsg, traceId, output, createdAt, updatedAt}>`（output 原样 JSON/对象，可为 null） |

## 4. AI 服务：Neo4j 技能图谱（AI-KG-01 / AI-KG-02）真实实现

环境：`ai-service/.env` 已配置 `NEO4J_URI=bolt://localhost:7687`、`NEO4J_USER=neo4j`、`NEO4J_PASSWORD=zpy_dev_password`；本地 Neo4j 5.26 容器运行中（`docker exec zpy-neo4j cypher-shell -u neo4j -p zpy_dev_password "..."` 可查）。
要求：使用已安装的 `neo4j` 驱动（6.x）；Neo4j 连接不可用/认证失败 → HTTP 503 `{code:"KG_UNAVAILABLE", message:"知识图谱服务暂不可用", requirement:"AI-KG-01|02"}`；LLM 失败沿用现有 502/504；确认可用后需**幂等**（`MERGE`）。

| 编号 | 方法/路径 | 请求 body | 响应 data |
| --- | --- | --- | --- |
| AI-KG-01 | POST `/api/ai/kg/build` | `{type: "JOB"|"RESUME", sourceId: string, text?: string, skills?: [string]}`（type 非法、sourceId 空 → 422；`skills` 与 `text` 至少有一个非空） | 技能抽取/归一：若 `skills` 提供则用 LLM 做归一化（同义合并如 Vue.js/Vue3、Java/J2SE 归到规范名；保留原词列表）；若只有 `text` 则 LLM 抽取关键技能（≤ 15 个）；写 Neo4j：`MERGE (s:Skill {name})`、`MERGE (e:Job|Candidate {sourceId})`、关系 `(:Job)-[:REQUIRES_SKILL]->(:Skill)` / `(:Candidate)-[:HAS_SKILL]->(:Skill)`；对不同来源提到同一技能时建立/递增技能共现 `(:Skill)-[:RELATED_TO {weight}]->(:Skill)`（按同一来源内技能共现对累加 weight，简化实现即可）；返回 `{type, sourceId, skills: [规范技能名], relationships: int}` |
| AI-KG-02 | POST `/api/ai/kg/recall` | `{targetType: "RESUME"|"JOB", skills: [string], limit?: int(默认10, 最大50)}`（skills 非空否则 422） | 图查询召回：先把入参技能做归一（可复用 build 的归一函数/规则 + 图内已存在 Skill 名匹配）；在图中查找 `targetType` 节点：共享相同技能（直接 score=1.0/共享数）+ 通过 `RELATED_TO` 一跳扩展技能（0.5 权重）；返回 `{expandedSkills: [string], matches: [{sourceType, sourceId, score: number(两位小数), sharedSkills: [string]}]}` 按 score DESC 取 limit |

- 提示词放 `app/prompts/kg.py`（v1）；`/api/ai/kg/build`、`/recall` 的 501 占位替换为真实实现；其余接口不回归；更新 `ai-service/README.md`。

## 5. 前端页面

### 5.1 h5-web
1. **收藏职位**：
   - `JobDetailView`（`/h5/jobs/:id`）：在「举报该职位」附近增加「收藏 / 已收藏」按钮（心形 star-o / star 图标 + 文案）；进入详情时默认未知态 → 点击收藏调 `POST /api/job/jobs/{id}/favorite`，再点取消调 `DELETE .../favorite`，成功切换态并 toast「已收藏/已取消收藏」；失败 toast ApiError.message（40002 等）。可在收藏接口之外不提供「是否已收藏」查询接口——按钮初态显示「收藏」，点击后成功后变「已收藏」即可（或用 `GET /api/job/favorites/mine?pageSize=100` 判断当前 job 是否已收藏，二选一自定，说明即可）。
   - 新增路由 `/h5/favorites` 页面：`GET /api/job/favorites/mine?page=&pageSize=10` 列表（复用 JobCard 或自绘卡片：标题/公司/城市/薪资/经验学历；status!=PUBLISHED 时置灰并标「已下线/已暂停」不可点或点击详情失败提示）；点击 → `/h5/jobs/:id`；加载更多、空态、错误重试；`/h5/me` 增加「我的收藏」入口 cell。
2. **多份简历 / 默认简历 / 可见性**：
   - `ResumeView`（`/h5/resume`）：顶部增加「我的简历」切换区：展示本人简历列表（`GET /api/resume/resumes/mine`），每份显示名称（如 `basic.name || '未命名简历'` + 「默认」标签），支持：切换编辑当前简历（更新本地 currentId）、「新建简历」（`POST /api/resume/resumes` 最小初始数据后切换）、「设为默认」（`POST /api/resume/resumes/{id}/default` → 刷新列表）、「删除」（确认弹窗 → `DELETE /api/resume/resumes/{id}`，若删的是当前则切到默认/第一份；仅一份时允许删除后回到空态）；
   - 可见性开关（`van-switch`）：标题「允许 HR 搜索到我的简历（推荐机会）」，值由当前简历 `visibility === 'OPEN_TO_RECOMMEND'` 驱动；切换调 `PUT /api/resume/resumes/{id}/visibility {visibility}`，成功 toast 并更新本地；失败回滚开关并 toast；
   - `ResumeUploadView` 回填、`ResumeDiagnosisView` 诊断保持作用于当前默认简历（或当前选中简历——与现有实现一致即可，不回归）。
3. api 层补充 `favoriteJob/unfavoriteJob/getMyFavorites`、`setDefaultResume/setResumeVisibility/deleteResume/createResume` 等函数与类型；`pnpm --filter h5-web build` 通过。

### 5.2 hr-web
1. **`/talent` 人才搜索页**（新增路由 + 侧边菜单「人才搜索」）：搜索栏：关键词（技能/经历/姓名）、城市、职位类别 + 搜索/重置；`GET /api/resume/talent/search?keyword=&city=&category=&page=&pageSize=10`（HR token）；结果卡片列表：姓名（脱敏）、期望城市/职位类别/薪资、工作类型、技能标签、最近一段经历（company/title/起止）、更新时间；空态（提示「暂无公开简历，候选人在简历中开启『允许 HR 搜索』后会出现在这里」）、加载、分页；失败 toast。

### 5.3 admin-web
1. **`/admin/logs` 操作日志页**（替换占位）：`el-tabs` 两个 Tab：
   - **Tab「操作日志」**：类型筛选（全部 / COMPANY_AUDIT 企业审核 / JOB_REVIEW 职位审核 / REPORT_HANDLE 举报处置 / USER_STATUS 用户管理）+ `GET /api/analytics/admin/audit-logs?type=&page=&pageSize=10`；表格列：时间、类型标签、操作人（actorId）、对象（targetType + targetId）、摘要 summary、详情 detail；分页。
   - **Tab「中枢任务」**：筛选：状态（全部/PENDING 待处理/RUNNING 执行中/DONE 已完成/FAILED 失败）、任务类型（全部/MATCH_EVALUATE 匹配评估/INTERVIEW_QUESTIONS 面试出题/INTERVIEW_EVALUATE 面试评估）、关键词（业务 ID）+ 刷新；`GET /api/hub/admin/tasks?status=&taskType=&keyword=&page=&pageSize=10`；表格列：ID、类型标签、业务 ID bizId、状态标签、重试次数、错误信息 errorMsg（超长省略 tooltip）、traceId、创建时间、更新时间；分页；空态。
2. 补齐 `api/logs.ts`（audit-logs + hub tasks）类型与函数；`utils/dict.ts` 增加 LOG_TYPE/TASK_TYPE/TASK_STATUS 映射；`pnpm --filter admin-web build` 通过。

## 6. 分工边界（文件归属）

| 代理 | 可改范围 |
| --- | --- |
| M4-OPS | `backend/zpy-user-service/**`、`backend/zpy-analytics-service/**`、`backend/zpy-hub-service/**` |
| M4-FAV | `backend/zpy-job-service/**` |
| M4-RES | `backend/zpy-resume-service/**` |
| M4-KG | `ai-service/**` |
| M4-FB | `frontend/apps/h5-web/**` |
| M4-FA | `frontend/apps/hr-web/**` |
| M4-FC | `frontend/apps/admin-web/**` |

- 都**不要 git add/commit**；不要改 docs/、其他模块；不新增错误码。
- 后端只构建自己模块：`$MVN -q -pl <modules> -DskipTests package` 与 `test`（别跑全量 reactor，多代理并行）。
- 并行端口避让（**不启 gateway、不启 Nacos**、直连服务端口验证）：M4-OPS 用 hub 8109 / user 8101 / analytics 8108；M4-FAV 用 job 8103 + user 18301；M4-RES 用 resume 8104 + user 18401；M4-KG 只起 uvicorn **18800**（Neo4j 7687）。验证后 `taskkill //PID <pid> //F` 清理并确认端口释放。
