# 智聘云图 · 错误码登记表（error-codes）

> 依据 [DEV_STANDARDS.md](DEV_STANDARDS.md) §4.2：错误码为 5 位整型，按段分配；新增/修改错误码必须先登记到本表再使用。
> 分段：0 成功 · 10xxx 通用/参数 · 20xxx 认证/鉴权 · 30xxx 企业/入驻/审核 · 40xxx 职位/投递/面试/Offer/状态机 · 50xxx AI/外部模型/语音 · 60xxx 文件/存储/限流/系统

| 错误码 | 常量名（建议） | 含义 | 适用场景 | 状态 |
| --- | --- | --- | --- | --- |
| 0 | SUCCESS | 成功 | 所有成功响应 | 启用 |
| 10001 | PARAM_MISSING | 必填参数缺失 | 请求参数校验 | 启用 |
| 10002 | PARAM_INVALID | 参数格式错误 | 请求参数校验 | 启用 |
| 20001 | UNAUTHENTICATED | 未登录或 Token 失效 | 所有需登录接口 | 启用 |
| 20003 | FORBIDDEN | 无权限访问 | 越权/角色不符 | 启用 |
| 20004 | INVALID_CREDENTIALS | 手机号或密码错误 | ACC-02 登录 / 修改密码时旧密码校验 | 启用 |
| 20005 | ACCOUNT_DISABLED | 账号已禁用 | ACC-02 登录 / 已登录接口状态校验 | 启用 |
| 20006 | PHONE_ALREADY_REGISTERED | 手机号已注册 | ACC-01 注册 | 启用 |
| 20008 | ACCOUNT_NOT_FOUND | 账号不存在，请检查手机号或邮箱 | 找回密码 / 发送验证码 | 启用（M8） |
| 20009 | VERIFICATION_CODE_INVALID | 验证码错误或已过期 | 注册 / 重置密码验证码校验 | 启用（M8） |
| 20010 | CODE_SEND_TOO_FREQUENT | 验证码发送过于频繁，请稍后再试 | 发送验证码冷却 60s | 启用（M8） |
| 30001 | COMPANY_NOT_VERIFIED | 企业未认证，不可发布职位 | HR-JOB-03 | 启用 |
| 30002 | COMPANY_AUDIT_PENDING | 企业认证审核中，不可重复提交 | HR-ENT-03 | 启用 |
| 40001 | APPLICATION_DUPLICATED | 您已投递过该职位 | JS-JOB-04 | 启用 |
| 40002 | JOB_OFFLINE | 职位已下线或已过期 | JS-JOB-03/04 | 启用 |
| 40003 | INVALID_STATE_TRANSITION | 非法状态流转 | 投递/邀约/Offer 状态机 | 启用 |
| 40004 | CONCURRENT_CONFLICT | 并发冲突，请重试 | 乐观锁 CAS 失败 | 启用 |
| 50001 | AI_TIMEOUT | 模型调用超时 | AI 服务 / 中枢 | 启用 |
| 50002 | ASR_FAILED | 语音识别失败，可改用文字作答 | AI-VOC-01 | 启用 |
| 50003 | AI_PROCESSING | 评分/报告生成中 | 匹配评估、面试评分 | 启用 |
| 50004 | TTS_FAILED | 语音合成失败，请稍后重试 | AI-VOC-02（HTTP 502/504） | 启用（D21） |
| 50005 | TTS_TEXT_REJECTED | 文本无法朗读（不可读或未通过内容审核） | AI-VOC-02（HTTP 422） | 启用（D21） |
| 60001 | FILE_TYPE_NOT_ALLOWED | 文件类型不支持 | 上传校验 | 启用 |
| 30003 | COMPANY_NOT_FOUND | 企业资料不存在 | company-service | 启用（M1） |
| 30004 | COMPANY_INFO_INCOMPLETE | 请完善企业资料与资质后再提交 | HR-ENT-03 | 启用（M1） |
| 30005 | COMPANY_AUDIT_STATE_INVALID | 当前认证状态不可执行该操作 | company-service | 启用（M1） |
| 40010 | JOB_NOT_FOUND | 职位不存在 | job-service | 启用（M1） |
| 40011 | JOB_STATE_INVALID | 当前职位状态不可执行该操作 | HR-JOB-03 / 审核 | 启用（M1） |
| 40012 | JOB_COMPANY_REQUIRED | 请先完成企业入驻与认证 | HR-JOB-03 | 启用（M1） |
| 40013 | AI_GENERATE_FAILED | 智能生成失败，请稍后重试 | HR-JOB-02 | 启用（M1） |
| 40014 | JOB_REVIEW_NOT_FOUND | 审核任务不存在 | ADM-CRC-01 | 启用（M1） |
| 40015 | JOB_SENSITIVE_BLOCKED | 职位内容包含高风险敏感词，请修改后重试 | job-service 提交发布（风控规则 blockOnHigh，M7） | 启用（M7） |
| 40016 | CHANNEL_NOT_FOUND | 分发渠道不存在 | job-service 渠道分发（M8） | 启用（M8） |
| 40030 | APPLICATION_NOT_FOUND | 投递记录不存在 | application-service | 启用（M1） |
| 41001 | RESUME_NOT_FOUND | 简历不存在 | resume-service | 启用（M1） |
| 41003 | AI_DIAGNOSE_FAILED | 简历诊断失败，请稍后重试 | JS-RES-03 | 启用（M1） |
| 41004 | RESUME_PARSE_FAILED | 简历解析失败，请检查文件内容 | JS-RES-02 | 启用（M1） |
| 60004 | FILE_UPLOAD_FAILED | 文件上传失败 | 对象存储 | 启用（M1） |
| 60005 | FILE_TOO_LARGE | 文件大小超出限制 | 上传校验（≤10MB） | 启用（M1） |
| 30010 | MEMBER_ALREADY_EXISTS | 该用户已是企业成员 | company-service | 启用（M5） |
| 30011 | MEMBER_NOT_FOUND | 企业成员不存在 | company-service | 启用（M5） |
| 30012 | MEMBER_USER_INVALID | 仅招聘端 HR 账号可加入企业 | company-service | 启用（M5） |
| 30013 | COMPANY_FROZEN | 企业已被冻结，暂不可发布职位 | company-service / job-service | 启用（M6） |
| 40040 | INVITE_NOT_FOUND | 面试邀约不存在 | application-service | 启用（M2） |
| 40041 | INVITE_STATE_INVALID | 当前邀约状态不可执行该操作 | application-service | 启用（M2） |
| 40042 | INVITE_EXPIRED | 面试邀约已过期 | application-service | 启用（M2） |
| 40043 | INTERVIEW_NOT_READY | 面试题目正在准备中，请稍后重试 | JS-INT-02 | 启用（M2） |
| 40044 | INTERVIEW_SESSION_STATE_INVALID | 面试不可作答（未开始/已完成/状态异常） | application-service | 启用（M2） |
| 40045 | OFFER_NOT_FOUND | Offer 不存在 | application-service | 启用（M2） |
| 40046 | OFFER_REQUIRES_INTERVIEW | 须完成 AI 面试并生成报告后方可发放 Offer | HR-DEC-02 / D9 | 启用（M2） |
| 40047 | OFFER_STATE_INVALID | 当前 Offer 状态不可执行该操作 | application-service | 启用（M2） |
| 40048 | OFFER_EXPIRED | Offer 已过期 | JS-OFF-02 | 启用（M2） |
| 40049 | CONVERSATION_NOT_FOUND | 会话不存在 | application-service | 启用（M2） |
| 40050 | REPORT_NOT_READY | 面试评估报告生成中，请稍后重试 | HR-INT-03 | 启用（M2） |
| 40051 | RECORDING_NOT_FOUND | 面试录音不存在 | application-service 录音回放（M8） | 启用（M8） |
| 21001 | USER_NOT_FOUND | 用户不存在 | user-service 管理端 | 启用（M3） |
| 21002 | ADMIN_ROLE_NOT_FOUND | 管理员角色不存在 | user-service 管理员与角色 | 启用（M7） |
| 21003 | ADMIN_ROLE_CODE_EXISTS | 角色编码已存在 | user-service 角色创建 | 启用（M7） |
| 21004 | ADMIN_ROLE_BUILTIN | 内置管理员角色不可修改或删除 | user-service 角色修改/删除 | 启用（M7） |
| 21005 | ADMIN_ROLE_IN_USE | 该角色下仍有管理员账号，不可删除 | user-service 角色删除 | 启用（M7） |
| 21006 | ADMIN_ACCOUNT_PROTECTED | 该管理员账号受保护，不可执行此操作 | 操作自身 / SUPER_ADMIN 账号保护 | 启用（M7） |
| 21007 | CONFIG_NOT_FOUND | 配置记录不存在 | 字典项 / 公告 / 敏感词不存在 | 启用（M7） |
| 21008 | MAIL_NOT_CONFIGURED | 邮件服务未配置，请联系管理员 | user-service 邮件通道（M8） | 启用（M8） |
| 21009 | SMS_NOT_CONFIGURED | 短信服务未配置，请联系管理员 | user-service 短信通道（M8） | 启用（M8） |
| 21010 | EMAIL_ALREADY_USED | 邮箱已被使用 | user-service 绑定/修改邮箱（M8） | 启用（M8） |
| 21011 | CODE_SEND_FAILED | 验证码发送失败，请稍后重试 | user-service 验证码发送（M8） | 启用（M8） |
| 40060 | REPORT_NOT_FOUND | 举报记录不存在 | job-service | 启用（M3） |
| 40061 | REPORT_STATE_INVALID | 该举报已处理 | job-service | 启用（M3） |
| 42001 | FAIR_NOT_FOUND | 招聘会不存在 | fair-service | 启用（M3） |
| 42002 | FAIR_STATE_INVALID | 当前招聘会状态不可执行该操作 | fair-service | 启用（M3） |
| 42003 | FAIR_PARTICIPATION_REQUIRED | 请先报名参展并通过审核 | fair-service | 启用（M3） |
| 42004 | FAIR_PARTICIPATION_EXISTS | 已报名该招聘会 | fair-service | 启用（M3） |
| 42005 | FAIR_PARTICIPATION_STATE_INVALID | 当前参展报名状态不可执行该操作 | fair-service | 启用（M3） |
| 42006 | FAIR_JOB_INVALID | 该职位不存在或不属于本企业 | fair-service | 启用（M3） |
| 42007 | FAIR_JOB_NOT_PUBLISHED | 仅可关联招聘中的职位 | fair-service | 启用（M3） |
| 60002 | RATE_LIMITED | 请求过于频繁，请稍后再试 | 网关限流 | 启用 |
| 60003 | SERVICE_UNAVAILABLE | 服务暂不可用 | 熔断/降级 | 启用 |
| 60999 | INTERNAL_ERROR | 系统繁忙，请稍后再试 | 未知异常兜底 | 启用 |

