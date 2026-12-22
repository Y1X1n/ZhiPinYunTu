package com.zhipinyuntu.talent.development;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * DEVELOPMENT 子域常量：枚举白名单、三阶段定义、默认反标签禁词与 Kafka 协议常量。
 */
public final class DevConstants {

    public static final String DEV_PLAN_TOPIC = "zpy.talent.devplan.requested";
    public static final String DEV_PLAN_EVENT_TYPE = "talent.devplan.requested";

    public static final Set<String> ROTATION_SCOPES = Set.of("NO_ROTATION", "LOCAL_ONLY", "REGIONAL", "NATIONWIDE");
    public static final Set<String> PREFERRED_ACTIONS = Set.of("TRAINING", "ROTATION", "PROJECT_STRETCH", "MENTORING");
    public static final Set<String> ACTION_TYPES = Set.of("TRAINING", "ROTATION", "PROJECT_STRETCH", "MENTORING");
    public static final Set<String> EVIDENCE_LEVELS = Set.of("SUFFICIENT", "PARTIAL", "INSUFFICIENT");

    public static final String SOURCE_EMPLOYEE_SELF = "EMPLOYEE_SELF";
    public static final String SOURCE_MANAGER_RECORDED = "MANAGER_RECORDED";

    public static final List<String> STAGE_ORDER = List.of("SHORT_TERM", "MID_TERM", "LONG_TERM");
    public static final Map<String, String> STAGE_LABELS = new LinkedHashMap<>();

    static {
        STAGE_LABELS.put("SHORT_TERM", "短期（0–3个月）");
        STAGE_LABELS.put("MID_TERM", "中期（3–12个月）");
        STAGE_LABELS.put("LONG_TERM", "中长期（1–3年）");
    }

    /** 契约 §10 默认 DEV_GATE 禁词（仅在配置未给出 forbiddenLabelPhrases 时兜底）。 */
    public static final List<String> DEFAULT_FORBIDDEN_PHRASES = List.of(
            "不适合做管理", "只能做", "必然晋升", "直接淘汰", "永远无法", "定型为");

    /** PRD §5.4.4 反标签绝对化断语正则（与配置禁词子串并行生效于守卫层）。 */
    public static final List<String> ABSOLUTE_LABEL_REGEX = List.of(
            "永远无法", "不具备[^。；，,\\n]{0,12}天赋", "定型为");

    public static final String BOUNDARY_NOTICE =
            "固定边界声明：本文件由智聘云图人才发展系统生成（含 AI 辅助建议），内容仅作为发展沟通与讨论的参考，"
                    + "不构成对员工能力或潜力的永久性标签与定论，不构成岗位任免、职级晋升、薪酬调整或淘汰决定；"
                    + "正式评价仅来源于盘点审批通过的正式快照，不同周期评价具有情境性与动态变化性；"
                    + "任何岗位、职级与薪酬变更均须按企业正式人事审批流程另行办理，系统内定稿与沟通不会自动修改员工岗位、职级或薪酬。";

    public static String stageLabel(String stage) {
        return STAGE_LABELS.getOrDefault(stage, stage);
    }

    public static String actionTypeLabel(String actionType) {
        if (actionType == null) {
            return "发展措施";
        }
        return switch (actionType) {
            case "TRAINING" -> "培训学习";
            case "ROTATION" -> "轮岗历练";
            case "PROJECT_STRETCH" -> "项目历练";
            case "MENTORING" -> "导师辅导";
            default -> actionType;
        };
    }

    private DevConstants() {
    }
}
