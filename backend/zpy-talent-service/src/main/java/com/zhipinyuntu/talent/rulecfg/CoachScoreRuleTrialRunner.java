package com.zhipinyuntu.talent.rulecfg;

import com.zhipinyuntu.talent.ruleapi.RuleTrialRunner;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * COACH_SCORE 参数试算器：纯内存计算，绝不写任何数据库表。
 * 支持调用方通过 trial-run 请求体 sampleInput.checkpoints 传入假设考察点试算。
 */
@Component
public class CoachScoreRuleTrialRunner implements RuleTrialRunner {

    @Override
    public String ruleSet() {
        return "COACH_SCORE";
    }

    @Override
    public Map<String, Object> trialRun(long companyId, long batchId, Map<String, Object> configJson) {
        Map<String, Object> config = configJson == null ? DefaultRuleConfigs.coachScore() : RuleConfigValidator.coachFields(configJson);
        Map<String, Object> defaults = DefaultRuleConfigs.coachScore();
        Map<String, Object> weights = mapOrDefault(config.get("weights"), defaults.get("weights"));
        Map<String, Object> names = mapOrDefault(config.get("dimensionNames"), defaults.get("dimensionNames"));
        Map<String, Object> anchorScores = mapOrDefault(config.get("anchorLevelScores"), defaults.get("anchorLevelScores"));
        Map<String, Object> deductions = mapOrDefault(config.get("dimensionDeductions"), Map.of());

        List<Map<String, Object>> checkpoints = extractCheckpoints(config);
        BigDecimal weightSum = BigDecimal.ZERO;
        List<Map<String, Object>> dimensionResults = new ArrayList<>();

        for (String dim : DefaultRuleConfigs.COACH_DIMENSIONS) {
            BigDecimal dimWeight = nonNegative(weights.get(dim), BigDecimal.ZERO);
            weightSum = weightSum.add(dimWeight);

            List<Map<String, Object>> dimItems = new ArrayList<>();
            for (Map<String, Object> cp : checkpoints) {
                if (dim.equals(String.valueOf(cp.get("dimensionCode")))) {
                    dimItems.add(cp);
                }
            }

            BigDecimal weightedScore = BigDecimal.ZERO;
            BigDecimal weightInDimSum = BigDecimal.ZERO;
            for (Map<String, Object> item : dimItems) {
                BigDecimal w = nonNegative(item.get("weightInDimension") != null
                        ? item.get("weightInDimension") : item.get("weight"), BigDecimal.ONE);
                BigDecimal score = itemScore(item, anchorScores);
                weightedScore = weightedScore.add(score.multiply(w));
                weightInDimSum = weightInDimSum.add(w);
            }
            BigDecimal raw = weightInDimSum.compareTo(BigDecimal.ZERO) == 0
                    ? BigDecimal.ZERO.setScale(1, RoundingMode.HALF_UP)
                    : weightedScore.divide(weightInDimSum, 1, RoundingMode.HALF_UP);
            BigDecimal deduction = nonNegative(deductions.get(dim), BigDecimal.ZERO);
            BigDecimal adjusted = raw.subtract(deduction).max(BigDecimal.ZERO).setScale(1, RoundingMode.HALF_UP);

            Map<String, Object> dimResult = new LinkedHashMap<>();
            dimResult.put("dimensionCode", dim);
            dimResult.put("dimensionName", names.getOrDefault(dim, dim));
            dimResult.put("weight", dimWeight.stripTrailingZeros().doubleValue());
            dimResult.put("rawScore", raw.doubleValue());
            dimResult.put("adjustedScore", adjusted.doubleValue());
            dimResult.put("checkpointCount", dimItems.size());
            dimResult.put("deduction", deduction.stripTrailingZeros().doubleValue());
            dimensionResults.add(dimResult);
        }

        BigDecimal overall = BigDecimal.ZERO.setScale(1, RoundingMode.HALF_UP);
        if (weightSum.compareTo(BigDecimal.ZERO) > 0) {
            BigDecimal weightedSum = BigDecimal.ZERO;
            for (Map<String, Object> dimResult : dimensionResults) {
                BigDecimal w = BigDecimal.valueOf(((Number) dimResult.get("weight")).doubleValue());
                BigDecimal adjusted = BigDecimal.valueOf(((Number) dimResult.get("adjustedScore")).doubleValue());
                weightedSum = weightedSum.add(w.multiply(adjusted));
            }
            overall = weightedSum.divide(weightSum, 1, RoundingMode.HALF_UP);
        }

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("ruleSet", "COACH_SCORE");
        result.put("companyId", companyId);
        result.put("batchId", batchId > 0 ? batchId : null);
        result.put("persisted", false);
        result.put("weightSum", weightSum.stripTrailingZeros().doubleValue());
        result.put("overallScore", overall.doubleValue());
        result.put("dimensionScores", dimensionResults);
        result.put("sampleCheckpointCount", checkpoints.size());
        result.put("note", "参数试算结果，未写入任何业务表；正式报告按锁定知识包与规则快照计算");
        return result;
    }

