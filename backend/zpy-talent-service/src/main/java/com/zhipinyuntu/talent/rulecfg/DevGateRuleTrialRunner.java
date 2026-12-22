package com.zhipinyuntu.talent.rulecfg;

import com.zhipinyuntu.talent.ruleapi.RuleTrialRunner;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * DEV_GATE 证据门禁参数试算器：纯内存计算，不查询也不写入盘点/校准草稿表。
 */
@Component
public class DevGateRuleTrialRunner implements RuleTrialRunner {

    @Override
    public String ruleSet() {
        return "DEV_GATE";
    }

    @Override
    public Map<String, Object> trialRun(long companyId, long batchId, Map<String, Object> configJson) {
        Map<String, Object> config = configJson == null ? DefaultRuleConfigs.devGate() : configJson;
        int minEvals = threshold(config.get("minOfficialEvals"), 1);
        int minProjects = threshold(config.get("minProjects"), 1);

        Map<String, Object> trialInput = config.get("trialInput") instanceof Map<?, ?> raw
                ? toStringMap(raw) : Map.of();

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("ruleSet", "DEV_GATE");
        result.put("companyId", companyId);
        result.put("batchId", batchId > 0 ? batchId : null);
        result.put("persisted", false);
        result.put("minOfficialEvals", minEvals);
        result.put("minProjects", minProjects);

        Object casesRaw = trialInput.get("cases");
        if (casesRaw instanceof List<?> cases) {
            List<Map<String, Object>> evaluated = new ArrayList<>();
            for (Object item : cases) {
                if (item instanceof Map<?, ?> c) {
                    evaluated.add(evaluate(toStringMap(c), minEvals, minProjects));
                }
            }
            result.put("cases", evaluated);
            result.put("totalCases", evaluated.size());
            return result;
        }

        Map<String, Object> input = trialInput.isEmpty()
                ? mapOf("officialEvalCount", 1, "projectCount", 1, "hasValidWish", true, "hasCompetencyStandard", true)
                : trialInput;
        Map<String, Object> current = evaluate(input, minEvals, minProjects);
        result.putAll(current);

        List<Map<String, Object>> scenarios = new ArrayList<>();
        scenarios.add(scenario("全证据齐备", mapOf("officialEvalCount", minEvals, "projectCount", minProjects,
                "hasValidWish", true, "hasCompetencyStandard", true), minEvals, minProjects));
        scenarios.add(scenario("缺项目经历", mapOf("officialEvalCount", minEvals, "projectCount", 0,
                "hasValidWish", true, "hasCompetencyStandard", true), minEvals, minProjects));
        scenarios.add(scenario("缺已审批正式评价", mapOf("officialEvalCount", 0, "projectCount", minProjects + 2,
                "hasValidWish", true, "hasCompetencyStandard", true), minEvals, minProjects));
        scenarios.add(scenario("缺本人有效意愿", mapOf("officialEvalCount", minEvals, "projectCount", minProjects,
                "hasValidWish", false, "hasCompetencyStandard", true), minEvals, minProjects));
        result.put("scenarios", scenarios);
        result.put("note", "仅做阈值参数试算，未写入任何业务表，也未读取未审批校准草稿");
        return result;
    }

    private Map<String, Object> scenario(String label, Map<String, Object> input, int minEvals, int minProjects) {
        Map<String, Object> evaluated = evaluate(input, minEvals, minProjects);
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("scenario", label);
        row.put("evidenceLevel", evaluated.get("evidenceLevel"));
        row.put("checks", evaluated.get("checks"));
        return row;
    }

