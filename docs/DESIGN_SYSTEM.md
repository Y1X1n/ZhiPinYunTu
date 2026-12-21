# 智聘云图 · 前端设计系统（DESIGN_SYSTEM）

> 依据 unslop 流程制定：先定方向，再按「间距 → 颜色 → 图标 → 文案 → 字体 → 布局 → 细节 → 视觉 → 动效」逐层执行。
> 共享主题实现：`frontend/packages/shared/src/theme.css`（已接入三端 `main.ts`，**只读，不要修改**）。

## 方向（五句话）

- **Product**：智聘云图——AI 驱动的智能招聘平台：HR 在桌面端发布职位、看匹配评分与 AI 面试报告；求职者在手机上完善简历、投递、参加 AI 面试；运营在管理端审核与看全盘数据。
- **Character**：克制、精密、带一点档案纸的温润。
- **World**：云图与坐标纸——等高线海图、档案信笺、墨蓝墨水、等宽刻度。
- **Moments**（每个界面只有一两处可以「浓」的地方）：
  1. **登录页**（PC 左品牌区 / H5 顶部）：等高线纹理 `.zpy-contour` + 宋体品牌字 + 一句定位陈述；
  2. **数据看板**：定制图表——墨蓝主系列 + 中性梯队 + 等宽刻度数字；
  3. **候选人匹配评分**：墨蓝环形分数仪（SVG ring gauge）+ 五维细条。
- **Signature**：**云图坐标环**（`.zpy-mark`，三道等高线 + 十字坐标）+ 等宽数字（`.zpy-num`）+ 宋体标题（`.zpy-display`）。只出现在品牌、页面大标题、关键数字与空状态标记处，**不要铺满导航和按钮**。

## 审计发现（现状问题，改造时逐项消除）

1. 默认 Element Plus / Vant 蓝模板脸，无品牌感；空状态是默认灰色插画。
2. 侧栏纯文字无分组、无层级；顶栏残留 `M1`/`M0 骨架` 调试徽标与测试昵称（`M3HR`）。
3. 看板是等宽白卡网格 + 默认蓝色柱状；状态分布把英文枚举（`SUBMITTED` 等）大刺刺展示。
4. 卡片白 + 灰底无层次，标题、正文、数字同一字重；数字未等宽对齐。
5. H5 是默认 Vant 样式，页面标题重复（导航栏「我的简历」+ 卡片「我的简历」），按钮/开关默认蓝。
6. 大量默认圆角、默认阴影、空态留白过大，节奏不统一。

## 设计令牌（来自 theme.css，禁止另起炉灶）

| 令牌 | 值 | 用途 |
| --- | --- | --- |
| `--zpy-paper` | `#f5f2eb` | 页面底色（暖纸） |
| `--zpy-surface` / `-2` / `-3` | `#fff` / `#fbfaf6` / `#f1eee6` | 卡片 / 次级面 / 凹陷底 |
| `--zpy-ink` / `-2` / `-3` | `#1d2129` / `#5a6068` / `#8e9299` | 三级文字角色（仅此三级） |
| `--zpy-line` / `-strong` | `rgba(29,33,41,.08)` / `.14` | 发丝线（默认边框，**替代阴影表达层次**） |
| `--zpy-accent` / `-strong` / `-soft` | `#2946c4` / `#1e369c` / `#eaedfa` | 唯一强调色：主按钮、选中、关键数字、图表主系列 |
| `--zpy-success` / `--zpy-warning` / `--zpy-danger`（+ `-soft`） | `#2e7d5b` / `#b5761b` / `#b43c36` | 只表达语义（标签/状态），低饱和 |
| 圆角 | 控件 8 / 卡片 14 / 面板 18 / 小标签 6 | 嵌套圆角 = 外圆角 − 间距 |
| 阴影 | `--zpy-shadow-xs/sm/md` | 中性小阴影，仅浮层/强调卡；**禁止彩色阴影/发光** |
| 字体 | `--zpy-font`（界面）/ `--zpy-font-display`（宋体品牌与大标题）/ `--zpy-font-mono`（数字与坐标刻度） | 字重 400/500，600 仅少量强调；**禁止 700+、斜体、渐变字** |
| 间距 | 4px 栅格；卡片内边距 20–24；页边 24–32；同列同高同间距 | 消除 odd 值 |
| 动效 | `--zpy-ease` / 120–200ms；只过渡 color/background/border/opacity/transform | 无循环动画、无 hover 放大、无 `transition-all` |

## 通用规则（三端一致）

