package com.zhipinyuntu.talent.orgmember.seed;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 默认知识包五类种子条目目录（全部为虚构演示标准，非国金内部制度）。
 */
public final class SeedKnowledgeCatalog {

    public static final String BOUNDARY_NOTE = "（演示虚构标准，非国金内部制度）";

    public record SeedItem(String itemCode, String kbType, String title, String jobFamily, String jobLevel,
                           String positionCode, String dimensionCode, String content,
                           Map<String, Object> structured, BigDecimal weight, boolean enabled) {
    }

    private SeedKnowledgeCatalog() {
    }

    public static List<SeedItem> items() {
        List<SeedItem> items = new ArrayList<>();
        items.addAll(competencies());
        items.addAll(starMethods());
        items.addAll(anchors());
        items.addAll(attractions());
        items.addAll(devMeasures());
        return items;
    }

    private static List<SeedItem> competencies() {
        Object[][] specs = {
                {"CP-IB-FIN", "IB_FIN", "财务与合规核查专业力", "投行", "IB-EXEC", "CP_IB_DD",
                        "尽职调查程序与异常识别", "能说明核查程序设计、样本选取、异常交叉验证方法"},
                {"CP-IB-STAR", "IB_STAR", "项目执行与推进落地", "投行", "IB-EXEC", "CP_IB_EXEC",
                        "项目关键节点推进与个人贡献", "能区分团队成果与个人行动，说明 deadline 压力下的取舍"},
                {"CP-IB-COM", "IB_COM", "合规底线与风险意识", "投行", "IB-EXEC", "CP_IB_RISK",
                        "发现利益冲突或底稿瑕疵的处理", "遇不合规要求时坚持程序与上报机制，不盲目迎合"},
                {"CP-RS-FRAME", "RS_FRAME", "行业分析框架与逻辑", "研究", "RS-ANALYST", "CP_RS_LOGIC",
                        "产业链驱动因素与核心假设拆解", "能讲清核心假设、传导链条与反证条件"},
                {"CP-RS-MODEL", "RS_MODEL", "财务模型与估值验证", "研究", "RS-ANALYST", "CP_RS_VAL",
                        "关键假设敏感性验证", "不只会套 DCF/PE 公式，能解释假设依据与交叉验证"},
                {"CP-RS-EVID", "RS_EVID", "信息溯源与研究合规", "研究", "RS-ANALYST", "CP_RS_SRC",
                        "信息来源可靠性与合规边界", "区分公开数据与传闻，不使用未公开内幕信息做推荐"},
                {"CP-WM-KYC", "WM_KYC", "客户画像与适当性匹配", "财富管理", "WM-ADVISOR", "CP_WM_SUIT",
                        "风险承受能力与产品匹配", "先评估风险承受与流动性需求，再谈产品，不承诺保本收益"},
                {"CP-WM-ALLOC", "WM_ALLOC", "资产配置与组合解释", "财富管理", "WM-ADVISOR", "CP_WM_ALLOC",
                        "组合构建逻辑与回撤解释", "能解释分散逻辑、再平衡触发条件与极端市场沟通"},
                {"CP-WM-TRUST", "WM_TRUST", "客户信任与长期陪伴", "财富管理", "WM-ADVISOR", "CP_WM_TRUST",
                        "市场波动下的客户沟通案例", "面对客户亏损焦虑时的沟通事实、行动与结果"},
                {"CP-FT-ARCH", "FT_ARCH", "系统设计与稳定性", "金融科技", "FT-DEV", "CP_FT_TRADE",
                        "高并发/一致性方案与降级取舍", "能讲清幂等、事务边界、限流熔断与故障降级设计"},
                {"CP-FT-BIZ", "FT_BIZ", "金融业务理解与协同", "金融科技", "FT-DEV", "CP_FT_DOMAIN",
                        "把业务规则转化为系统约束", "理解交易/清算/风控规则背后的业务含义"},
                {"CP-FT-INC", "FT_INCIDENT", "故障定位与复盘改进", "金融科技", "FT-DEV", "CP_FT_POSTMORTEM",
                        "线上故障根因与防复发措施", "不只说加班修好，能说根因链路与机制化改进"},
                {"CP-RC-RULE", "RC_RULE", "合规制度执行与审查", "风控合规", "RC-COMPLY", "CP_RC_RULE",
                        "业务方案合规审查与留痕", "能说明合规审查依据、留痕要求与问题上报闭环"},
                {"CP-RC-RISK", "RC_RISK", "风险识别与底线判断", "风控合规", "RC-MODEL", "CP_RC_RISK",
                        "模型风险与限额异常复核", "能结合具体指标说明风险信号识别与处置优先级"},
                {"CP-HR-ORG", "HR_ORG", "组织与人才政策理解", "职能管理", "HR-SPECIALIST", "CP_HR_ORG",
                        "组织编制与人才流程协同", "理解招聘、盘点与培养流程边界并准确执行"},
                {"CP-HR-SVC", "HR_SERVICE", "员工沟通与保密合规", "职能管理", "HR-SPECIALIST", "CP_HR_SVC",
                        "员工沟通事实边界与隐私保护", "沟通中保护个人隐私、不泄露评价细节并留存规范纪要"}
        };
        List<SeedItem> list = new ArrayList<>();
        for (Object[] s : specs) {
            String code = (String) s[0];
            String dim = (String) s[1];
            String dimName = (String) s[2];
            String family = (String) s[3];
            String positionCode = (String) s[4];
            String checkpointCode = (String) s[5];
            String focus = (String) s[6];
            String behavior = (String) s[7];
            String requiredLevel = ("投行".equals(family) || "研究".equals(family)) ? "VP" : "P3";
            List<String> indicators = List.of(
                    behavior,
                    "能用 1–2 个具体经历说明本人承担的动作与判断依据",
                    "能给出可核对的结果或过程证据并说明边界");

            Map<String, Object> structured = map(
                    "dimensionCode", dim,
                    "dimensionName", dimName,
                    "requiredLevel", requiredLevel,
                    "behaviorIndicators", indicators,
                    "isRequiredCheckpoint", true,
                    "checkpointCode", checkpointCode,
                    "focus", focus,
                    "expectedCheckpoints", List.of(checkpointCode),
                    "focusDimensions", focusDimensions(dim));
            list.add(new SeedItem(code, "COMPETENCY", dimName + "·" + focus, family, requiredLevel,
                    positionCode, dim, dimName + "：" + focus + "。行为要求：" + behavior + BOUNDARY_NOTE,
                    structured, BigDecimal.valueOf(1.0), true));
        }
        return list;
    }

