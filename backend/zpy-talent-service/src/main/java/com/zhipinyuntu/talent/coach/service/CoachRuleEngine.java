package com.zhipinyuntu.talent.coach.service;

import com.zhipinyuntu.common.error.BizException;
import com.zhipinyuntu.common.error.CommonErrorCode;
import com.zhipinyuntu.talent.rulecfg.RuleConfigValidator;
import com.zhipinyuntu.talent.coach.CoachConstants;
import com.zhipinyuntu.talent.coach.JsonSupport;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

/**
 * 对练确定性规则引擎（纯 Java，0 LLM）：触发解锁、物理裁剪、合规检测、ruleMetrics、加权总分复算、锚点映射。
 */
@Component
public class CoachRuleEngine {

    // ------------------------------------------------------------------
    // 触发标签匹配与解锁
    // ------------------------------------------------------------------

    public static final String MATCHER_VERSION = "star-clause-4";
    private static final Pattern PAUSE = Pattern.compile(
            "^(?:请|我们|咱们|这次|这里)*(?:先不|暂不|暂时不|不用|不必|别|不再)(?:聊|谈|说|提|问|讨论|介绍|展开|回答|考虑|看)"
            + "|^(?:等会|待会|稍后|下一轮|以后|下次|一会儿).{0,8}(?:再|我来|我们来)"
            + "|(?:还有|剩下?|需要)(?:多少|几)(?:分钟|时间|道题|个问题).{0,8}(?:面试|聊|休息|交流|提问|结束|收尾|到点)"
            + "|^(?:我|我们|由我|让我)(?:先|来|想|会|再)*(?:介绍|说一下|讲)");
    private static final Pattern CONTEXT = Pattern.compile(
            "(?:最初|当初|当时).{0,8}(?:为何|缘何|为什么)|(?:处于|正值).{0,6}(?:阶段|时期|环境)");
    private static final Pattern TARGET = Pattern.compile("验收标准|交付标准|预期(?:值|目标|标准|指标)|(?:原本|最初|之前|当初)预期|约定|计划达到|考核要求|初始目标");
    private static final Pattern EXPECTED_CHANGE = Pattern.compile(
            "(?:预期|预计|计划|目标|期望)(?:是|要|能|将|可以|能够|需要|会|有望|希望|达到|把.{1,8}){0,3}"
            + "(?:提升|提高|缩短|改善|增加|增长|降低|下降|减少|变化|上升)");
    private static final Pattern ACTION = Pattern.compile(
            "你(?:是)?(?:如何|怎样|怎么|做了哪些)(?!看|想|评价|理解|认为)|你.{0,5}(?:亲手|亲自|独立|亲身)|哪些.{0,12}由你");
    private static final Pattern OUTCOME = Pattern.compile(
            "上线后|改造后|实际(?:达到|完成|值|效果)|(?:指标|业绩|任务).{0,5}完成(?:了|率|多少|情况)|变化|(?:降|升|减|增)(?:到|至|了)|缩短|改善|提升|最终|结果|成效|效果");

    public List<String> matchTriggerTags(String text, Map<String, List<Pattern>> extraPatterns) {
        if (text == null || text.isBlank()) return List.of();
        Set<String> hits = new LinkedHashSet<>();
        for (String part : text.split("[。！？；!?;，,\\n]+")) {
            String clause = part.strip();
            if (clause.isBlank() || PAUSE.matcher(clause).find()) continue;
            List<String> tags = candidateTags(clause, extraPatterns);
            // Remove only the prospective change. A second, actual outcome can occur in the same clause.
            var expectation = EXPECTED_CHANGE.matcher(clause);
            boolean prospective = expectation.find();
            boolean outcome = OUTCOME.matcher(prospective ? expectation.replaceAll("") : clause).find();
            boolean target = prospective || TARGET.matcher(clause).find();
            if (clause.matches(".*(?:为什么|为何).{0,5}(?:选择|选用|选了|决定选|采用).*")) tags.add("TRADEOFF");
            if (CONTEXT.matcher(clause).find() && !tags.contains("TRADEOFF")) tags.add("S_BACKGROUND");
            if (ACTION.matcher(clause).find()) tags.add("A_PERSONAL_ACTION");
            if (target) tags.add("T_GOAL");
            if (outcome) tags.add("R_QUANTIFIED_RESULT");
            // A target KPI describes the assignment. It does not reveal the result.
            if (!outcome && (target || tags.contains("T_GOAL") || clause.matches(".*(?:指标|验收).*"))) {
                tags.remove("R_QUANTIFIED_RESULT");
            }
            if (outcome && clause.contains("指标") && !target && !clause.contains("目标")) tags.remove("T_GOAL");
            // A bare noun is ambiguous. A follow-up about a KPI asks for the goal only.
            if (clause.matches("(?:多少|指标|团队|介绍一下|多少呢|多少啊)")) continue;
            hits.addAll(tags);
        }
        return CoachConstants.TRIGGER_TAGS.stream().filter(hits::contains).toList();
    }

