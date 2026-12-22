package com.zhipinyuntu.talent.kb;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.zhipinyuntu.talent.rulecfg.DefaultRuleConfigs;
import com.zhipinyuntu.talent.rulecfg.RuleConfigValidator;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

/**
 * 知识包发布校验器（PRD §5.1.2 + 契约 §1.1）。返回全部错误明细，供详情预览或拼接 43011 message。
 */
@Component
public class KbPublishValidator {

    private static final Set<String> KB_TYPES = Set.of(
            "COMPETENCY", "STAR_METHOD", "ANCHOR", "ATTRACTION", "DEV_MEASURE");
    private static final Set<String> ACTION_TYPES = Set.of(
            "TRAINING", "ROTATION", "PROJECT_STRETCH", "MENTORING");
    private static final Set<String> STAR_STAGES = Set.of("S", "T", "A", "R", "MIXED");

    private final ObjectMapper objectMapper;

    public KbPublishValidator(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    public static boolean isValidKbType(String kbType) {
        return kbType != null && KB_TYPES.contains(kbType);
    }

    /**
     * @param allItems    包内条目（本方法内部过滤 enabled=true 作为正式识人候选）
     * @param coachConfig 当前 active 的 COACH_SCORE config_json（可为 null，此时报缺少评分配置）
     */
    public List<String> validate(List<KbRepository.ItemRow> allItems, Map<String, Object> coachConfig) {
        List<String> errors = new ArrayList<>();
        List<KbRepository.ItemRow> enabled = allItems == null ? List.of()
                : allItems.stream().filter(KbRepository.ItemRow::enabled).toList();

        Set<String> seenCodes = new HashSet<>();
        int competencyCount = 0;
        int anchorCount = 0;
        Set<String> anchorDimensions = new HashSet<>();

        for (KbRepository.ItemRow item : enabled) {
            if (!seenCodes.add(item.itemCode())) {
                errors.add("知识条目编码重复: " + item.itemCode());
            }
            if (!isValidKbType(item.kbType())) {
                errors.add("条目 " + item.itemCode() + " kbType 不合法: " + item.kbType());
                continue;
            }
            if (isBlank(item.title()) || isBlank(item.content())) {
                errors.add("条目 " + item.itemCode() + " 标题或正文 content 不能为空");
            }

            Map<String, Object> structured = parseObject(item.structuredJson());
            if (Boolean.TRUE.equals(structured.get("needsStructuredFill"))) {
                errors.add("条目 " + item.itemCode() + " 仍标记 needsStructuredFill，需补齐结构化字段");
            }

            switch (item.kbType()) {
                case "COMPETENCY" -> {
                    competencyCount++;
                    String dim = dimensionCode(item, structured);
                    if (isBlank(dim)) {
                        errors.add("COMPETENCY 条目 " + item.itemCode() + " 缺少非空 dimensionCode");
                    }
                }
                case "ANCHOR" -> {
                    anchorCount++;
                    String dim = dimensionCode(item, structured);
                    if (isBlank(dim)) {
                        errors.add("ANCHOR 条目 " + item.itemCode() + " 缺少非空 dimensionCode");
                    } else {
                        anchorDimensions.add(dim);
                    }
                    Map<Integer, String> levels = extractLevels(structured.get("levels"));
                    if (!hasCompleteLevels(levels)) {
                        errors.add("ANCHOR 条目 " + item.itemCode() + " 的 structured.levels 必须完整覆盖 1–5 级且描述非空");
                    }
                }
                case "STAR_METHOD" -> validateStar(item, structured, errors);
                case "DEV_MEASURE" -> validateMeasure(item, structured, errors);
                case "ATTRACTION" -> validateAttraction(item, structured, errors);
                default -> {
                }
            }
        }

        if (competencyCount == 0) {
            errors.add("知识包至少需要 1 条已启用的 COMPETENCY 岗位胜任条目");
        }
        if (anchorCount == 0) {
            errors.add("知识包至少需要 1 条已启用的 ANCHOR 评价锚点条目");
        }

        Set<String> scoringDimensions = new LinkedHashSet<>();
        if (coachConfig != null && coachConfig.get("weights") instanceof Map<?, ?> weights && !weights.isEmpty()) {
            for (Object key : weights.keySet()) {
                scoringDimensions.add(String.valueOf(key));
            }
            validateCoachWeights(coachConfig.get("weights"), errors);
        } else {
            scoringDimensions.addAll(DefaultRuleConfigs.COACH_DIMENSIONS);
            errors.add("缺少已发布生效的 COACH_SCORE 评分权重配置");
        }
        for (String dim : scoringDimensions) {
            if (!anchorDimensions.contains(dim)) {
                errors.add("评分维度 " + dim + " 缺少对应的 ANCHOR 评价锚点条目");
            }
        }
        return errors;
    }

    private void validateCoachWeights(Object rawWeights, List<String> errors) {
        if (!(rawWeights instanceof Map<?, ?> weights)) {
            errors.add("COACH_SCORE.weights 配置格式不正确");
            return;
        }
        BigDecimal sum = BigDecimal.ZERO;
        for (String dim : DefaultRuleConfigs.COACH_DIMENSIONS) {
            BigDecimal value = RuleConfigValidator.decimal(weights.get(dim));
            if (value == null || value.compareTo(BigDecimal.ZERO) < 0) {
                errors.add("COACH_SCORE 维度权重缺失或非法: " + dim);
            } else {
                sum = sum.add(value);
            }
        }
        if (sum.subtract(new BigDecimal("100")).abs().compareTo(new BigDecimal("0.01")) > 0) {
            errors.add("COACH_SCORE 5 个维度权重合计必须等于 100，当前为 " + sum.stripTrailingZeros().toPlainString());
        }
    }

    private void validateStar(KbRepository.ItemRow item, Map<String, Object> structured, List<String> errors) {
        Object keywordsRaw = structured.get("triggerKeywords");
        if (!(keywordsRaw instanceof List<?> keywords) || keywords.isEmpty()) {
            errors.add("STAR_METHOD 条目 " + item.itemCode() + " 的 triggerKeywords 必须为非空数组");
        } else {
            for (Object kw : keywords) {
                if (!(kw instanceof String regex) || regex.isBlank()) {
                    errors.add("STAR_METHOD 条目 " + item.itemCode() + " 的 triggerKeywords 含空值");
                    continue;
                }
                try {
                    Pattern.compile(regex);
                } catch (PatternSyntaxException ex) {
                    errors.add("STAR_METHOD 条目 " + item.itemCode() + " 存在非法正则: " + regex);
                }
            }
        }
        Object stage = structured.get("stage");
        if (stage != null && (! (stage instanceof String s) || !STAR_STAGES.contains(s))) {
            errors.add("STAR_METHOD 条目 " + item.itemCode() + " 的 stage 必须为 S/T/A/R/MIXED");
        }
    }

    private void validateMeasure(KbRepository.ItemRow item, Map<String, Object> structured, List<String> errors) {
        Object action = structured.get("actionType");
        if (!(action instanceof String s) || !ACTION_TYPES.contains(s)) {
            errors.add("DEV_MEASURE 条目 " + item.itemCode() + " 的 actionType 必须为 TRAINING/ROTATION/PROJECT_STRETCH/MENTORING");
        }
        Object dims = structured.get("targetDimensions");
        if (!(dims instanceof List<?> list) || list.isEmpty()
                || list.stream().anyMatch(v -> !(v instanceof String text) || text.isBlank())) {
            errors.add("DEV_MEASURE 条目 " + item.itemCode() + " 的 targetDimensions 必须为非空字符串数组");
        }
    }

    private void validateAttraction(KbRepository.ItemRow item, Map<String, Object> structured, List<String> errors) {
        Object forbidden = structured.get("forbiddenPromises");
        if (forbidden == null) {
            return;
        }
        if (!(forbidden instanceof List<?> list)) {
            errors.add("ATTRACTION 条目 " + item.itemCode() + " 的 forbiddenPromises 必须为数组");
            return;
        }
        for (Object entry : list) {
            if (!(entry instanceof String text) || text.isBlank()) {
                errors.add("ATTRACTION 条目 " + item.itemCode() + " 的 forbiddenPromises 含空值");
                continue;
            }
            try {
                Pattern.compile(text);
            } catch (PatternSyntaxException ex) {
                errors.add("ATTRACTION 条目 " + item.itemCode() + " 的 forbiddenPromises 正则非法: " + text);
            }
        }
    }

    private String dimensionCode(KbRepository.ItemRow item, Map<String, Object> structured) {
        Object fromStructured = structured.get("dimensionCode");
        if (fromStructured instanceof String s && !s.isBlank()) {
            return s.trim();
        }
        return item.dimensionCode() == null ? null : item.dimensionCode().trim();
    }

    /**
     * 兼容标准数组 [{level,label,behaviorDesc}]，同时兼容 {"1":"..."} 映射或纯文本 5 元素数组。
     */
    public static Map<Integer, String> extractLevels(Object raw) {
        Map<Integer, String> result = new HashMap<>();
        if (raw instanceof Map<?, ?> map) {
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                Integer level = parseInt(entry.getKey());
                if (level != null) {
                    result.merge(level, descText(entry.getValue()), (a, b) -> a);
                }
            }
        } else if (raw instanceof List<?> list) {
            for (int i = 0; i < list.size(); i++) {
                Object element = list.get(i);
                Integer level = null;
                if (element instanceof Map<?, ?> map) {
                    level = parseInt(map.get("level"));
                    if (level == null) {
                        level = i + 1;
                    }
                    result.put(level, descText(map));
                } else {
                    level = i + 1;
                    result.put(level, descText(element));
                }
            }
        }
        return result;
    }