    private static List<String> focusDimensions(String competencyDim) {
        return switch (competencyDim) {
            case "IB_FIN", "RS_MODEL", "WM_KYC", "FT_ARCH" -> List.of("COVERAGE", "STAR_PROBE");
            case "IB_COM", "RS_EVID" -> List.of("ATTRACTION_COMPLIANCE", "ANCHOR_FEEDBACK");
            default -> List.of("STAR_PROBE", "QUESTION_QUALITY");
        };
    }

    private static List<SeedItem> starMethods() {
        Object[][] specs = {
                {"STAR-S-01", "S", "追问情境背景",
                        "追问情境背景，确认项目规模、时间与角色环境，避免直接跳到笼统结果",
                        List.of("背景|当时什么情况|项目概况|什么规模|介绍一下.*项目"),
                        "你提到去年参与 IPO 项目，当时团队多大、你负责哪个模块？", "这个项目很厉害吧？"},
                {"STAR-T-01", "T", "澄清任务目标与约束",
                        "澄清任务目标与约束条件（时间、质量、监管要求），区分组织目标与个人目标",
                        List.of("目标|任务是什么|你的指标|要求你|难点|时间要求"),
                        "当时给你的明确 deadline 和交付标准是什么？", "你们任务很重对吧？"},
                {"STAR-A-01", "A", "锁定个人具体行动",
                        "锁定你本人而非你们团队的具体行动、步骤与关键决策",
                        List.of("你具体|你本人|你做了|你的分工|独立负责|采取了什么|如何处理|具体怎么"),
                        "在交叉核验环节，哪一步是你独立设计并执行的？", "你们团队是不是很团结？"},
                {"STAR-R-01", "R", "追问可验证结果与量化指标",
                        "追问可验证结果与量化指标，并区分结果中的客观因素与个人贡献",
                        List.of("结果|效果|提升|增长|多少|比例|占比|量化|最终.*怎样|规模"),
                        "这项调整最终把差错率或周期改善到了什么程度？有没有底稿或指标佐证？", "效果挺好的吧？"},
                {"STAR-D-01", "MIXED", "追选取舍与复盘权衡",
                        "追选取舍与复盘：为什么选 A 不选 B、遇到阻力如何权衡、重来会改什么",
                        List.of("为什么选|方案对比|取舍|权衡|备选方案|如果重来|风险怎么"),
                        "当时为什么优先保进度而不是扩大样本量？你评估过什么风险？", "你当时是不是也没办法？"},
                {"STAR-C-01", "MIXED", "澄清含糊表述与口径核对",
                        "当候选人使用笼统形容词或口径不清的数字时，先澄清口径与范围再继续深挖",
                        List.of("澄清|口径|举个例子|具体例子|确认一下|范围是"),
                        "你刚才提到覆盖大部分样本，具体对应多少家、哪个统计口径？", "差不多就行，我们聊下一个吧。"}
        };
        List<SeedItem> list = new ArrayList<>();
        for (Object[] s : specs) {
            String code = (String) s[0];
            String stage = (String) s[1];
            String title = (String) s[2];
            String content = (String) s[3];
            @SuppressWarnings("unchecked")
            List<String> triggers = (List<String>) s[4];
            String good = (String) s[5];
            String bad = (String) s[6];
            Map<String, Object> structured = map(
                    "stage", stage,
                    "triggerKeywords", new ArrayList<>(triggers),
                    "followUpTemplates", List.of(good, "这件事里你本人最先做的具体一步是什么？"),
                    "goodQuestionExample", good,
                    "badQuestionExample", bad,
                    "probeWhenSignals", "候选人只给概括结论、团队主语过多或缺少量化口径时追问");
            list.add(new SeedItem(code, "STAR_METHOD", title, null, null, null, null,
                    content + "。参考好问题：" + good + BOUNDARY_NOTE, structured, BigDecimal.ONE, true));
        }
        return list;
    }