    private List<String> candidateTags(String text, Map<String, List<Pattern>> extraPatterns) {
        List<String> matched = new ArrayList<>();
        if (text == null || text.isBlank()) {
            return matched;
        }
        for (String tag : CoachConstants.TRIGGER_TAGS) {
            Pattern base = CoachConstants.TRIGGER_PATTERNS.get(tag);
            boolean hit = base != null && base.matcher(text).find();
            if (!hit && extraPatterns != null) {
                List<Pattern> extra = extraPatterns.get(tag);
                if (extra != null) {
                    for (Pattern p : extra) {
                        if (p != null && p.matcher(text).find()) {
                            hit = true;
                            break;
                        }
                    }
                }
            }
            if (hit) {
                matched.add(tag);
            }
        }
        return matched;
    }

    public List<String> starStageHitsFromTags(List<String> tags) {
        Set<String> stages = new LinkedHashSet<>();
        for (String tag : tags) {
            String stage = CoachConstants.TAG_TO_STAR_STAGE.get(tag);
            if (stage != null) {
                stages.add(stage);
            }
        }
        List<String> out = new ArrayList<>();
        for (String s : List.of("S", "T", "A", "R")) {
            if (stages.contains(s)) {
                out.add(s);
            }
        }
        return out;
    }

    /** 本轮新解锁（此前未解锁）的层，保持 hiddenLayers 顺序。 */
    public List<Map<String, Object>> findNewlyUnlockedLayers(List<Map<String, Object>> hiddenLayers,
                                                            Set<String> previouslyUnlocked,
                                                            List<String> matchedTags) {
        Set<String> tagSet = new LinkedHashSet<>(matchedTags);
        List<Map<String, Object>> out = new ArrayList<>();
        if (hiddenLayers == null) {
            return out;
        }
        for (Map<String, Object> layer : hiddenLayers) {
            String factKey = JsonSupport.textOrNull(layer.get("factKey"));
            if (factKey == null || (previouslyUnlocked != null && previouslyUnlocked.contains(factKey))) {
                continue;
            }
            List<String> layerTags = JsonSupport.toStringList(layer.get("triggerTags"));
            boolean hit = false;
            for (String lt : layerTags) {
                String normalized = "TRADEOFF_DECISION".equals(lt) ? "TRADEOFF" : lt;
                if (tagSet.contains(lt) || tagSet.contains(normalized)) {
                    hit = true;
                    break;
                }
            }
            if (hit) {
                out.add(layer);
            }
        }
        return out;
    }

    public Set<String> mergeUnlockedFactKeys(Set<String> previous, List<Map<String, Object>> hiddenLayers,
                                             List<Map<String, Object>> newlyUnlocked) {
        Set<String> out = new LinkedHashSet<>();
        if (hiddenLayers != null) {
            for (Map<String, Object> layer : hiddenLayers) {
                String fk = JsonSupport.textOrNull(layer.get("factKey"));
                if (fk != null && ((previous != null && previous.contains(fk)) || containsFactKey(newlyUnlocked, fk))) {
                    out.add(fk);
                }
            }
        }
        if (previous != null) {
            out.addAll(previous);
        }
        for (Map<String, Object> l : newlyUnlocked) {
            String fk = JsonSupport.textOrNull(l.get("factKey"));
            if (fk != null) {
                out.add(fk);
            }
        }
        return out;
    }

    /** 物理裁剪：只把 unlockedFactKeys 内的层投影为 {factKey, triggerTags, layerText}。 */
    public List<Map<String, Object>> unlockedLayersForAi(List<Map<String, Object>> hiddenLayers,
                                                         Set<String> unlockedFactKeys) {
        List<Map<String, Object>> out = new ArrayList<>();
        if (hiddenLayers == null || unlockedFactKeys == null) {
            return out;
        }
        for (Map<String, Object> layer : hiddenLayers) {
            String factKey = JsonSupport.textOrNull(layer.get("factKey"));
            if (factKey != null && unlockedFactKeys.contains(factKey)) {
                Map<String, Object> trimmed = new LinkedHashMap<>();
                trimmed.put("factKey", factKey);
                trimmed.put("triggerTags", JsonSupport.toStringList(layer.get("triggerTags")));
                trimmed.put("layerText", layer.get("layerText"));
                out.add(trimmed);
            }
        }
        return out;
    }