| 43001 | TALENT_TENANT_REQUIRED | 未关联企业组织，请先加入企业后再使用人才管理功能 | talent-service | 启用（GJ） |
| 43010 | TALENT_KB_STATE_INVALID | 当前知识包/规则版本状态不允许该操作（仅草稿可编辑） | talent-service 知识与规则 | 启用（GJ） |
| 43011 | TALENT_KB_PUBLISH_INVALID | 知识包发布校验未通过，请检查必填知识项、锚点等级与权重配置 | talent-service 知识发布 | 启用（GJ） |
| 43012 | TALENT_RULE_CONFIG_MISSING | 缺少已发布生效的规则配置，请先在规则配置页发布版本 | talent-service 规则 | 启用（GJ） |
| 43101 | TALENT_ITEM_CODE_DUPLICATE | 知识条目编码在该版本内重复 | talent-service 知识条目 | 启用（GJ） |
| 43102 | TALENT_KB_STRUCTURE_INVALID | 知识条目结构化字段不符合类型要求 | talent-service 知识条目 | 启用（GJ） |
| 43103 | TALENT_ROLE_SCOPE_INVALID | 业务角色与数据范围不匹配（如业务管理者必须指定管辖部门） | talent-service 成员权限 | 启用（GJ） |
| 43104 | TALENT_EMPLOYEE_BINDING_CONFLICT | 该员工档案已绑定其他登录账号 | talent-service 成员权限 | 启用（GJ） |
| 43105 | TALENT_LAST_ADMIN_PROTECTED | 不能停用或移除最后一位企业所有者的人力资源管理角色 | talent-service 成员权限 | 启用（GJ） |
| 44001 | COACH_SCENARIO_DISABLED | 对练情境或候选人模板不存在或已停用 | talent-service 识人对练 | 启用（GJ） |
| 44002 | COACH_SESSION_NOT_FOUND | 对练会话不存在 | talent-service 识人对练 | 启用（GJ） |
| 44003 | COACH_SESSION_STATE_INVALID | 当前对练状态不允许该操作 | talent-service 识人对练 | 启用（GJ） |
| 44004 | COACH_TURN_CONFLICT | 本轮对练已被并发更新，请刷新后重试 | talent-service 识人对练 | 启用（GJ） |
| 44005 | COACH_CANDIDATE_REPLY_FAILED | AI 候选人本轮应答未通过校验或服务暂不可用，请重试发送本轮 | talent-service 识人对练 | 启用（GJ） |
| 44006 | COACH_TURNS_INSUFFICIENT | 至少需要完成 2 轮有效问答后才能生成训练反馈报告 | talent-service 识人对练 | 启用（GJ） |
| 44007 | COACH_AUDIO_INVALID | 对练录音标识不合法或不属于本场会话 | talent-service 录音回放 | 启用（GJ） |
| 44008 | COACH_REPORT_NOT_READY | 对练反馈报告尚未生成完成 | talent-service 对练报告 | 启用（GJ） |
| 45001 | INV_BATCH_NOT_FOUND | 盘点批次不存在 | talent-service 人才盘点 | 启用（GJ） |
| 45002 | INV_SAMPLE_PACKAGE_UNKNOWN | 指定的受控测试包编码不存在或不在白名单内 | talent-service 盘点导入 | 启用（GJ） |
| 45005 | INV_IMPORT_EMPTY_OR_UNPARSEABLE | 导入文件未解析到有效数据行，请核对模板与表头 | talent-service 盘点导入 | 启用（GJ） |
| 45006 | INV_IMPORT_ROW_LIMIT_EXCEEDED | 单表数据行数超过上限（20000 行），请拆分后再导入 | talent-service 盘点导入 | 启用（GJ） |
| 45010 | INV_BATCH_LOCKED | 当前盘点批次处于待审批、已审批或已归档锁定状态，不能修改数据 | talent-service 盘点状态机 | 启用（GJ） |
| 45011 | INV_FILE_PARSE_FAILED | 盘点文件解析失败，请检查文件是否损坏或为支持的模板格式 | talent-service 盘点导入 | 启用（GJ） |
| 45012 | INV_SCOPE_ROW_FORBIDDEN | 文件中包含超出您管辖部门范围的数据行，已整批拒绝导入 | talent-service 盘点权限 | 启用（GJ） |
| 45020 | INV_SUBMIT_PRECONDITION_FAILED | 存在未处理的阻断问题或未说明的异常提示，暂不能提交审批 | talent-service 盘点提交 | 启用（GJ） |
| 45021 | INV_CALIBRATION_REASON_REQUIRED | 调整评价或保存校准项须填写校准分类、理由与依据说明（或当前未产生调整） | talent-service 盘点校准 | 启用（GJ） |
| 45022 | INV_SELF_APPROVAL_FORBIDDEN | 职责分离要求：不能审批或驳回本人提交的盘点批次 | talent-service 盘点审批 | 启用（GJ） |
| 45023 | INV_BLOCKER_ACK_FORBIDDEN | 阻断级问题不能通过填写说明跳过，请修正源数据后重新导入 | talent-service 盘点异常 | 启用（GJ） |
| 45024 | INV_REJECT_REASON_REQUIRED | 驳回盘点批次必须填写驳回原因（至少 5 个字） | talent-service 盘点审批 | 启用（GJ） |
| 45025 | INV_APPROVAL_SNAPSHOT_MISMATCH | 批次内容或版本在提交后发生变化，请刷新核对后再审批 | talent-service 盘点审批 | 启用（GJ） |
| 46001 | DEV_PLAN_NOT_FOUND | 发展建议记录不存在 | talent-service 员工发展 | 启用（GJ） |
| 46002 | DEV_WISH_INVALID | 发展意愿内容不完整或有效期不合法 | talent-service 发展意愿 | 启用（GJ） |
| 46003 | DEV_WISH_FORBIDDEN | 只能操作本人的发展意愿 | talent-service 发展意愿 | 启用（GJ） |
| 46004 | DEV_PLAN_STATE_INVALID | 当前发展建议状态不允许编辑或确认 | talent-service 发展计划状态机 | 启用（GJ） |
| 46005 | DEV_PLAN_NOT_SHARED | 该发展建议尚未由管理者确认共享，暂不可查看或反馈 | talent-service 发展计划权限 | 启用（GJ） |
| 46006 | DEV_PLAN_DRAFT_EMPTY | 发展建议为空时不能确认定稿，请至少保留一条建议或填写讨论纪要 | talent-service 发展计划确认 | 启用（GJ） |