- **安静 chrome**：导航、按钮、标签用中性色 + 单一墨蓝强调；只有 Moments 处可以浓。
- **标题体系**：PC 页面标题 = 宋体 `.zpy-display` 20–22px + 一行 13px muted 说明（`.zpy-eyebrow`）；卡片/分区标题 = 15–16px / 500 无衬线；正文 13–14px。H5 卡片标题 15–16px / 600（不超过）。
- **数字**：一律 `.zpy-num`（等宽 + tabular-nums），同一屏同一格式；KPI 卡 = 小标签（muted 13px）+ 大数字（28–32px，500）+ 一行说明（muted 12–13px），**不加迷你图/图标装饰**。
- **表格**：表头次级文字 13px/500，行高一致，发丝线分隔；状态用低饱和软色标签（中文为主，不再并排展示英文枚举代码）。
- **空状态**：不再用 `el-empty` 默认插画 / Vant 默认空态图；统一自绘：`.zpy-mark` 墨蓝淡印（36–48px，opacity ~0.35）+ 一句具体说明 + 可选一个主按钮。
- **图标**：能不用就不用；面板内不堆 emoji（现有 emoji 一律清除）。必须用时用同一套 1.5 线宽线框（内联 SVG / Vant 图标统一）。
- **文案**：短标签、无感叹号、无「欢迎回来」式问候、无夸大词；移除所有 `M0 骨架 / M1 / M3HR` 等调试痕迹（测试昵称保留用户真实昵称，无昵称回退手机号）。
- **动效**：仅一次轻量入场（透明度 + 4–8px 上移 200ms，可对主内容列做，不做逐卡飞入）；hover 仅颜色/表面/1px 层次变化。
- **禁止**：渐变背景/渐变字/彩色光晕/玻璃拟态/大圆角药丸刷屏；不要重命名产品（始终「智聘云图」）。

## 各端改造清单

### hr-web（招聘端 PC）
1. `layouts/MainLayout.vue`：侧栏改 **232px**，顶部品牌区 = `.zpy-mark` 坐标环 + 宋体「智聘云图」+ `招聘端` 小字；菜单按组排列（不放图标堆砌，纯文字即可，组标签用 `.zpy-eyebrow`）：
   - 「概览」：工作台、招聘数据；
   - 「招聘」：职位管理、候选人、人才搜索、面试管理、Offer 管理、消息沟通；
   - 「企业」：企业认证、企业主页、企业成员、招聘会；
   - 底部：账号设置（可固定底部）。
   选中态：墨蓝 2px 左标 + `--zpy-accent-soft` 表面 + 墨蓝文字；hover：`--zpy-surface-2`。顶栏：左侧宋体/常规页面标题（route.meta.title），右侧真实用户（昵称 + 角色小字），去掉 `M1` 之类的调试徽标。
2. `views/LoginView.vue`：**左右分屏**（≥1024px）：左侧品牌区（纸底 + `.zpy-contour` 等高线纹理 + `.zpy-mark` 环 + 宋体大标题「智聘云图」+ 一句定位「AI 驱动的智能招聘平台」+ 三行安静的能力说明：AI 职位画像 / 匹配评分与推荐 / AI 面试与评估报告）；右侧表单卡片（保留原有登录/注册切换、校验、接口调用逻辑不变）。窄屏时品牌区收为顶部一条。
3. `views/DashboardView.vue`、`views/AnalyticsView.vue`：按通用规则重排——页面头（宋体标题+说明+刷新/AI 按钮）；**KPI 行**用不等宽栅格（如 2 大 + 3 小 或 4 列紧凑），大数字 `.zpy-num`；**投递状态分布** = 排行列表 + 细条（中性梯队 `--zpy-surface-3` 轨道、主状态用墨蓝/语义软色，去掉英文枚举代码）；**近 7 天趋势** = 精修 CSS/SVG 折线或柱（墨蓝单系列 + 极淡基线网格 + 等宽刻度）；转化率做成两个「数字 + 说明」块而非大灰盒。保持原有全部数据字段与接口调用与 AI 分析按钮功能。
4. `views/CandidateDetailView.vue`：匹配评分区改为 **环形分数仪**（SVG circle，墨蓝描边、中性轨道、中心大数字 `.zpy-num`）+ 五维细条（技能/经验/学历/薪资/城市 标签+值+条）；分区卡片统一（标题 15px/500 + 发丝线），时间线改为点线样式；其余卡片沿用统一 `.zpy-card` 表面。保留所有功能（沟通/邀约/撤回/发 Offer/不合适/报告入口）。
5. 全站列表/表单页（JobList、JobEdit、CandidateList、TalentSearch、Members、Fairs、Interviews、InterviewReport、Offers、Messages、Onboarding、Settings、Company）：套用统一**页面头**（宋体标题 + 说明 + 右侧操作）、卡片/筛选条/表格/空态（自绘 `.zpy-mark` 空态组件 `components/ZpyEmpty.vue`）与间距；去掉默认 `el-empty` 插画；按钮/标签颜色跟随主题。
6. 建议新建可复用小组件：`components/ZpyEmpty.vue`、`components/ScoreRing.vue`（或直接内联 SVG）。