    // ------------------------------------------------------------------
    // 合规敏感提问与过度承诺检测
    // ------------------------------------------------------------------

    public ComplianceResult detectCompliance(String text, List<String> userSensitiveWords,
                                             List<String> forbiddenPromises) {
        List<String> complianceHits = new ArrayList<>();
        List<String> userRiskHits = new ArrayList<>();
        int sensitiveCount = 0;
        if (text != null) {
            for (Map.Entry<String, String> e : CoachConstants.SENSITIVE_QUESTION_REGEX.entrySet()) {
                if (Pattern.compile(e.getValue()).matcher(text).find()) {
                    complianceHits.add("敏感提问：" + e.getKey());
                    sensitiveCount++;
                }
            }
            if (userSensitiveWords != null) {
                for (String word : userSensitiveWords) {
                    if (word != null && word.trim().length() >= 2 && text.contains(word.trim())) {
                        String w = word.trim();
                        if (!userRiskHits.contains(w)) {
                            userRiskHits.add(w);
                        }
                    }
                }
            }
        }
        int promiseCount = 0;
        List<String> promiseList = (forbiddenPromises == null || forbiddenPromises.isEmpty())
                ? CoachConstants.DEFAULT_FORBIDDEN_PROMISES : forbiddenPromises;
        if (text != null) {
            for (String p : promiseList) {
                if (p == null || p.isBlank()) {
                    continue;
                }
                try {
                    if (Pattern.compile(p, Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE).matcher(text).find()) {
                        promiseCount++;
                        if (!complianceHits.contains("过度承诺风险")) {
                            complianceHits.add("过度承诺风险");
                        }
                    }
                } catch (PatternSyntaxException ex) {
                    if (text.contains(p)) {
                        promiseCount++;
                        if (!complianceHits.contains("过度承诺风险")) {
                            complianceHits.add("过度承诺风险");
                        }
                    }
                }
            }
        }
        return new ComplianceResult(complianceHits, sensitiveCount, promiseCount, userRiskHits);
    }

    public record ComplianceResult(List<String> complianceHits, int sensitiveHitCount,
                                   int promiseHitCount, List<String> userRiskHits) {
    }

    // ------------------------------------------------------------------
    // ruleMetrics 与加权公式
    // ------------------------------------------------------------------

