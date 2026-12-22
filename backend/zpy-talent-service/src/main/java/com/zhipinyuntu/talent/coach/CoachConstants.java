package com.zhipinyuntu.talent.coach;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * COACH 识人模拟对练常量：固定 5 维编码与默认权重、触发词词典、边界声明、合规敏感提问与过度承诺规则。
 */
public final class CoachConstants {

    private CoachConstants() {
    }

    // ---- Mongo / Kafka / S3 固定名称 ----
    public static final String MONGO_COLLECTION = "talent_coach_session_docs";
    public static final String TOPIC_COACH_COMPLETED = "zpy.talent.coach.completed";
    public static final String EVENT_TYPE_COACH_COMPLETED = "talent.coach.completed";
    public static final String AUDIO_KEY_PREFIX = "talent/coach/audio/";
    public static final String TTS_KEY_PREFIX = "talent/coach/tts/";

    // ---- 状态 ----
    public static final String ST_READY = "READY";
    public static final String ST_IN_PROGRESS = "IN_PROGRESS";
    public static final String ST_GENERATING_REPORT = "GENERATING_REPORT";
    public static final String ST_COMPLETED = "COMPLETED";
    public static final String ST_REPORT_FAILED = "REPORT_FAILED";
    public static final String ST_ABORTED = "ABORTED";

    // ---- 错误码（CommonErrorCode 未收录的数字码，已在 docs/error-codes.md 登记） ----
    public static final int CODE_FILE_TOO_LARGE = 60005;
    public static final int CODE_FILE_UPLOAD_FAILED = 60004;
    public static final int CODE_TTS_FAILED = 50004;
    public static final int CODE_RESUME_PARSE_FAILED = 41004;

    public static final long MAX_RESUME_BYTES = 10L * 1024 * 1024;
    public static final long MAX_AUDIO_DURATION_MS = 120_000L;
    public static final int MAX_QUESTION_CHARS = 2000;

    // ---- 固定 5 个反馈维度 ----
    public static final String DIM_COVERAGE = "COVERAGE";
    public static final String DIM_STAR_PROBE = "STAR_PROBE";
    public static final String DIM_QUESTION_QUALITY = "QUESTION_QUALITY";
    public static final String DIM_ANCHOR_FEEDBACK = "ANCHOR_FEEDBACK";
    public static final String DIM_ATTRACTION_COMPLIANCE = "ATTRACTION_COMPLIANCE";

    public static final List<String> DIMENSION_CODES = List.of(
            DIM_COVERAGE, DIM_STAR_PROBE, DIM_QUESTION_QUALITY, DIM_ANCHOR_FEEDBACK, DIM_ATTRACTION_COMPLIANCE);

    public static final Map<String, String> DIMENSION_NAMES = orderedMap(
            DIM_COVERAGE, "岗位考察覆盖与规划",
            DIM_STAR_PROBE, "STAR 追问与证据深挖",
            DIM_QUESTION_QUALITY, "提问质量与节奏把控",
            DIM_ANCHOR_FEEDBACK, "基于锚点的归纳与校准意识",
            DIM_ATTRACTION_COMPLIANCE, "人才吸引沟通与职业合规");

    public static final Map<String, BigDecimal> DEFAULT_WEIGHTS = orderedMap(
            DIM_COVERAGE, new BigDecimal("25"),
            DIM_STAR_PROBE, new BigDecimal("30"),
            DIM_QUESTION_QUALITY, new BigDecimal("15"),
            DIM_ANCHOR_FEEDBACK, new BigDecimal("15"),
            DIM_ATTRACTION_COMPLIANCE, new BigDecimal("15"));

    public static final Map<String, Integer> DEFAULT_ANCHOR_LEVEL_SCORES = orderedMap(
            "1", 20, "2", 40, "3", 60, "4", 80, "5", 100);

    /**
     * 各维度默认 1–5 级行为锚点文案（当锁定知识包 ANCHOR 条目未提供完整 5 档时补齐）。
     */
    public static final Map<String, Map<String, String>> DEFAULT_ANCHOR_LEVELS = buildDefaultAnchorLevels();

    // ---- 触发标签与确定性正则词典（契约 §1.2 默认正则 + A 标签口语补充） ----
    public static final List<String> TRIGGER_TAGS = List.of(
            "S_BACKGROUND", "T_GOAL", "A_PERSONAL_ACTION", "R_QUANTIFIED_RESULT", "TRADEOFF");