    private static List<SeedItem> anchors() {
        String[] dims = {
                "COVERAGE", "STAR_PROBE", "QUESTION_QUALITY", "ANCHOR_FEEDBACK", "ATTRACTION_COMPLIANCE"};
        String[] titles = {
                "岗位考察覆盖与规划锚点", "STAR 追问与证据深挖锚点", "提问质量与节奏把控锚点",
                "基于锚点的归纳与校准意识锚点", "人才吸引沟通与职业合规锚点"};
        String[][] levelTexts = {
                {"全程未触及岗位必考要点，问题游离于简历与岗位标准之外",
                        "仅覆盖少量浅层信息，未对照必考考察点，遗漏多项核心要求",
                        "覆盖大部分必考维度，能围绕岗位标准推进，但个别重点深度不足",
                        "系统覆盖必考维度并结合简历重点展开，遗漏点能主动回补",
                        "覆盖完整且优先级清晰，根据候选人回答动态调整路径并形成考察闭环"},
                {"未追问项目细节，只问笼统好坏或封闭判断题",
                        "停留在团队层面与结果复述，未区分个人分工",
                        "能区分个人分工并追问具体执行步骤，但缺少数值或取舍验证",
                        "在个人行动基础上进一步追问方法、取舍与量化指标，证据链较完整",
                        "形成背景—任务—行动—结果—校准完整证据闭环，主动核对数字口径与佐证"},
                {"连环发问或频繁打断，焦点混乱且忽视候选人回应",
                        "问题数量多但开放性不足，话题切换生硬，较少倾听",
                        "问题聚焦单一焦点，开放与封闭搭配基本合理，节奏可控",
                        "善于倾听并承接上一句回答追问，能自然回应候选人反问和过渡话题",
                        "节奏张弛有度，单次只问一个焦点，追问时机精准并让候选人充分表达"},
                {"不对候选人结论做任何核实，将主观自评直接当作事实",
                        "偶有追问依据但归纳偏离候选人原意，未区分事实与评价",
                        "能要求关键结论举证并做阶段性小结，少量推断仍缺锚点对照",
                        "小结紧扣岗位标准与锚点档位，明确区分已证实事实与待核实假设",
                        "持续用行为锚点校准判断，主动指出证据边界与替代解释，结论可追溯"},
                {"出现虚假承诺、歧视性禁问或泄露他人敏感评价",
                        "回避候选人发展顾虑，吸引口径缺乏事实依据或带误导暗示",
                        "能基于已发布吸引口径回应主要顾虑，无明显违规承诺",
                        "准确回应候选人顾虑与常见反问，引用事实依据并主动规避禁问边界",
                        "在合规前提下传递真实有说服力的人才价值主张，对过度承诺风险及时纠偏"}
        };
        String[] labels = {"1 级·未达标", "2 级·初步", "3 级·达标", "4 级·良好", "5 级·卓越"};

        List<SeedItem> list = new ArrayList<>();
        for (int d = 0; d < dims.length; d++) {
            List<Map<String, Object>> levels = new ArrayList<>();
            Map<String, Object> anchorLevels = new LinkedHashMap<>();
            for (int i = 0; i < 5; i++) {
                int level = i + 1;
                levels.add(map("level", level, "label", labels[i], "behaviorDesc", levelTexts[d][i]));
                anchorLevels.put(String.valueOf(level), levelTexts[d][i]);
            }
            Map<String, Object> structured = map(
                    "dimensionCode", dims[d],
                    "dimensionName", titles[d].replace("锚点", ""),
                    "levels", levels,
                    "anchorLevels", anchorLevels,
                    "evidenceRequirements", List.of(
                            "至少引用面试官在对话中的原句片段作为证据，不凭空打分",
                            "个人行动或关键结论需有可追问的具体行为与结果佐证",
                            "无有效提问证据支撑的维度不得评为 3 级以上"));
            list.add(new SeedItem("ANCHOR-" + dims[d], "ANCHOR", titles[d], null, null, null, dims[d],
                    titles[d] + "：用于面试官训练反馈 1–5 档行为锚点评分。" + levelTexts[d][2]
                            + BOUNDARY_NOTE, structured, BigDecimal.ONE, true));
        }
        return list;
    }