    public Map<String, Object> computeRuleMetrics(List<Map<String, Object>> turns,
                                                  int deductionPerSensitive, int deductionPerPromise) {
        List<Map<String, Object>> safeTurns = turns == null ? List.of() : turns;
        int total = safeTurns.size();
        int charCount = 0;
        int openCount = 0;
        int closedCount = 0;
        int multiQuestion = 0;
        int sensitiveCount = 0;
        int promiseCount = 0;
        int candidateQuestionCount = 0;
        List<Map<String, Object>> complianceFindings = new ArrayList<>();
        List<Map<String, Object>> candidateQuestions = new ArrayList<>();
        Map<String, Integer> ruleTagCounts = new LinkedHashMap<>();
        for (String tag : CoachConstants.TRIGGER_TAGS) {
            ruleTagCounts.put(tag, 0);
        }
        Map<String, Integer> starStageCounts = new LinkedHashMap<>();
        starStageCounts.put("S", 0);
        starStageCounts.put("T", 0);
        starStageCounts.put("A", 0);
        starStageCounts.put("R", 0);

        for (Map<String, Object> turn : safeTurns) {
            String text = JsonSupport.textOrNull(turn.get("text"));
            String t = text == null ? "" : text;
            charCount += t.length();
            if (isClosedQuestion(t)) {
                closedCount++;
            } else if (isOpenQuestion(t)) {
                openCount++;
            }
            long qMarks = t.chars().filter(c -> c == '?' || c == '？').count();
            if (qMarks >= 2 || (countChineseClauses(t) >= 3 && t.contains("吗"))) {
                multiQuestion++;
            }
            List<String> tags = JsonSupport.toStringList(turn.get("ruleTags"));
            for (String tag : tags) {
                ruleTagCounts.computeIfPresent(tag, (k, v) -> v + 1);
                String st = CoachConstants.TAG_TO_STAR_STAGE.get(tag);
                if (st != null) {
                    starStageCounts.computeIfPresent(st, (k, v) -> v + 1);
                }
            }
            List<String> hits = JsonSupport.toStringList(turn.get("complianceHits"));
            int sInTurn = 0;
            boolean promiseInTurn = false;
            for (String h : hits) {
                if (h.startsWith("敏感提问")) {
                    sInTurn++;
                } else if (h.startsWith("过度承诺")) {
                    promiseInTurn = true;
                }
            }
            if (sInTurn == 0 && turn.get("sensitiveHitCount") instanceof Number n) {
                sInTurn = n.intValue();
            }
            if (!promiseInTurn && turn.get("promiseHitCount") instanceof Number n && n.intValue() > 0) {
                promiseInTurn = true;
            }
            sensitiveCount += sInTurn;
            if (promiseInTurn) {
                promiseCount++;
            }
            if (!hits.isEmpty()) {
                Map<String, Object> f = new LinkedHashMap<>();
                f.put("turnNo", turn.get("turnNo"));
                f.put("hits", hits);
                complianceFindings.add(f);
            }
            String cq = JsonSupport.textOrNull(turn.get("candidateQuestion"));
            if (cq != null && !cq.isBlank()) {
                candidateQuestionCount++;
                Map<String, Object> q = new LinkedHashMap<>();
                q.put("turnNo", turn.get("turnNo"));
                q.put("question", cq);
                candidateQuestions.add(q);
            }
        }

        int rawDeduction = sensitiveCount * deductionPerSensitive + promiseCount * deductionPerPromise;
        int cappedDeduction = Math.min(100, Math.max(0, rawDeduction));
        Map<String, Object> deductionDetail = new LinkedHashMap<>();
        deductionDetail.put("sensitiveQuestionCount", sensitiveCount);
        deductionDetail.put("promiseViolationCount", promiseCount);
        deductionDetail.put("perSensitiveDeduction", deductionPerSensitive);
        deductionDetail.put("perPromiseDeduction", deductionPerPromise);
        deductionDetail.put("rawDeduction", rawDeduction);
        deductionDetail.put("cappedDeduction", cappedDeduction);

        Map<String, Object> deductions = new LinkedHashMap<>();
        for (String dim : CoachConstants.DIMENSION_CODES) {
            deductions.put(dim, dim.equals(CoachConstants.DIM_ATTRACTION_COMPLIANCE) ? cappedDeduction : 0);
        }

        Map<String, Object> metrics = new LinkedHashMap<>();
        metrics.put("turnCount", total);
        metrics.put("interviewerCharCount", charCount);
        metrics.put("openQuestionCount", openCount);
        metrics.put("closedQuestionCount", closedCount);
        metrics.put("otherQuestionCount", Math.max(0, total - openCount - closedCount));
        metrics.put("closedQuestionRatio", total == 0 ? 0.0
                : BigDecimal.valueOf(closedCount).divide(BigDecimal.valueOf(total), 2, RoundingMode.HALF_UP).doubleValue());
        metrics.put("multiQuestionTurnCount", multiQuestion);
        metrics.put("starTagCounts", ruleTagCounts);
        metrics.put("starStageCounts", starStageCounts);
        metrics.put("sensitiveQuestionCount", sensitiveCount);
        metrics.put("promiseViolationCount", promiseCount);
        metrics.put("complianceFindings", complianceFindings);
        metrics.put("candidateQuestionCount", candidateQuestionCount);
        metrics.put("candidateQuestions", candidateQuestions);
        metrics.put("complianceDeductionDetail", deductionDetail);
        metrics.put("dimensionDeductions", deductions);
        return metrics;
    }

    /** overallScore = Σ(adjustedScore*weight)/Σ(weight)，BigDecimal ROUND_HALF_UP 1 位小数。 */
    public BigDecimal computeOverallScore(List<Map<String, Object>> dimensionScores) {
        BigDecimal sumWeighted = BigDecimal.ZERO;
        BigDecimal sumWeight = BigDecimal.ZERO;
        if (dimensionScores != null) {
            for (Map<String, Object> d : dimensionScores) {
                BigDecimal adjusted = toBigDecimal(d.get("adjustedScore") != null
                        ? d.get("adjustedScore") : d.get("rawScore"));
                BigDecimal weight = toBigDecimal(d.get("weight"));
                sumWeighted = sumWeighted.add(adjusted.multiply(weight));
                sumWeight = sumWeight.add(weight);
            }
        }
        if (sumWeight.compareTo(BigDecimal.ZERO) <= 0) {
            return new BigDecimal("0.0");
        }
        BigDecimal result = sumWeighted.divide(sumWeight, 1, RoundingMode.HALF_UP);
        if (result.compareTo(BigDecimal.ZERO) < 0) {
            return new BigDecimal("0.0");
        }
        if (result.compareTo(new BigDecimal("100")) > 0) {
            return new BigDecimal("100.0");
        }
        return result;
    }

