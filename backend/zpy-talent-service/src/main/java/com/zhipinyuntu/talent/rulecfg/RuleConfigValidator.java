package com.zhipinyuntu.talent.rulecfg;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/**
 * 规则配置参数边界与格式校验；返回全部问题，不直接修改配置。
 */
public final class RuleConfigValidator {

    private static final List<String> PER_HIT = List.of("sensitiveDeductionPerHit", "promiseDeductionPerHit");
    private static final Set<String> SEVERITIES = Set.of("BLOCKER", "WARNING", "INFO");
    private static final Set<String> RULE_SETS = Set.of("INVENTORY", "COACH_SCORE", "DEV_GATE");

    private RuleConfigValidator() {
    }

    public static boolean isValidRuleSet(String ruleSet) {
        return ruleSet != null && RULE_SETS.contains(ruleSet);
    }

    public static List<String> validate(String ruleSet, Map<String, Object> config) {
        List<String> errors = new ArrayList<>();
        if (!isValidRuleSet(ruleSet)) {
            errors.add("ruleSet 必须为 INVENTORY/COACH_SCORE/DEV_GATE");
            return errors;
        }
        if (config == null || config.isEmpty()) {
            errors.add("configJson 不能为空对象");
            return errors;
        }
        switch (ruleSet) {
            case "COACH_SCORE" -> validateCoach(coachFields(config), errors);
            case "DEV_GATE" -> validateDevGate(config, errors);
            case "INVENTORY" -> validateInventory(config, errors);
            default -> {
            }
        }
        return errors;
    }

    /** Expand the historical coachScore wrapper and resolve per-hit aliases once, before validation. */
    public static Map<String, Object> coachFields(Map<String, Object> source) {
        Map<String, Object> fields = new LinkedHashMap<>(source);
        Map<?, ?> nested = source.get("coachScore") instanceof Map<?, ?> map ? map : Map.of();
        if (fields.get("weights") == null) {
            nested.forEach((key, value) -> fields.putIfAbsent(String.valueOf(key), value));
        }
        // Resolve each field independently. A present but invalid value must fail validation.
        for (String key : PER_HIT) {
            for (Map<?, ?> scope : List.of(source, nested)) {
                if (scope.containsKey(key)) {
                    fields.put(key, scope.get(key));
                    break;
                }
                if (scope.get("compliance") instanceof Map<?, ?> compliance && compliance.containsKey(key)) {
                    fields.put(key, compliance.get(key));
                    break;
                }
            }
        }
        return fields;
    }

    private static void validateCoach(Map<String, Object> config, List<String> errors) {
        Object weightsRaw = config.get("weights");
        if (!(weightsRaw instanceof Map<?, ?> weights)) {
            errors.add("COACH_SCORE.weights 必须为对象");
        } else {
            BigDecimal sum = BigDecimal.ZERO;
            for (String dim : DefaultRuleConfigs.COACH_DIMENSIONS) {
                Object value = weights.get(dim);
                BigDecimal number = decimal(value);
                if (number == null || number.signum() < 0 || number.compareTo(BigDecimal.valueOf(100)) > 0) {
                    errors.add("权重 " + dim + " 必须为非负数字且不超过 100");
                } else {
                    sum = sum.add(number);
                }
            }
            for (Object key : weights.keySet()) {
                if (!DefaultRuleConfigs.COACH_DIMENSIONS.contains(String.valueOf(key))) {
                    errors.add("未知识人维度权重键: " + key);
                }
            }
            if (sum.subtract(new BigDecimal("100")).abs().compareTo(new BigDecimal("0.01")) > 0) {
                errors.add("COACH_SCORE 5 个维度权重合计必须等于 100，当前为 " + sum.stripTrailingZeros().toPlainString());
            }
        }
        validateAnchorScores(config.get("anchorLevelScores"), errors);
        for (String key : PER_HIT) {
            if (!config.containsKey(key)) continue;
            BigDecimal value = decimal(config.get(key));
            if (value == null || value.signum() < 0 || value.compareTo(BigDecimal.valueOf(100)) > 0
                    || value.stripTrailingZeros().scale() > 0) {
                errors.add(key + " 必须为 0–100 之间的整数");
            }
        }
        validateNonNegativeMap(config.get("dimensionDeductions"), "dimensionDeductions", errors);
        validatePhrases(config.get("forbiddenLabelPhrases"), errors);
    }

    private static void validateAnchorScores(Object raw, List<String> errors) {
        if (raw == null) {
            return;
        }
        if (!(raw instanceof Map<?, ?> map)) {
            errors.add("anchorLevelScores 必须为对象");
            return;
        }
        for (Map.Entry<?, ?> entry : map.entrySet()) {
            String key = String.valueOf(entry.getKey());
            BigDecimal value = decimal(entry.getValue());
            if (!List.of("1", "2", "3", "4", "5").contains(key) || value == null
                    || value.compareTo(BigDecimal.ZERO) < 0 || value.compareTo(new BigDecimal("100")) > 0) {
                errors.add("anchorLevelScores 仅允许键 1–5 且分值在 0–100 之间: " + key);
            }
        }
    }