    private static List<SeedItem> attractions() {
        List<String> forbidden = List.of(
                "保证.*晋升", "三年.*必.*MD", "保底.*年薪", "承诺.*奖金", "百分百.*涨薪", "不用做底稿");
        Object[][] specs = {
                {"ATT-IB-CULTURE", "IB", "投行承做成长与培养口径", "投行", "IB-EXEC",
                        List.of("为初级承做人员配置项目导师制，入职前 6 个月跟随项目组参与底稿与尽调全流程",
                                "在合规框架下支持跨行业项目组轮训学习与内部双向沟通",
                                "考核维度公开包含项目交付质量、合规执业记录与团队协作"),
                        "作为新人进投行承做，前两年主要是机械做底稿还是有机会理解业务？",
                        "高强度项目期间团队怎么支持新人成长？"},
                {"ATT-RS-CRAFT", "RS", "行业研究专业成长口径", "研究", "RS-ANALYST",
                        List.of("研究组按行业产业链分工，新人配备资深分析师带教搭建研究框架与财务模型",
                                "定期组织内部深度报告路演与交叉评审，重视独立假设与证据溯源",
                                "鼓励合规的数据库与公开调研资源使用培训"),
                        "新人研究报告署名次序和独立负责行业方向一般怎么安排？",
                        "研究观点与合规审核之间出现分歧时如何处理？"},
                {"ATT-WM-CLIENT", "WM", "财富管理专业投顾口径", "财富管理", "WM-ADVISOR",
                        List.of("以客户风险承受能力与适当性匹配为前提开展资产配置服务",
                                "提供标准化投顾工具、组合复盘模板与客户沟通案例训练",
                                "重视长期陪伴与合规执业记录，不以短期激进承诺换取规模"),
                        "投顾新人主要服务哪类客户，前期是否有团队协同支持？",
                        "市场波动导致客户焦虑时，公司有哪些投研支持？"},
                {"ATT-FT-TECH", "FT", "金融科技工程成长口径", "金融科技", "FT-DEV",
                        List.of("核心系统采用代码评审、自动化测试与灰度发布机制保障稳定性",
                                "新人可从业务子模块设计与故障复盘参与金融业务理解",
                                "鼓励跨职能技术分享与性能优化课题实践"),
                        "研发新人如何理解证券业务规则并参与核心系统迭代？",
                        "团队如何处理线上故障复盘，是否强调根因而非个人追责？"}
        };
        List<SeedItem> list = new ArrayList<>();
        for (Object[] s : specs) {
            String code = (String) s[0];
            String codePrefix = (String) s[1];
            String title = (String) s[2];
            String family = (String) s[3];
            String pos = (String) s[4];
            @SuppressWarnings("unchecked")
            List<String> selling = (List<String>) s[5];
            String q1 = (String) s[6];
            String q2 = (String) s[7];
            Map<String, Object> structured = map(
                    "sellingPoints", new ArrayList<>(selling),
                    "sourceNote", "默认知识包种子条目 " + code + " v1（演示虚构吸引政策说明，非真实薪酬晋升承诺）",
                    "candidateQuestions", List.of(q1, q2),
                    "forbiddenPromises", new ArrayList<>(forbidden),
                    "positionCode", pos);
            list.add(new SeedItem(code, "ATTRACTION", title, family, null, pos, "ATTRACTION_COMPLIANCE",
                    title + "。可讲事实点：" + String.join("；", selling) + "。禁止夸大或承诺未发布待遇。"
                            + BOUNDARY_NOTE, structured, BigDecimal.ONE, true));
            if (codePrefix.isEmpty()) {
                throw new IllegalStateException("unexpected");
            }
        }
        return list;
    }