    public BigDecimal toBigDecimal(Object value) {
        if (value == null) {
            return BigDecimal.ZERO;
        }
        try {
            return new BigDecimal(String.valueOf(value).trim());
        } catch (NumberFormatException ex) {
            return BigDecimal.ZERO;
        }
    }

    // ------------------------------------------------------------------
    // Rubric / Anchor / RuleConfigSnapshot 构建
    // ------------------------------------------------------------------

    /** 从 ANCHOR 条目 structured.levels 提取各级文案并与默认 1–5 级描述合并。 */
    public Map<String, Map<String, String>> buildAnchorLevelsByDimension(List<Map<String, Object>> anchorItems) {
        Map<String, Map<String, String>> byDim = new LinkedHashMap<>();
        for (String dim : CoachConstants.DIMENSION_CODES) {
            byDim.put(dim, new LinkedHashMap<>(CoachConstants.DEFAULT_ANCHOR_LEVELS.get(dim)));
        }
        if (anchorItems != null) {
            for (Map<String, Object> item : anchorItems) {
                String dim = JsonSupport.textOrNull(item.get("dimensionCode"));
                if (dim == null || !byDim.containsKey(dim)) {
                    continue;
                }
                Map<String, Object> structured = JsonSupport.asMap(item.get("structured"));
                Object levelsObj = structured.get("levels");
                Map<String, String> extracted = extractLevels(levelsObj);
                byDim.get(dim).putAll(extracted);
            }
        }
        return byDim;
    }

    /**
     * 由 scenario_snapshot.expectedCheckpoints 构建 rubricItems，保证 5 个固定维度编码合法且每个维度至少 1 个考察点。
     */
    public List<Map<String, Object>> buildRubricItems(List<Map<String, Object>> expectedCheckpoints,
                                                      Map<String, Map<String, Object>> kbItemsByCode,
                                                      Map<String, Map<String, String>> anchorLevelsByDim) {
        List<Map<String, Object>> rubrics = new ArrayList<>();
        List<Map<String, Object>> checkpoints = expectedCheckpoints == null ? List.of() : expectedCheckpoints;
        Set<String> usedCodes = new LinkedHashSet<>();
        int idx = 1;
        for (Map<String, Object> cp : checkpoints) {
            String dim = normalizeDimensionCode(JsonSupport.textOrNull(cp.get("dimensionCode")), idx);
            String checkpointCode = JsonSupport.textOrDefault(cp.get("checkpointCode"), "CP_" + idx);
            if (!usedCodes.add(checkpointCode)) {
                checkpointCode = checkpointCode + "_" + idx;
                usedCodes.add(checkpointCode);
            }
            String label = JsonSupport.textOrDefault(cp.get("label"),
                    CoachConstants.DIMENSION_NAMES.getOrDefault(dim, dim));
            String itemCode = JsonSupport.textOrDefault(cp.get("itemCode"), checkpointCode);
            String content = JsonSupport.textOrNull(cp.get("content"));
            if (content == null || content.isBlank()) {
                Map<String, Object> kbItem = kbItemsByCode == null ? null : kbItemsByCode.get(itemCode);
                if (kbItem != null) {
                    content = JsonSupport.textOrDefault(kbItem.get("content"),
                            JsonSupport.textOrNull(kbItem.get("title")));
                }
            }
            if (content == null || content.isBlank()) {
                content = label + "：围绕候选人简历与岗位标准观察面试官提问表现。";
            }
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("checkpointCode", checkpointCode);
            item.put("dimensionCode", dim);
            item.put("label", label);
            item.put("itemCode", itemCode);
            item.put("content", content);
            item.put("anchorLevels", anchorLevels(anchorLevelsByDim, dim));
            Object weight = cp.get("weight");
            if (!(weight instanceof Number)) {
                weight = cp.get("weightInDimension");
            }
            item.put("weight", weight instanceof Number ? weight : 1);
            rubrics.add(item);
            idx++;
        }
        // 保证 5 个固定维度均至少 1 个 checkpoint
        Set<String> present = new LinkedHashSet<>();
        for (Map<String, Object> r : rubrics) {
            present.add(String.valueOf(r.get("dimensionCode")));
        }
        int autoIdx = 1;
        for (String dim : CoachConstants.DIMENSION_CODES) {
            if (!present.contains(dim)) {
                String code = "CP_AUTO_" + dim;
                while (!usedCodes.add(code)) {
                    code = "CP_AUTO_" + dim + "_" + (autoIdx++);
                }
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("checkpointCode", code);
                item.put("dimensionCode", dim);
                item.put("label", CoachConstants.DIMENSION_NAMES.get(dim) + "综合表现");
                item.put("itemCode", "RUBRIC-" + dim);
                item.put("content", "考察面试官在「" + CoachConstants.DIMENSION_NAMES.get(dim) + "」维度的综合表现。");
                item.put("anchorLevels", anchorLevels(anchorLevelsByDim, dim));
                item.put("weight", 1);
                rubrics.add(item);
            }
        }
        return rubrics;
    }