**AI 服务错误 code 与 50xxx 映射**

| AI 服务 code | 对应整型码 | 说明 |
| --- | --- | --- |
| `AI_TIMEOUT` | 50001 | LLM / 外部工具超时 |
| `ASR_FAILED` | 50002 | ASR 调用失败/转写失败 |
| `AI_PROCESSING` | 50003 | 异步任务尚未完成 |
| `TTS_FAILED` | 50004 | TTS 调用失败 / 超时 / 响应非法或截断（HTTP 502/504；H5 提示语音播报暂不可用，不影响作答） |
| `TTS_TEXT_REJECTED` | 50005 | 文本不可读或未通过内容审核（HTTP 422） |
| `EMBEDDING_NOT_CONFIGURED` | —（HTTP 503，部署配置问题） | 本地向量模型未安装（AI-MTC-01/03，M8） |
| `MILVUS_UNAVAILABLE` | —（HTTP 503，下游不可用） | 向量检索服务暂不可用（Milvus 连接 / 查询失败，AI-MTC-01/03，M8） |
| `FORBIDDEN` | —（HTTP 403） | 向量写/召回及人才域内部 AI 接口缺少有效 `X-Internal-Token`（AI-MTC-01/03、AI-CCH/AI-KNB/AI-INV/AI-DVP） |
| `AI_CANDIDATE_GUARD_REJECTED` | 44005（Java 映射） | AI 候选人应答未通过事实边界或数字白名单守卫（HTTP 422） |
| `NOT_IMPLEMENTED` | 50099 | 骨架占位（仅开发期返回 HTTP 501；M8 后 AI 服务已无 501 占位） |