    private static void validateNonNegativeMap(Object raw, String field, List<String> errors) {
        if (raw == null) {
            return;
        }
        if (!(raw instanceof Map<?, ?> map)) {
            errors.add(field + " 必须为对象");
            return;
        }
        for (Map.Entry<?, ?> entry : map.entrySet()) {
            BigDecimal value = decimal(entry.getValue());
            if (value == null || value.compareTo(BigDecimal.ZERO) < 0) {
                errors.add(field + "." + entry.getKey() + " 必须为非负数字");
            }
        }
    }

    private static void validatePhrases(Object raw, List<String> errors) {
        if (raw == null) {
            return;
        }
        if (!(raw instanceof List<?> list) || list.isEmpty()) {
            errors.add("forbiddenLabelPhrases 必须为非空数组");
            return;
        }
        for (Object item : list) {
            if (!(item instanceof String text) || text.isBlank()) {
                errors.add("forbiddenLabelPhrases 元素必须为非空字符串");
                break;
            }
        }
    }

    private static void validateDevGate(Map<String, Object> config, List<String> errors) {
        for (String key : List.of("minOfficialEvals", "minProjects")) {
            if (!config.containsKey(key)) {
                continue;
            }
            BigDecimal value = decimal(config.get(key));
            if (value == null || value.stripTrailingZeros().scale() > 0
                    || value.compareTo(BigDecimal.ZERO) < 0 || value.compareTo(new BigDecimal("20")) > 0) {
                errors.add(key + " 必须为 0–20 的整数");
            }
        }
        if (!config.containsKey("minOfficialEvals") && !config.containsKey("minProjects")) {
            errors.add("DEV_GATE 至少配置 minOfficialEvals 或 minProjects");
        }
        validatePhrases(config.get("forbiddenLabelPhrases"), errors);
    }

    @SuppressWarnings("unchecked")
    private static void validateInventory(Map<String, Object> config, List<String> errors) {
        Map<Object, Object> merged = new java.util.LinkedHashMap<>();
        if (config.get("inventory") instanceof Map<?, ?> nested) {
            merged.putAll(nested);
        }
        for (Map.Entry<String, Object> entry : config.entrySet()) {
            if (entry.getKey().matches("R\\d{2}_.+")) {
                merged.put(entry.getKey(), entry.getValue());
            }
        }
        if (merged.isEmpty()) {
            errors.add("INVENTORY 配置需包含 R01... 顶层规则键或 inventory 对象");
            return;
        }
        for (Map.Entry<Object, Object> entry : merged.entrySet()) {
            String code = String.valueOf(entry.getKey());
            if (!(entry.getValue() instanceof Map<?, ?> ruleRaw)) {
                errors.add(code + " 规则配置必须为对象");
                continue;
            }
            Map<String, Object> rule = (Map<String, Object>) ruleRaw;
            Object severity = rule.get("severity");
            if (severity != null && (! (severity instanceof String s) || !SEVERITIES.contains(s))) {
                errors.add(code + ".severity 仅允许 BLOCKER/WARNING/INFO");
            }
            String sevText = severity instanceof String s ? s : "";
            if (code.matches("R0[1-4]_.*") && "INFO".equals(sevText)) {
                errors.add(code + " 属于结构完整性核心规则，严重级不可降为 INFO");
            }
            Object enabled = rule.get("enabled");
            if (enabled != null && !(enabled instanceof Boolean)) {
                errors.add(code + ".enabled 必须为布尔值");
            }
            Object paramsRaw = rule.get("params");
            if (paramsRaw == null) {
                continue;
            }
            if (!(paramsRaw instanceof Map<?, ?> params)) {
                errors.add(code + ".params 必须为对象");
                continue;
            }
            for (Map.Entry<?, ?> p : params.entrySet()) {
                String key = String.valueOf(p.getKey());
                if (key.toLowerCase(java.util.Locale.ROOT).endsWith("pct")) {
                    BigDecimal value = decimal(p.getValue());
                    if (value == null || value.compareTo(BigDecimal.ZERO) < 0
                            || value.compareTo(new BigDecimal("100")) > 0) {
                        errors.add(code + "." + key + " 比例阈值必须在 0–100 之间");
                    }
                }
            }
            if ("R07_RATIO_OUT_OF_RANGE".equals(code)) {
                for (String prefix : List.of("highPotential", "perfAboveA")) {
                    BigDecimal min = decimal(params.get(prefix + "MinPct"));
                    BigDecimal max = params.containsKey(prefix + "MaxPct") ? decimal(params.get(prefix + "MaxPct"))
                            : BigDecimal.valueOf("highPotential".equals(prefix) ? 20 : 30);
                    if (min != null && max != null && min.compareTo(max) > 0) {
                        errors.add(code + "." + prefix + "MinPct 不得高于 " + prefix + "MaxPct");
                    }
                }
            }
            BigDecimal inversion = decimal(((Map<String, Object>) paramsRaw).get("inversionMaxRatio"));
            if (((Map<String, Object>) paramsRaw).containsKey("inversionMaxRatio")
                    && (inversion == null || inversion.compareTo(BigDecimal.ONE) < 0)) {
                errors.add(code + ".inversionMaxRatio 必须为不小于 1 的数字");
            }
        }
    }

    public static BigDecimal decimal(Object value) {
        if (value instanceof BigDecimal bd) {
            return bd;
        }
        if (value instanceof Number number) {
            return new BigDecimal(number.toString());
        }
        if (value instanceof String text && !text.isBlank()) {
            try {
                return new BigDecimal(text.trim());
            } catch (NumberFormatException ignored) {
                return null;
            }
        }
        return null;
    }
}