    // Use the same number grammar as the publishing validator and the trial runner.
    // Defaults apply to absent historical fields, never to a present but invalid number.
    private static BigDecimal configured(Map<String, Object> values, String key, Number fallback) {
        if (!values.containsKey(key)) return RuleConfigValidator.decimal(fallback);
        BigDecimal parsed = RuleConfigValidator.decimal(values.get(key));
        if (parsed == null || parsed.signum() < 0) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "评分配置不是非负数 " + key);
        }
        return parsed;
    }

    public Map<String, Object> buildRuleConfigSnapshot(String rawConfigJson, Map<String, Object> ruleMetrics,
                                                       int baseAttractionDeduction) {
        Map<String, Object> cfg = rawConfigJson != null && !rawConfigJson.isBlank()
                ? JsonSupport.parseMap(rawConfigJson) : new LinkedHashMap<>();
        // 兼容嵌套在 coachScore 下的旧格式
        if (cfg.get("weights") == null && cfg.get("coachScore") instanceof Map<?, ?> nested) {
            Map<String, Object> inner = JsonSupport.asMap(nested);
            for (Map.Entry<String, Object> e : inner.entrySet()) {
                cfg.putIfAbsent(e.getKey(), e.getValue());
            }
        }
        Map<String, Object> weights = new LinkedHashMap<>();
        Map<String, Object> rawWeights = JsonSupport.asMap(cfg.get("weights"));
        for (String dim : CoachConstants.DIMENSION_CODES) {
            weights.put(dim, configured(rawWeights, dim, CoachConstants.DEFAULT_WEIGHTS.get(dim)));
        }
        Map<String, Object> names = new LinkedHashMap<>();
        Map<String, Object> rawNames = JsonSupport.asMap(cfg.get("dimensionNames"));
        for (String dim : CoachConstants.DIMENSION_CODES) {
            names.put(dim, JsonSupport.textOrDefault(rawNames.get(dim), CoachConstants.DIMENSION_NAMES.get(dim)));
        }
        Map<String, Object> anchorScores = new LinkedHashMap<>();
        Map<String, Object> rawAnchorScores = JsonSupport.asMap(cfg.get("anchorLevelScores"));
        for (String lv : List.of("1", "2", "3", "4", "5")) {
            anchorScores.put(lv, configured(rawAnchorScores, lv, CoachConstants.DEFAULT_ANCHOR_LEVEL_SCORES.get(lv)));
        }

        Map<String, Object> deductions = new LinkedHashMap<>();
        Map<String, Object> rawDeductions = JsonSupport.asMap(cfg.get("dimensionDeductions"));
        for (String dim : CoachConstants.DIMENSION_CODES) {
            BigDecimal base = configured(rawDeductions, dim, 0);
            if (dim.equals(CoachConstants.DIM_ATTRACTION_COMPLIANCE)) {
                base = base.add(BigDecimal.valueOf(baseAttractionDeduction));
            }
            deductions.put(dim, base.max(BigDecimal.ZERO).min(BigDecimal.valueOf(100)));
        }

        List<String> forbiddenPhrases = JsonSupport.toStringList(cfg.get("forbiddenLabelPhrases"));
        if (forbiddenPhrases.isEmpty()) {
            forbiddenPhrases = List.of("不适合做管理", "只能做", "必然晋升", "直接淘汰");
        }

        Map<String, Object> snapshot = new LinkedHashMap<>();
        snapshot.put("weights", weights);
        snapshot.put("dimensionNames", names);
        snapshot.put("anchorLevelScores", anchorScores);
        snapshot.put("dimensionDeductions", deductions);
        snapshot.put("forbiddenLabelPhrases", forbiddenPhrases);
        for (String key : List.of("sensitiveDeductionPerHit", "promiseDeductionPerHit")) {
            if (cfg.containsKey(key)) snapshot.put(key, perHit(cfg, key, 10));
        }
        return snapshot;
    }

    public int deductionParam(String rawConfigJson, String key, int defaultValue) {
        return perHit(JsonSupport.parseMap(rawConfigJson), key, defaultValue);
    }

    static int perHit(Map<String, Object> cfg, String key, int defaultValue) {
        if (!cfg.containsKey(key) && cfg.get("coachScore") instanceof Map<?, ?> nested) {
            cfg = JsonSupport.asMap(nested);
        }
        if (!cfg.containsKey(key) && cfg.get("compliance") instanceof Map<?, ?> nested) {
            cfg = JsonSupport.asMap(nested);
        }
        var value = configured(cfg, key, defaultValue);
        if (value.compareTo(BigDecimal.valueOf(100)) > 0 || value.stripTrailingZeros().scale() > 0) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "每次扣分应为 0–100 之间的整数");
        }
        return value.intValueExact();
    }

    // ------------------------------------------------------------------
    // 复盘剧本与知识降级检索
    // ------------------------------------------------------------------

    public List<Map<String, Object>> revealedPlaybook(List<Map<String, Object>> hiddenLayers,
                                                      Set<String> unlockedFactKeys,
                                                      List<Map<String, Object>> turns,
                                                      boolean includeLayerText) {
        List<Map<String, Object>> sortedTurns = new ArrayList<>(turns == null ? List.of() : turns);
        sortedTurns.sort(Comparator.comparingInt(t -> {
            Integer n = JsonSupport.intOrNull(t.get("turnNo"));
            return n == null ? Integer.MAX_VALUE : n;
        }));
        List<Map<String, Object>> out = new ArrayList<>();
        if (hiddenLayers == null) {
            return out;
        }
        for (Map<String, Object> layer : hiddenLayers) {
            String factKey = JsonSupport.textOrNull(layer.get("factKey"));
            if (factKey == null) {
                continue;
            }
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("factKey", factKey);
            if (includeLayerText) {
                item.put("layerText", layer.get("layerText"));
            }
            item.put("unlocked", unlockedFactKeys != null && unlockedFactKeys.contains(factKey));
            Integer firstTurn = null;
            for (Map<String, Object> turn : sortedTurns) {
                List<String> used = JsonSupport.toStringList(turn.get("usedFactKeys"));
                if (used.contains(factKey)) {
                    firstTurn = JsonSupport.intOrNull(turn.get("turnNo"));
                    break;
                }
            }
            item.put("firstRevealedTurnNo", firstTurn);
            out.add(item);
        }
        return out;
    }

    public List<Map<String, Object>> fallbackKnowledgeSnippets(List<Map<String, Object>> pgItems, int topK) {
        List<Map<String, Object>> out = new ArrayList<>();
        if (pgItems == null || pgItems.isEmpty()) {
            return out;
        }
        int limit = Math.min(topK, pgItems.size());
        for (int i = 0; i < limit; i++) {
            Map<String, Object> item = pgItems.get(i);
            Map<String, Object> snippet = new LinkedHashMap<>();
            snippet.put("itemCode", item.get("itemCode"));
            snippet.put("kbType", item.get("kbType"));
            snippet.put("title", item.get("title"));
            String content = JsonSupport.textOrDefault(item.get("content"), "");
            snippet.put("content", content.length() > 600 ? content.substring(0, 600) : content);
            out.add(snippet);
        }
        return out;
    }

    /** 会话 DTO 中 turns 单项字段（契约 §2.2 严格字段集）。 */
    public Map<String, Object> turnView(Map<String, Object> turn) {
        Map<String, Object> v = new LinkedHashMap<>();
        v.put("turnNo", turn.get("turnNo"));
        v.put("clientTurnId", turn.get("clientTurnId"));
        v.put("channel", turn.get("channel"));
        v.put("text", turn.get("text"));
        v.put("rawAsrText", turn.get("rawAsrText"));
        v.put("asrCorrected", Boolean.TRUE.equals(turn.get("asrCorrected")));
        v.put("audioKey", turn.get("audioKey"));
        v.put("audioOrigin", turn.get("audioOrigin"));
        v.put("candidateText", turn.get("candidateText"));
        v.put("candidateQuestion", turn.get("candidateQuestion"));
        Object ttsAvailable = turn.get("ttsAvailable");
        v.put("ttsAvailable", ttsAvailable instanceof Boolean b ? b
                : turn.get("candidateText") != null && !String.valueOf(turn.get("candidateText")).isBlank());
        v.put("usedFactKeys", JsonSupport.toStringList(turn.get("usedFactKeys")));
        v.put("ruleTags", JsonSupport.toStringList(turn.get("ruleTags")));
        v.put("starStageHits", JsonSupport.toStringList(turn.get("starStageHits")));
        v.put("complianceHits", JsonSupport.toStringList(turn.get("complianceHits")));
        v.put("occurredAt", turn.get("occurredAt"));
        v.put("responseSource", JsonSupport.textOrDefault(turn.get("responseSource"), "LLM"));
        return v;
    }

    private String normalizeDimensionCode(String dim, int idx) {
        if (dim != null && CoachConstants.DIMENSION_CODES.contains(dim)) {
            return dim;
        }
        return CoachConstants.DIMENSION_CODES.get(Math.floorMod(idx - 1, CoachConstants.DIMENSION_CODES.size()));
    }

    private Map<String, String> anchorLevels(Map<String, Map<String, String>> anchorLevelsByDim, String dim) {
        Map<String, String> levels = new LinkedHashMap<>();
        Map<String, String> fromMap = anchorLevelsByDim == null ? null : anchorLevelsByDim.get(dim);
        Map<String, String> defaults = CoachConstants.DEFAULT_ANCHOR_LEVELS.get(dim);
        for (String lv : List.of("1", "2", "3", "4", "5")) {
            String text = fromMap == null ? null : fromMap.get(lv);
            levels.put(lv, (text == null || text.isBlank()) ? defaults.get(lv) : text);
        }
        return levels;
    }

    private Map<String, String> extractLevels(Object levelsObj) {
        Map<String, String> out = new LinkedHashMap<>();
        if (levelsObj instanceof Map<?, ?> map) {
            for (Map.Entry<?, ?> e : map.entrySet()) {
                String key = String.valueOf(e.getKey()).replace("level", "").replace("LV", "").trim();
                if (isLevelKey(key)) {
                    String text = levelText(e.getValue());
                    if (text != null) {
                        out.put(key, text);
                    }
                }
            }
        } else if (levelsObj instanceof List<?> list) {
            int idx = 1;
            for (Object o : list) {
                int lv = idx;
                if (o instanceof Map<?, ?> m) {
                    Integer explicit = JsonSupport.intOrNull(m.get("level"));
                    if (explicit != null) {
                        lv = explicit;
                    }
                }
                String text = levelText(o);
                if (lv >= 1 && lv <= 5 && text != null) {
                    out.put(String.valueOf(lv), text);
                }
                idx++;
            }
        }
        return out;
    }

    private String levelText(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof Map<?, ?> m) {
            for (String k : List.of("description", "text", "content", "label", "behavior")) {
                Object v = m.get(k);
                if (v != null && !String.valueOf(v).isBlank()) {
                    return String.valueOf(v).trim();
                }
            }
            return null;
        }
        String s = String.valueOf(value).trim();
        return s.isEmpty() ? null : s;
    }

    private boolean isLevelKey(String key) {
        return "1".equals(key) || "2".equals(key) || "3".equals(key)
                || "4".equals(key) || "5".equals(key);
    }

    private boolean isClosedQuestion(String text) {
        if (text == null || text.isBlank()) {
            return false;
        }
        String t = text.trim();
        boolean openSignal = t.contains("什么") || t.contains("怎么") || t.contains("为什么")
                || t.contains("如何") || t.contains("哪些") || t.contains("介绍") || t.contains("谈谈")
                || t.contains("哪方面");
        if (openSignal) {
            return false;
        }
        return t.contains("是不是") || t.contains("能不能") || t.contains("好不好") || t.contains("行不行")
                || t.endsWith("吗") || t.endsWith("吗？") || t.endsWith("吧") || t.endsWith("吧？")
                || t.contains("对吗") || t.contains("对吧");
    }

    private boolean isOpenQuestion(String text) {
        if (text == null || text.isBlank()) {
            return false;
        }
        return text.contains("什么") || text.contains("怎么") || text.contains("为什么")
                || text.contains("如何") || text.contains("哪些") || text.contains("介绍")
                || text.contains("谈谈") || text.contains("讲讲");
    }

    private int countChineseClauses(String text) {
        int count = 1;
        for (char c : text.toCharArray()) {
            if (c == '，' || c == ',' || c == '；' || c == ';' || c == '？' || c == '?') {
                count++;
            }
        }
        return count;
    }

    private boolean containsFactKey(List<Map<String, Object>> layers, String factKey) {
        for (Map<String, Object> l : layers) {
            if (factKey.equals(l.get("factKey"))) {
                return true;
            }
        }
        return false;
    }
}