    private List<Map<String, Object>> extractCheckpoints(Map<String, Object> config) {
        Object candidate = null;
        if (config.get("trialInput") instanceof Map<?, ?> trialInput) {
            candidate = trialInput.get("checkpoints");
        }
        if (candidate == null) {
            candidate = config.get("sampleCheckpoints");
        }
        List<Map<String, Object>> result = new ArrayList<>();
        if (candidate instanceof List<?> list) {
            for (Object element : list) {
                if (element instanceof Map<?, ?> raw) {
                    Map<String, Object> row = new LinkedHashMap<>();
                    for (Map.Entry<?, ?> e : raw.entrySet()) {
                        row.put(String.valueOf(e.getKey()), e.getValue());
                    }
                    result.add(row);
                }
            }
        }
        if (!result.isEmpty()) {
            return result;
        }
        // 默认演示试算样本：5 个维度各 1 个代表性考察点。
        int[] levels = {4, 3, 4, 3, 4};
        String[] dims = DefaultRuleConfigs.COACH_DIMENSIONS.toArray(new String[0]);
        for (int i = 0; i < dims.length; i++) {
            Map<String, Object> cp = new LinkedHashMap<>();
            cp.put("dimensionCode", dims[i]);
            cp.put("coverageStatus", i == 1 ? "PROBED" : "EVIDENCED");
            cp.put("anchorLevel", levels[i]);
            result.add(cp);
        }
        return result;
    }

    private BigDecimal itemScore(Map<String, Object> item, Map<String, Object> anchorScores) {
        String status = String.valueOf(item.getOrDefault("coverageStatus", "PROBED"));
        if ("MISSING".equals(status)) {
            return BigDecimal.ZERO;
        }
        int level = 3;
        Object rawLevel = item.get("anchorLevel");
        if (rawLevel instanceof Number n) {
            level = n.intValue();
        } else if (rawLevel != null) {
            try {
                level = Integer.parseInt(String.valueOf(rawLevel).trim());
            } catch (NumberFormatException ignored) {
                level = 3;
            }
        }
        level = Math.max(1, Math.min(5, level));
        return nonNegative(anchorScores.get(String.valueOf(level)), BigDecimal.valueOf(level * 20L));
    }

    private static BigDecimal nonNegative(Object raw, BigDecimal fallback) {
        BigDecimal value = RuleConfigValidator.decimal(raw);
        return value == null || value.compareTo(BigDecimal.ZERO) < 0 ? fallback : value;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> mapOrDefault(Object raw, Object fallback) {
        if (raw instanceof Map<?, ?> map) {
            Map<String, Object> copy = new LinkedHashMap<>();
            for (Map.Entry<?, ?> e : map.entrySet()) {
                copy.put(String.valueOf(e.getKey()), e.getValue());
            }
            return copy;
        }
        return fallback instanceof Map<?, ?> map ? (Map<String, Object>) map : Map.of();
    }
}