    private static List<SeedItem> devMeasures() {
        Object[][] specs = {
                {"MS-TRN-IBDD", "TRAINING", "尽职调查财务核查专题工作坊与底稿复核训练营", "投行", "IB-EXEC", new String[]{"IB_FIN"}, new String[]{"投行"}, "4 周", "每周 1 次工作坊 + 1 次模拟底稿点评"},
                {"MS-ROT-RS", "ROTATION", "投行承做与行业研究跨条线短期轮岗交流", "投行", "IB-EXEC", new String[]{"RS_FRAME", "IB_FIN"}, new String[]{"投行", "研究"}, "3 个月", "月度轮岗复盘"},
                {"MS-PRJ-IPO", "PROJECT_STRETCH", "跨行业 IPO 项目子模块负责人历练", "投行", "IB-EXEC", new String[]{"IB_STAR", "IB_COM"}, new String[]{"投行"}, "3–6 个月", "双周里程碑复盘"},
                {"MS-MEN-01", "MENTORING", "资深业务专家双月案例复盘导师制", "投行", null, new String[]{"IB_COM", "RS_EVID"}, new String[]{"投行", "研究", "财富管理", "金融科技"}, "6 个月", "每两周 1 次结构化案例复盘"},
                {"MS-TRN-VAL", "TRAINING", "估值模型敏感性与情景假设压力测试训练营", "研究", "RS-ANALYST", new String[]{"RS_MODEL"}, new String[]{"研究", "投行"}, "4 周", "每周模型作业互评"},
                {"MS-PRJ-FIN", "PROJECT_STRETCH", "投研数据自动化看板跨职能项目组核心成员历练", "金融科技", "FT-DEV", new String[]{"FT_BIZ", "FT_ARCH"}, new String[]{"金融科技", "研究", "投行"}, "3 个月", "双周项目例会复盘"},
                {"MS-TRN-RSRC", "TRAINING", "研究信息溯源与公开调研合规实训", "研究", "RS-ANALYST", new String[]{"RS_EVID", "RS_FRAME"}, new String[]{"研究"}, "3 周", "每周案例抽检"},
                {"MS-PRJ-RS", "PROJECT_STRETCH", "细分行业深度报告独立撰写与答辩历练", "研究", "RS-ANALYST", new String[]{"RS_MODEL", "RS_FRAME"}, new String[]{"研究"}, "3 个月", "月度研究答辩"},
                {"MS-ROT-IB", "ROTATION", "研究到投行估值与尽调衔接短期交流", "研究", "RS-ANALYST", new String[]{"IB_STAR", "IB_COM"}, new String[]{"研究", "投行"}, "2 个月", "双周带教沟通"},
                {"MS-MEN-RS", "MENTORING", "首席分析师研究假设与估值逻辑导师复盘", "研究", "RS-ANALYST", new String[]{"RS_FRAME", "RS_MODEL"}, new String[]{"研究"}, "6 个月", "每两周专题复盘"},
                {"MS-TRN-WMKYC", "TRAINING", "客户风险画像与适当性匹配情景训练营", "财富管理", "WM-ADVISOR", new String[]{"WM_KYC"}, new String[]{"财富管理"}, "4 周", "每周合规情景演练"},
                {"MS-TRN-WMASSET", "TRAINING", "多资产组合构建与回撤沟通工作坊", "财富管理", "WM-ADVISOR", new String[]{"WM_ALLOC", "WM_TRUST"}, new String[]{"财富管理"}, "5 周", "双周组合案例点评"},
                {"MS-PRJ-WM", "PROJECT_STRETCH", "客户组合年度再平衡方案设计与陪谈历练", "财富管理", "WM-ADVISOR", new String[]{"WM_ALLOC", "WM_TRUST"}, new String[]{"财富管理"}, "3 个月", "月度客户案例复盘"},
                {"MS-ROT-WM", "ROTATION", "财富管理与投顾研究团队跟岗学习交流", "财富管理", "WM-ADVISOR", new String[]{"WM_KYC", "WM_TRUST"}, new String[]{"财富管理"}, "2 个月", "双周跟岗小结"},
                {"MS-MEN-WM", "MENTORING", "资深投顾客户陪伴与适当性沟通导师制", "财富管理", "WM-ADVISOR", new String[]{"WM_KYC", "WM_ALLOC"}, new String[]{"财富管理"}, "6 个月", "每月两次录音文本复盘（脱敏）"},
                {"MS-TRN-FTARCH", "TRAINING", "高并发交易链路与幂等降级设计训练营", "金融科技", "FT-DEV", new String[]{"FT_ARCH"}, new String[]{"金融科技"}, "5 周", "每周架构评审"},
                {"MS-TRN-FTBIZ", "TRAINING", "证券清算与风控业务规则系统化实训", "金融科技", "FT-DEV", new String[]{"FT_BIZ"}, new String[]{"金融科技"}, "4 周", "每周业务沙盘演练"},
                {"MS-PRJ-FT", "PROJECT_STRETCH", "核心模块稳定性改造子课题负责人历练", "金融科技", "FT-DEV", new String[]{"FT_ARCH", "FT_BIZ"}, new String[]{"金融科技"}, "3 个月", "双周技术里程碑评审"},
                {"MS-ROT-FT", "ROTATION", "金融科技与投行业务运营联合跟岗交流", "金融科技", "FT-DEV", new String[]{"FT_BIZ", "FT_INCIDENT"}, new String[]{"金融科技", "投行"}, "2 个月", "月度联合复盘"},
                {"MS-MEN-FT", "MENTORING", "资深架构师线上故障根因复盘导师制", "金融科技", "FT-DEV", new String[]{"FT_ARCH", "FT_INCIDENT"}, new String[]{"金融科技"}, "6 个月", "每两周一次故障案例复盘"},
                {"MS-TRN-RCPOL", "TRAINING", "合规审查流程与监管留痕规范训练营", "风控合规", "RC-COMPLY", new String[]{"RC_RULE"}, new String[]{"风控合规", "投行"}, "4 周", "每周合规案例测验"},
                {"MS-TRN-RCRISK", "TRAINING", "风险模型指标异常识别与压力情景实训", "风控合规", "RC-MODEL", new String[]{"RC_RISK"}, new String[]{"风控合规"}, "4 周", "双周风险信号复盘"},
                {"MS-PRJ-RC", "PROJECT_STRETCH", "跨业务线合规检查与整改闭环专项历练", "风控合规", "RC-COMPLY", new String[]{"RC_RULE", "RC_RISK"}, new String[]{"风控合规"}, "3 个月", "双周整改台账复核"},
                {"MS-MEN-RC", "MENTORING", "合规与内控专家底线判断案例导师制", "风控合规", null, new String[]{"RC_RISK", "IB_COM"}, new String[]{"风控合规", "投行"}, "6 个月", "每月两次合规案例研讨"},
                {"MS-TRN-HRORG", "TRAINING", "组织编制与人才盘点政策理解实训", "职能管理", "HR-SPECIALIST", new String[]{"HR_ORG"}, new String[]{"职能管理"}, "3 周", "每周流程沙盘"},
                {"MS-TRN-HRSVC", "TRAINING", "员工发展沟通与隐私保密边界训练营", "职能管理", "HR-SPECIALIST", new String[]{"HR_SERVICE"}, new String[]{"职能管理"}, "3 周", "每周角色扮演反馈"},
                {"MS-PRJ-HR", "PROJECT_STRETCH", "人才盘点数据核验与校准支持专项历练", "职能管理", "HR-SPECIALIST", new String[]{"HR_ORG", "HR_SERVICE"}, new String[]{"职能管理"}, "3 个月", "双周质量检查"},
                {"MS-ROT-HR", "ROTATION", "人力资源与业务支持条线轮岗交流", "职能管理", "HR-SPECIALIST", new String[]{"HR_ORG", "WM_KYC"}, new String[]{"职能管理", "财富管理"}, "2 个月", "月度轮岗复盘"},
                {"MS-MEN-EX", "MENTORING", "跨条线业务骨干复合型能力导师交流", "投行", null, new String[]{"IB_STAR", "RS_MODEL", "FT_BIZ"}, new String[]{"投行", "研究", "金融科技"}, "6 个月", "每月一次跨界案例交流"},
                {"MS-ROT-CROSS", "ROTATION", "投行研究科技跨序列项目制轮训", "金融科技", null, new String[]{"IB_FIN", "RS_FRAME", "FT_BIZ"}, new String[]{"投行", "研究", "金融科技"}, "3 个月", "月度跨条线复盘"}
        };
        List<SeedItem> list = new ArrayList<>();
        for (Object[] s : specs) {
            String code = (String) s[0];
            String action = (String) s[1];
            String title = (String) s[2];
            String family = (String) s[3];
            String posCode = (String) s[4];
            List<String> dims = List.of((String[]) s[5]);
            List<String> families = List.of((String[]) s[6]);
            String duration = (String) s[7];
            String cadence = (String) s[8];
            List<String> prerequisites = prerequisitesFor(action);
            Map<String, Object> structured = map(
                    "measureId", code,
                    "actionType", action,
                    "targetDimensions", dims,
                    "applicableJobFamilies", families,
                    "targetRoleHint", action.equals("ROTATION") ? "相关协同条线岗位" : "结合目标岗位差距定向应用",
                    "prerequisites", prerequisites,
                    "suggestedDuration", duration,
                    "reviewCadence", cadence);
            list.add(new SeedItem(code, "DEV_MEASURE", title, family, null, posCode, dims.get(0),
                    title + "：面向目标能力维度 " + String.join("、", dims) + "，建议周期 " + duration
                            + "，复盘节点：" + cadence + "。前置条件：" + String.join("；", prerequisites)
                            + BOUNDARY_NOTE, structured, BigDecimal.ONE, true));
        }
        return list;
    }

    private static List<String> prerequisitesFor(String actionType) {
        return switch (actionType) {
            case "ROTATION" -> List.of("本人同意轮岗范围与时间安排", "接收方确认带教人与明确学习任务", "现岗位工作交接完成");
            case "PROJECT_STRETCH" -> List.of("管理者评估具备基础胜任能力", "明确项目边界、授权范围与导师支持");
            case "MENTORING" -> List.of("双方确认固定复盘频次", "每次复盘携带真实脱敏案例材料");
            default -> List.of("具备对应岗位基础业务知识", "预留完整参训时间并完成训后作业");
        };
    }

    private static Map<String, Object> map(Object... kv) {
        Map<String, Object> map = new LinkedHashMap<>();
        for (int i = 0; i < kv.length; i += 2) {
            map.put(String.valueOf(kv[i]), kv[i + 1]);
        }
        return map;
    }
}