    private Map<String, Object> evaluate(Map<String, Object> input, int minEvals, int minProjects) {
        int officialCount = intValue(input.get("officialEvalCount"), intValue(input.get("officialEvals"), 0));
        int projectCount = intValue(input.get("projectCount"), intValue(input.get("projects"), 0));
        boolean hasValidWish = boolValue(input.get("hasValidWish"), false) && !boolValue(input.get("wishExpired"), false);
        boolean hasCompetency = boolValue(input.get("hasCompetencyStandard"), true);

        boolean hasOfficial = officialCount >= minEvals;
        boolean hasProject = projectCount >= minProjects;
        String level;
        if (hasOfficial && hasProject && hasValidWish && hasCompetency) {
            level = "SUFFICIENT";
        } else if (hasOfficial && hasValidWish) {
            level = "PARTIAL";
        } else {
            level = "INSUFFICIENT";
        }

        List<Map<String, Object>> missing = new ArrayList<>();
        if (!hasOfficial) {
            missing.add(missingItem("MISSING_OFFICIAL_EVAL", "已审批正式评价不足",
                    "当前已审批正式评价 " + officialCount + " 期，要求至少 " + minEvals + " 期",
                    "前往人才盘点完成校准与审批", "/talent/inventory"));
        }
        if (!hasProject) {
            missing.add(missingItem("MISSING_PROJECT_EXP", "已核实项目经历不足",
                    "当前已核实项目经历 " + projectCount + " 条，要求至少 " + minProjects + " 条",
                    "补充并核实项目经历", "/talent/development"));
        }
        if (!hasValidWish) {
            boolean expired = boolValue(input.get("wishExpired"), false);
            missing.add(missingItem(expired ? "WISH_EXPIRED" : "MISSING_WISH",
                    expired ? "发展意愿已过期" : "缺少本人发展意愿",
                    "需要员工本人提交在有效期内的 SUBMITTED 意愿",
                    "请员工本人前往我的发展填报意愿", "/talent/my-development"));
        }
        if (!hasCompetency) {
            missing.add(missingItem("MISSING_COMPETENCY_STANDARD", "目标岗位胜任标准缺失",
                    "知识包中未找到目标或当前岗位的已发布胜任要求",
                    "联系知识管理员补充岗位胜任标准", "/talent/knowledge"));
        }

        Map<String, Object> checks = new LinkedHashMap<>();
        checks.put("hasOfficialEval", hasOfficial);
        checks.put("hasProjectEvidence", hasProject);
        checks.put("hasValidWish", hasValidWish);
        checks.put("hasCompetencyStandard", hasCompetency);

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("evidenceLevel", level);
        result.put("checks", checks);
        result.put("missingItems", missing);
        result.put("officialEvalCount", officialCount);
        result.put("projectCount", projectCount);
        return result;
    }

    private Map<String, Object> missingItem(String code, String label, String reason, String hint, String route) {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("code", code);
        item.put("label", label);
        item.put("reason", reason);
        item.put("actionHint", hint);
        item.put("actionRoute", route);
        return item;
    }

    private static int threshold(Object raw, int fallback) {
        BigDecimal value = RuleConfigValidator.decimal(raw);
        return value == null ? fallback : Math.max(0, value.intValue());
    }

    private static int intValue(Object raw, int fallback) {
        BigDecimal value = RuleConfigValidator.decimal(raw);
        return value == null ? fallback : value.intValue();
    }

    private static boolean boolValue(Object raw, boolean fallback) {
        if (raw instanceof Boolean b) {
            return b;
        }
        if (raw instanceof String s) {
            if ("true".equalsIgnoreCase(s)) return true;
            if ("false".equalsIgnoreCase(s)) return false;
        }
        return fallback;
    }

    private static Map<String, Object> toStringMap(Map<?, ?> raw) {
        Map<String, Object> map = new LinkedHashMap<>();
        for (Map.Entry<?, ?> e : raw.entrySet()) {
            map.put(String.valueOf(e.getKey()), e.getValue());
        }
        return map;
    }

    private static Map<String, Object> mapOf(Object... kv) {
        Map<String, Object> map = new LinkedHashMap<>();
        for (int i = 0; i < kv.length; i += 2) {
            map.put(String.valueOf(kv[i]), kv[i + 1]);
        }
        return map;
    }
}