### admin-web（管理端 PC）
1. `layouts/MainLayout.vue`：同 hr-web 语言；品牌区「智聘云图 · 管理端」；菜单分组：「总览」数据总览、数据报表；「审核与风控」认证审核、内容风控、举报处理、招聘会管理；「用户与系统」用户管理、管理员与角色、操作日志、系统配置；右上真实管理员昵称（去掉 `M0 骨架` 等调试徽标）。
2. `views/LoginView.vue`：同 hr-web 分屏方向（品牌区文案偏运营：「平台审核、内容风控与运营数据」；保持登录逻辑不变）。
3. `views/DashboardView.vue`、`views/AnalyticsView.vue`、`components/StatCard.vue`：统一 KPI/图表规范（不等宽栅格、`.zpy-num` 大数字、状态分布排行条、趋势图墨蓝/中性双系列且主次分明、去掉英文枚举代码如 `SUBMITTED` 与装饰性左色条）。
4. 其余页面（CompanyAuditList/Detail、ContentReviewView、ReportsView、UsersView、FairsView、LogsView）：统一页面头、筛选条、表格、软色状态标签、自绘空态（`components/ZpyEmpty.vue`）；保留所有交互与接口。
5. 角色/状态标签统一低饱和软色（success/warning/danger/info soft + 对应墨色文字）。

### h5-web（应聘端 H5）
1. `layouts/H5Layout.vue` + 全局 `.page-shell` 节奏：纸底 `--zpy-paper`；tabbar 安静（白底 + 发丝线上边 + 墨蓝选中）；内容卡片 14px 圆角、20px 内边距（新的紧凑页 16px）、发丝线；**修复标题重复**（nav bar 有标题时页面内不再重复大标题，或页面内标题改为宋体眉标）。
2. `views/LoginView.vue`：顶部品牌 hero（`.zpy-contour` 纹理 + `.zpy-mark` 环 + 宋体「智聘云图」+ 一句定位），下方卡片表单；登录/注册切换与校验逻辑不变。
3. `views/HomeView.vue`：头部改品牌语句（宋体或 22px/600 问候式标题去掉，改为「发现更适合你的工作机会」保留但排版精修）；搜索框做成安静胶囊（白底发丝线，不用灰块）；招聘会入口改墨蓝描边卡（`.zpy-contour` 小纹理可作 Moment）；「为你推荐」标题行 + 策略标签（墨蓝 soft tag）；职位卡片统一重排。
4. `components/JobCard.vue`：标题 16/600、薪资 `.zpy-num` 墨蓝或深墨（右对齐）、公司与城市 muted、标签用描边细 tag（中性底），hover/active 表面变化；避免默认蓝大块。
5. 简历（ResumeView / ResumeUploadView / ResumeDiagnosisView）：顶部「我的简历 共 N 份」一行 + 成员式 chips（选中 = 墨蓝 soft 底 + 墨蓝字；默认标签小徽标）；操作按钮改为文字/描边按钮（新建/删除不要大号药丸双描边）；可见性开关行（白卡 + 说明）；分区标题 16/600；保存按钮底部固定白底 + 墨蓝实心（保留逻辑）。诊断页结果分卡片（完整度用环形或大数字 + 建议列表）。
6. 其余页（Jobs/JobDetail、Applications/Detail 时间线改点线、Interviews/InterviewSession 面试房间、Offer/Offers、Chat/Messages 聊天气泡、Assistant 助手、Fairs/FairDetail、Me）：套统一令牌与卡片规范；面试房间突出题目卡（进度细条 + 维度小标签 + 大号题目 + 安静输入区）；聊天气泡自己的消息用墨蓝 soft 底深墨字，对方白底发丝线；Assistant 快捷问题 chips 精修；消息/空态用自绘 `.zpy-mark` 空态（新建 `components/ZpyEmpty.vue` 或在公共样式里做 `.h5-empty`）。
7. 移除默认 Vant 灰色块感；所有原生 emoji 清除（若有）；保留全部已有功能与接口调用。

## 验收
- `cd frontend && pnpm --filter <app> build` 必须通过（vue-tsc strict）。
- 不启动 dev server、不打开浏览器（主会话会统一用 Headless Chrome 截图验收）。
- 不改 `packages/shared/**`（theme.css 已就绪）、不改其他 app、不改 backend。
