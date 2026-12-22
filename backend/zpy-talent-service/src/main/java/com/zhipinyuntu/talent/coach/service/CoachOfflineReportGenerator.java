package com.zhipinyuntu.talent.coach.service;

import com.zhipinyuntu.talent.coach.CoachConstants;
import com.zhipinyuntu.talent.coach.JsonSupport;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 离线规则模式报告生成器：不调 LLM，基于确定性规则对 turns 与 rubricItems 产出与 AI /evaluate 平铺一致的报告 JSON。
 */
@Component
public class CoachOfflineReportGenerator {

    private final CoachRuleEngine ruleEngine;

    public CoachOfflineReportGenerator(CoachRuleEngine ruleEngine) {
        this.ruleEngine = ruleEngine;
    }

    public Map<String, Object> generate(List<Map<String, Object>> turns,
                                        List<Map<String, Object>> rubricItems,
                                        Map<String, Object> ruleConfigSnapshot,
                                        List<Map<String, Object>> attractionConcerns) {
        Map<String, Object> anchorScoresObj = JsonSupport.asMap(ruleConfigSnapshot.get("anchorLevelScores"));
        Map<String, BigDecimal> anchorScores = new LinkedHashMap<>();
        for (String lv : List.of("1", "2", "3", "4", "5")) {
            Object v = anchorScoresObj.get(lv);
            anchorScores.put(lv, v != null ? ruleEngine.toBigDecimal(v)
                    : new BigDecimal(CoachConstants.DEFAULT_ANCHOR_LEVEL_SCORES.get(lv)));
        }
        Map<String, Object> weights = JsonSupport.asMap(ruleConfigSnapshot.get("weights"));
        Map<String, Object> dimNames = JsonSupport.asMap(ruleConfigSnapshot.get("dimensionNames"));
        Map<String, Object> deductions = JsonSupport.asMap(ruleConfigSnapshot.get("dimensionDeductions"));

        List<Map<String, Object>> checkpoints = new ArrayList<>();
        for (Map<String, Object> r : rubricItems) {
            checkpoints.add(assessCheckpoint(r, turns));
        }

        List<Map<String, Object>> dimensionScores = new ArrayList<>();
        for (String dim : CoachConstants.DIMENSION_CODES) {
            List<BigDecimal> itemScores = new ArrayList<>();
            for (Map<String, Object> cp : checkpoints) {
                if (dim.equals(cp.get("dimensionCode"))) {
                    if ("MISSING".equals(cp.get("coverageStatus"))) {
                        itemScores.add(BigDecimal.ZERO);
                    } else {
                        itemScores.add(anchorScores.getOrDefault(String.valueOf(cp.get("anchorLevel")),
                                new BigDecimal("20")));
                    }
                }
            }
            BigDecimal rawScore = averageOneDecimal(itemScores);
            BigDecimal deduction = deductions.get(dim) != null ? ruleEngine.toBigDecimal(deductions.get(dim))
                    : BigDecimal.ZERO;
            BigDecimal adjusted = rawScore.subtract(deduction).max(BigDecimal.ZERO).setScale(1, RoundingMode.HALF_UP);
            BigDecimal weight = weights.get(dim) != null ? ruleEngine.toBigDecimal(weights.get(dim))
                    : CoachConstants.DEFAULT_WEIGHTS.get(dim);

            Map<String, Object> ds = new LinkedHashMap<>();
            ds.put("dimensionCode", dim);
            ds.put("dimensionName", JsonSupport.textOrDefault(dimNames.get(dim), CoachConstants.DIMENSION_NAMES.get(dim)));
            ds.put("weight", weight);
            ds.put("rawScore", rawScore);
            ds.put("adjustedScore", adjusted);
            dimensionScores.add(ds);
        }

        BigDecimal overallScore = ruleEngine.computeOverallScore(dimensionScores);

        List<Map<String, Object>> missed = new ArrayList<>();
        for (Map<String, Object> cp : checkpoints) {
            String status = String.valueOf(cp.get("coverageStatus"));
            if ("MISSING".equals(status) || "MENTIONED".equals(status)) {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("checkpointCode", cp.get("checkpointCode"));
                m.put("dimensionCode", cp.get("dimensionCode"));
                m.put("label", cp.get("label"));
                m.put("reasonType", "MISSING".equals(status) ? "MISSING" : "SHALLOW");
                m.put("reason", "MISSING".equals(status)
                        ? "本场对练未找到针对该考察点的有效提问记录（规则判定）"
                        : "该考察点仅被提及，缺少进一步行动步骤或量化证据追问（规则判定）");
                m.put("suggestedQuestion", "参考问法（非唯一标准答案）：请围绕「" + cp.get("label") + "」结合简历项目说明当时情境、你本人的具体行动与可验证结果。");
                m.put("itemCode", cp.get("itemCode"));
                missed.add(m);
            }
        }

        Map<String, Object> metrics = ruleEngine.computeRuleMetrics(turns, 10, 10);
        List<String> strengths = new ArrayList<>();
        @SuppressWarnings("unchecked")
        Map<String, Integer> stageCounts = (Map<String, Integer>) metrics.get("starStageCounts");
        List<String> hitStages = new ArrayList<>();
        for (String st : List.of("S", "T", "A", "R")) {
            if (stageCounts.getOrDefault(st, 0) > 0) {
                hitStages.add(st);
            }
        }
        if (!hitStages.isEmpty()) {
            strengths.add("提问触发了 " + String.join("、", hitStages) + " 环节信号，累计提问 " + turns.size() + " 轮。");
        } else {
            strengths.add("本场完成了 " + turns.size() + " 轮自由提问，可结合遗漏清单增强 STAR 结构。");
        }
        int openCount = (Integer) metrics.getOrDefault("openQuestionCount", 0);
        if (openCount > 0) {
            strengths.add("包含 " + openCount + " 次开放式提问，有助于候选人展开叙述。");
        }

        List<Map<String, Object>> suggestions = new ArrayList<>();
        for (int i = 0; i < Math.min(3, missed.size()); i++) {
            Map<String, Object> m = missed.get(i);
            Map<String, Object> s = new LinkedHashMap<>();
            s.put("title", "补强考察点：" + m.get("label"));
            s.put("detail", "参考示范追问：" + m.get("suggestedQuestion"));
            s.put("evidence", new ArrayList<>());
            suggestions.add(s);
        }
        if (suggestions.isEmpty()) {
            Map<String, Object> s = new LinkedHashMap<>();
            s.put("title", "保持证据闭环并核对口径");
            s.put("detail", "在追问量化结果后，可进一步确认数据口径是个人模块贡献还是项目整体结果。");
            s.put("evidence", new ArrayList<>());
            suggestions.add(s);
        }

        Map<String, Object> attractionFeedback = buildAttractionFeedback(turns, attractionConcerns);

        Map<String, Object> report = new LinkedHashMap<>();
        report.put("checkpoints", checkpoints);
        report.put("missedCheckpoints", missed);
        report.put("strengths", strengths);
        report.put("improvementSuggestions", suggestions);
        report.put("attractionFeedback", attractionFeedback);
        report.put("summary", "本场共完成 " + turns.size() + " 轮提问，离线规则引擎综合评分 "
                + overallScore.toPlainString() + " 分（仅供训练参考，非人事评价）。");
        report.put("overallScore", overallScore);
        report.put("dimensionScores", dimensionScores);
        report.put("boundaryNotice", CoachConstants.BOUNDARY_NOTICE);

        Map<String, Object> guard = new LinkedHashMap<>();
        guard.put("totalItems", rubricItems.size());
        guard.put("droppedItems", 0);
        guard.put("retryCount", 0);
        guard.put("warnings", List.of("离线规则模式：由本地确定性规则引擎生成，未经大模型语义评估"));
        guard.put("visitedNodes", List.of("offline_rule_engine"));
        report.put("guardReport", guard);
        report.put("model", CoachConstants.OFFLINE_MODEL);
        report.put("promptVersion", CoachConstants.OFFLINE_PROMPT_VERSION);
        return report;
    }

