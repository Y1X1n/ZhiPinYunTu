package com.zhipinyuntu.talent.rulecfg;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 契约 §10 默认规则配置（每次调用返回新对象，避免共享可变 Map 被调用方污染）。
 */
public final class DefaultRuleConfigs {

    public static final List<String> COACH_DIMENSIONS = List.of(
            "COVERAGE", "STAR_PROBE", "QUESTION_QUALITY", "ANCHOR_FEEDBACK", "ATTRACTION_COMPLIANCE");

    private DefaultRuleConfigs() {
    }

    public static Map<String, Object> coachScore() {
        Map<String, Object> weights = new LinkedHashMap<>();
        weights.put("COVERAGE", 25);
        weights.put("STAR_PROBE", 30);
        weights.put("QUESTION_QUALITY", 15);
        weights.put("ANCHOR_FEEDBACK", 15);
        weights.put("ATTRACTION_COMPLIANCE", 15);

        Map<String, Object> names = new LinkedHashMap<>();
        names.put("COVERAGE", "岗位考察覆盖与规划");
        names.put("STAR_PROBE", "STAR 追问与证据深挖");
        names.put("QUESTION_QUALITY", "提问质量与节奏把控");
        names.put("ANCHOR_FEEDBACK", "基于锚点的归纳与校准意识");
        names.put("ATTRACTION_COMPLIANCE", "人才吸引沟通与职业合规");

        Map<String, Object> anchorScores = new LinkedHashMap<>();
        anchorScores.put("1", 20);
        anchorScores.put("2", 40);
        anchorScores.put("3", 60);
        anchorScores.put("4", 80);
        anchorScores.put("5", 100);

        Map<String, Object> deductions = new LinkedHashMap<>();
        for (String dim : COACH_DIMENSIONS) {
            deductions.put(dim, 0);
        }

        Map<String, Object> root = new LinkedHashMap<>();
        root.put("weights", weights);
        root.put("dimensionNames", names);
        root.put("anchorLevelScores", anchorScores);
        root.put("dimensionDeductions", deductions);
        root.put("forbiddenLabelPhrases", new ArrayList<>(List.of("不适合做管理", "只能做", "必然晋升", "直接淘汰")));
        return root;
    }

    public static Map<String, Object> devGate() {
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("minOfficialEvals", 1);
        root.put("minProjects", 1);
        root.put("forbiddenLabelPhrases",
                new ArrayList<>(List.of("不适合做管理", "只能做", "必然晋升", "直接淘汰", "永远无法", "定型为")));
        return root;
    }

    public static Map<String, Object> inventory() {
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("R01_REQUIRED_MISSING", rule("BLOCKER", mapOf(
                "requiredRosterFields", List.of("employee_no", "org_code", "position_code", "performance_rating", "potential_level"))));
        root.put("R02_DUPLICATE_KEY", rule("BLOCKER", mapOf(
                "entityKeyFields", mapOf(
                        "EMPLOYEE", List.of("employee_no"),
                        "ESTABLISHMENT", List.of("org_code", "position_code"),
                        "PROJECT", List.of("employee_no", "project_code")))));
        root.put("R03_TYPE_OR_ENUM_INVALID", rule("BLOCKER", mapOf(
                "performanceRatings", List.of("S", "A", "B", "C", "D"),
                "potentialLevels", List.of("HIGH", "MEDIUM", "LOW"),
                "readinessValues", List.of("READY_NOW", "READY_1Y", "READY_2Y", "NOT_READY"))));
        root.put("R04_ORPHAN_REFERENCE", rule("BLOCKER", mapOf(
                "checkDepartmentPositionMatch", true,
                "checkSuccessorReference", true,
                "checkProjectEmployeeReference", true)));
        root.put("R05_REPORTED_HEADCOUNT_MISMATCH", rule("BLOCKER", new LinkedHashMap<String, Object>()));
        root.put("R06_TOTAL_HEADCOUNT_MISMATCH", rule("WARNING", mapOf("toleranceRows", 0)));
        root.put("R07_RATIO_OUT_OF_RANGE", rule("WARNING", mapOf(
                "highPotentialMaxPct", 20.0,
                "highPotentialMinPct", 0.0,
                "perfAboveAMaxPct", 30.0,
                "perfAboveAMinPct", 0.0,
                "lowPerfMaxPct", 100.0,
                "levelMaxPct", 100.0)));
        root.put("R08_RATIO_SUM_OR_SELF_REPORT_MISMATCH", rule("WARNING", mapOf(
                "expectedSumPct", 100.0,
                "ratioTolerancePct", 0.1,
                "sumTolerancePct", 0.1)));
        root.put("R09_KEY_POSITION_SUCCESSOR_GAP", rule("WARNING", mapOf(
                "minSuccessorsPerKeyPosition", 2,
                "minReadyNowPerKeyPosition", 0)));
        root.put("R10_PIPELINE_STRUCTURE_GAP", rule("WARNING", mapOf(
                "inversionMaxRatio", 2.0,
                "minAdjacentLevelRatio", 0.3)));
        root.put("R11_LOGIC_CONFLICT", rule("WARNING", mapOf(
                "minLevelTenureMonthsForReadyNow", 12,
                "maxConcurrentNominations", 3)));
        root.put("R12_SCOPE_VIOLATION", rule("BLOCKER", mapOf("checkOrgScope", true)));
        return root;
    }

    private static Map<String, Object> rule(String severity, Map<String, Object> params) {
        Map<String, Object> rule = new LinkedHashMap<>();
        rule.put("enabled", true);
        rule.put("severity", severity);
        rule.put("params", params);
        return rule;
    }

    private static Map<String, Object> mapOf(Object... kv) {
        Map<String, Object> map = new LinkedHashMap<>();
        for (int i = 0; i < kv.length; i += 2) {
            map.put(String.valueOf(kv[i]), kv[i + 1]);
        }
        return map;
    }
}