    private static boolean hasCompleteLevels(Map<Integer, String> levels) {
        if (levels.size() != 5 || !levels.keySet().equals(Set.of(1, 2, 3, 4, 5))) {
            return false;
        }
        for (int level = 1; level <= 5; level++) {
            if (isBlank(levels.get(level))) {
                return false;
            }
        }
        return true;
    }

    private static String descText(Object raw) {
        if (raw instanceof Map<?, ?> map) {
            Object desc = map.get("behaviorDesc");
            if (desc != null && !String.valueOf(desc).isBlank()) {
                return String.valueOf(desc).trim();
            }
            Object label = map.get("label");
            return label == null ? "" : String.valueOf(label).trim();
        }
        return raw == null ? "" : String.valueOf(raw).trim();
    }

    private static Integer parseInt(Object raw) {
        if (raw instanceof Number n) {
            return n.intValue();
        }
        if (raw != null) {
            try {
                return Integer.parseInt(String.valueOf(raw).trim());
            } catch (NumberFormatException ignored) {
                return null;
            }
        }
        return null;
    }

    private Map<String, Object> parseObject(String json) {
        if (json == null || json.isBlank()) {
            return Map.of();
        }
        try {
            Map<String, Object> parsed = objectMapper.readValue(json, new TypeReference<Map<String, Object>>() { });
            return parsed == null ? Map.of() : parsed;
        } catch (Exception ex) {
            return Map.of();
        }
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }
}