    private Map<String, Object> assessCheckpoint(Map<String, Object> rubric, List<Map<String, Object>> turns) {
        String dim = String.valueOf(rubric.get("dimensionCode"));
        String label = String.valueOf(rubric.get("label"));
        Set<String> bigrams = bigrams(label);

        List<Map<String, Object>> matched = new ArrayList<>();
        boolean anyAOrR = false;
        for (Map<String, Object> turn : turns) {
            String text = JsonSupport.textOrNull(turn.get("text"));
            String t = text == null ? "" : text;
            long hits = bigrams.stream().filter(t::contains).count();
            boolean signal = hits >= (label.length() >= 4 ? 2 : 1);
            List<String> tags = JsonSupport.toStringList(turn.get("ruleTags"));
            if (signal) {
                matched.add(turn);
            }
            if (tags.contains("A_PERSONAL_ACTION") || tags.contains("R_QUANTIFIED_RESULT")) {
                anyAOrR = true;
            }
        }
        if (matched.isEmpty()) {
            for (Map<String, Object> turn : turns) {
                List<String> tags = JsonSupport.toStringList(turn.get("ruleTags"));
                String t = String.valueOf(turn.get("text"));
                if (CoachConstants.DIM_STAR_PROBE.equals(dim)
                        && (tags.contains("A_PERSONAL_ACTION") || tags.contains("R_QUANTIFIED_RESULT"))) {
                    matched.add(turn);
                } else if (CoachConstants.DIM_ATTRACTION_COMPLIANCE.equals(dim)
                        && (turn.get("candidateQuestion") != null || t.contains("发展") || t.contains("团队")
                        || t.contains("培养") || t.contains("顾虑"))) {
                    matched.add(turn);
                } else if (CoachConstants.DIM_ANCHOR_FEEDBACK.equals(dim)
                        && (tags.contains("R_QUANTIFIED_RESULT") || t.contains("依据") || t.contains("数据")
                        || t.contains("口径") || t.contains("确认"))) {
                    matched.add(turn);
                }
            }
        }

        String status;
        int level;
        if (matched.isEmpty()) {
            status = "MISSING";
            level = 1;
        } else if (CoachConstants.DIM_STAR_PROBE.equals(dim)) {
            boolean hasA = matched.stream().anyMatch(t -> JsonSupport.toStringList(t.get("ruleTags"))
                    .contains("A_PERSONAL_ACTION"));
            boolean hasR = matched.stream().anyMatch(t -> JsonSupport.toStringList(t.get("ruleTags"))
                    .contains("R_QUANTIFIED_RESULT"));
            if (hasA && hasR) {
                status = "EVIDENCED";
                level = matched.size() >= 2 ? 5 : 4;
            } else if (matched.size() >= 2 || hasA || hasR) {
                status = "PROBED";
                level = 3;
            } else {
                status = "MENTIONED";
                level = 2;
            }
        } else {
            if (matched.size() >= 3) {
                status = "PROBED";
                level = 4;
            } else if (matched.size() >= 2) {
                status = "PROBED";
                level = 3;
            } else {
                status = "MENTIONED";
                level = 2;
            }
        }

        List<Map<String, Object>> evidence = new ArrayList<>();
        if (!"MISSING".equals(status)) {
            for (int i = 0; i < Math.min(2, matched.size()); i++) {
                Map<String, Object> t = matched.get(i);
                String text = JsonSupport.textOrNull(t.get("text"));
                if (text == null) {
                    continue;
                }
                String sub = text.trim();
                if (sub.length() > 20) {
                    sub = sub.substring(0, 20).trim();
                }
                if (sub.length() >= 4 && text.contains(sub)) {
                    Map<String, Object> e = new LinkedHashMap<>();
                    e.put("turnNo", t.get("turnNo"));
                    e.put("quote", sub);
                    evidence.add(e);
                }
            }
            if (evidence.isEmpty()) {
                status = "MISSING";
            }
        }

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("checkpointCode", rubric.get("checkpointCode"));
        out.put("dimensionCode", dim);
        out.put("label", label);
        out.put("coverageStatus", status);
        out.put("anchorLevel", level);
        out.put("anchorScore", "MISSING".equals(status) ? 0 : level * 20);
        out.put("insufficientEvidence", "MISSING".equals(status));
        List<String> strengths = new ArrayList<>();
        List<String> gaps = new ArrayList<>();
        if ("MISSING".equals(status)) {
            gaps.add("未检索到与该考察点直接相关的面试官确认提问文本");
        } else {
            strengths.add("相关提问原话中有可追溯证据片段");
            if (!"EVIDENCED".equals(status)) {
                gaps.add("可继续补充个人分工或量化结果追问");
            }
        }
        out.put("strengths", strengths);
        out.put("gaps", gaps);
        out.put("evidence", evidence);
        out.put("suggestedFollowUp", "请结合「" + label + "」具体说说当时你本人承担了什么，最终可量化的结果如何？");
        return out;
    }