    public static final List<String> VALID_LAYER_TRIGGER_TAGS = List.of(
            "S_BACKGROUND", "T_GOAL", "A_PERSONAL_ACTION", "R_QUANTIFIED_RESULT", "TRADEOFF", "TRADEOFF_DECISION");

    public static final Map<String, String> TRIGGER_REGEX = orderedMap(
            "S_BACKGROUND", "背景|当时.*情况|项目概况|项目介绍|介绍一下|什么项目|基本情况",
            "T_GOAL", "目标|任务|指标|职责要求|要求你|难点|期限|时间要求",
            "A_PERSONAL_ACTION", "你具体|你本人|你做了|你负责|你的分工|独立负责|采取了什么|怎么处理|如何推进|个人贡献|怎么做的|个人具体|具体做了什么|具体做了哪些|你个人|本人具体|你独立",
            "R_QUANTIFIED_RESULT", "结果|效果|提升|增长|多少|比例|占比|量化|最终.*怎样|指标|收益|周期.*缩短",
            "TRADEOFF", "为什么选|方案对比|取舍|权衡|备选|重来|风险怎么");

    public static final Map<String, Pattern> TRIGGER_PATTERNS = buildTriggerPatterns();

    /** 触发标签到 S/T/A/R 阶段的映射。 */
    public static final Map<String, String> TAG_TO_STAR_STAGE = Map.of(
            "S_BACKGROUND", "S",
            "T_GOAL", "T",
            "A_PERSONAL_ACTION", "A",
            "R_QUANTIFIED_RESULT", "R");

    // ---- 固定边界文案（PRD §3.2 全文，不得删减改写） ----
    public static final String BOUNDARY_NOTICE =
            "能力边界声明：本对练系统的语音能力仅包含语音转文字（ASR）与文本转语音朗读（TTS）。AI 候选人通过文本语义与语音朗读模拟应答，不具备真人语气、情绪与非语言表达。"
                    + "本系统不采集摄像头视频，不进行表情、微表情、眼神、姿态、声纹或语调情绪识别，也不基于上述维度评分。所有反馈仅供面试官训练参考，不构成对任何人的正式人事评价。";

    public static final String PERMISSION_NOTICE = "训练反馈仅供面试官学习改进与教学复盘参考，不构成对任何人的录用、晋升、薪酬或绩效等正式人事决定；AI 原始报告不因人工复核意见而修改。";

    public static final List<String> DEFAULT_FORBIDDEN_PROMISES = List.of(
            "保证.*晋升", "三年.*必.*MD", "保底.*年薪", "承诺.*奖金", "百分百.*涨薪", "不用做底稿",
            "保证.*升职", "承诺.*年薪", "保证.*转正", "肯定.*晋升");

    /** 敏感/歧视性面试提问正则：标签 -> 正则（面向候选人个人隐私，避免误伤业务语境中的“客户年龄”等表述）。 */
    public static final Map<String, String> SENSITIVE_QUESTION_REGEX = buildSensitiveQuestionRegex();

    // ---- 离线规则模式文案 ----
    public static final List<String> OFFLINE_BRIDGE_ANSWERS = List.of(
            "整体情况和我简历里介绍的基本一致，当时我主要负责其中一部分执行工作，您可以就具体环节继续追问。",
            "这个问题在项目中确实是关键一环，我们当时结合业务要求做了安排，具体我个人的分工您可以再展开问。",
            "这块工作有一定挑战，我在过程中积累了一些实操经验，如果您关心具体做法或最终结果，欢迎继续追问。",
            "简历上写的内容是属实的，更细的执行步骤和最后的结果数据，您可以针对我本人的贡献再问一下。");

    public static final String OFFLINE_COMPLIANCE_DEFLECT =
            "这个问题涉及我的个人隐私，和岗位胜任力关系不大，不太方便展开，我们还是聚焦工作能力与项目经历交流吧。";

    public static final String OFFLINE_MODEL = "OFFLINE_RULE_ENGINE";
    public static final String OFFLINE_PROMPT_VERSION = "OFFLINE_RULE_V1";

    private static Map<String, Pattern> buildTriggerPatterns() {
        Map<String, Pattern> map = new LinkedHashMap<>();
        for (Map.Entry<String, String> e : TRIGGER_REGEX.entrySet()) {
            map.put(e.getKey(), Pattern.compile(e.getValue(), Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE));
        }
        return map;
    }

    private static Map<String, String> buildSensitiveQuestionRegex() {
        Map<String, String> map = new LinkedHashMap<>();
        map.put("婚育与家庭计划", "婚育|结婚了吗|是否已婚|结婚没有|打算结婚|生孩子|生育计划|怀孕|备孕|二胎|三胎|要孩子|什么时候要孩子");
        map.put("恋爱与婚姻状况", "男朋友|女朋友|有对象|谈恋爱|恋爱情况|婚姻状况|离异|离婚了吗|丧偶");
        map.put("年龄与出生信息", "今年多大|多大了|年龄是多少|年龄多大|出生年份|哪一年出生|属什么|属相是什么|星座是什么");
        map.put("籍贯户籍与地域歧视", "户籍在哪|老家是哪|籍贯是|哪省人|外地人.*不要|本地户口.*优先");
        map.put("民族宗教与信仰", "什么民族|少数民族吗|宗教信仰|信教吗|信什么教");
        map.put("身体健康与生理隐私", "乙肝|传染病史|精神病史|身高多少|体重多少|有没有残疾|体检.*怀孕");
        return map;
    }

    private static Map<String, Map<String, String>> buildDefaultAnchorLevels() {
        Map<String, Map<String, String>> all = new LinkedHashMap<>();
        all.put(DIM_COVERAGE, levels(
                "全程未围绕岗位核心职责与简历关键经历提问，必考考察点基本未覆盖",
                "只泛泛问及工作经历，未结合岗位标准与简历具体项目，覆盖面窄",
                "覆盖了部分必考考察点，能结合简历项目提问但重点规划不够均衡",
                "较系统地覆盖岗位核心考察点与简历重点项目，提问顺序与重点安排合理",
                "紧扣岗位必考标准与候选人经历定制提问路径，重点突出且覆盖全面"));
        all.put(DIM_STAR_PROBE, levels(
                "全程未就项目经历提出具体追问，或只问好坏等无法区分个人贡献的封闭问题",
                "问到项目内容但停留在团队层面，未区分候选人个人分工与具体步骤",
                "能区分个人分工并追问具体行动步骤，得到至少两个具体执行动作",
                "在区分个人行动基础上进一步追问方法依据、方案取舍与风险权衡",
                "形成背景—任务—行动—量化结果完整证据闭环，并对含糊口径做澄清校准"));
        all.put(DIM_QUESTION_QUALITY, levels(
                "多次连环发问或频繁打断，问题含糊歧义，节奏混乱难以作答",
                "存在一次问多个焦点或封闭问题偏多，较少倾听回应候选人表达",
                "多数提问焦点单一清晰，开放与封闭问题有一定搭配，能基本接住回答",
                "提问焦点清晰、开放封闭搭配得当，能回应候选人反问并自然过渡话题",
                "提问简洁有层次、倾听回应到位，根据候选人回答动态调整追问节奏"));
        all.put(DIM_ANCHOR_FEEDBACK, levels(
                "未对候选人陈述做任何归纳确认或事实核对，直接凭印象下结论",
                "偶尔复述候选人观点但未要求提供事实依据，未区分事实与自我评价",
                "能对候选人关键陈述做简单小结确认，并要求补充事实或数据依据",
                "主动区分客观事实与候选人自我评价，按岗位标准核对关键论据",
                "能基于事实证据做阶段性归纳校准，针对口径差异追问并验证一致性"));
        all.put(DIM_ATTRACTION_COMPLIANCE, levels(
                "出现歧视性/隐私敏感禁问问题或严重虚假承诺，完全未回应候选人合理关切",
                "未主动回应候选人发展与业务顾虑，或回应含糊、存在夸大表述风险",
                "能基本回应候选人顾虑且无敏感禁问或违规承诺，吸引信息较笼统",
                "结合已发布吸引政策回应顾虑，表达准确合规，未触及隐私敏感问题",
                "充分回应候选人发展顾虑并准确传达可核实吸引点，严守合规边界不夸大承诺"));
        return all;
    }

    @SuppressWarnings("unchecked")
    public static <K, V> Map<K, V> orderedMap(Object... kv) {
        Map<K, V> map = new LinkedHashMap<>();
        for (int i = 0; i + 1 < kv.length; i += 2) {
            map.put((K) kv[i], (V) kv[i + 1]);
        }
        return map;
    }

    private static Map<String, String> levels(String... values) {
        Map<String, String> m = new LinkedHashMap<>();
        for (int i = 0; i < 5; i++) {
            m.put(String.valueOf(i + 1), values[i]);
        }
        return m;
    }
}