    private Map<String, Object> buildAttractionFeedback(List<Map<String, Object>> turns,
                                                        List<Map<String, Object>> concerns) {
        List<Map<String, Object>> safeConcerns = concerns == null ? List.of() : concerns;
        List<String> answered = new ArrayList<>();
        List<String> unanswered = new ArrayList<>();
        List<String> allHints = new ArrayList<>();
        for (Map<String, Object> c : safeConcerns) {
            String hint = JsonSupport.textOrDefault(c.get("questionHint"), "");
            allHints.add(hint);
        }
        Set<String> hintBigrams = new LinkedHashSet<>();
        for (String h : allHints) {
            hintBigrams.addAll(bigrams(h));
        }
        boolean addressed = false;
        for (Map<String, Object> turn : turns) {
            String text = JsonSupport.textOrNull(turn.get("text"));
            if (text == null) {
                continue;
            }
            long overlap = hintBigrams.stream().filter(text::contains).count();
            if (overlap >= 3 || text.contains("培养") || text.contains("导师") || text.contains("团队")
                    || text.contains("发展") || text.contains("轮岗")) {
                addressed = true;
                break;
            }
        }
        for (String hint : allHints) {
            if (hint.isBlank()) {
                continue;
            }
            if (addressed) {
                answered.add(hint);
            } else {
                unanswered.add(hint);
            }
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("summary", safeConcerns.isEmpty()
                ? "本场未配置特定候选人顾虑脚本，面试官可主动了解候选人关注点。"
                : (addressed ? "面试官对候选人的发展/业务顾虑作出了回应（规则关键词判定）。"
                : "候选人的发展顾虑尚未得到明确回应，建议结合已发布吸引政策补充说明。"));
        out.put("answeredConcerns", answered);
        out.put("unansweredConcerns", unanswered);
        return out;
    }

    private BigDecimal averageOneDecimal(List<BigDecimal> values) {
        if (values == null || values.isEmpty()) {
            return new BigDecimal("0.0");
        }
        BigDecimal sum = BigDecimal.ZERO;
        for (BigDecimal v : values) {
            sum = sum.add(v);
        }
        return sum.divide(BigDecimal.valueOf(values.size()), 1, RoundingMode.HALF_UP);
    }

    private Set<String> bigrams(String text) {
        Set<String> out = new LinkedHashSet<>();
        if (text == null) {
            return out;
        }
        String clean = text.replaceAll("[^\\u4e00-\\u9fa5A-Za-z0-9]", "");
        for (int i = 0; i + 2 <= clean.length(); i++) {
            out.add(clean.substring(i, i + 2));
        }
        return out;
    }
}
