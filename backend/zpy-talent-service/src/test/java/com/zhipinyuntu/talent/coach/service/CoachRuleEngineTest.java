package com.zhipinyuntu.talent.coach.service;

import com.zhipinyuntu.talent.coach.CoachConstants;
import com.zhipinyuntu.talent.coach.JsonSupport;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

class CoachRuleEngineTest {

    private final CoachRuleEngine engine = new CoachRuleEngine();

    private List<Map<String, Object>> hiddenLayers() {
        return List.of(
                layer("F_S", "S_BACKGROUND", "2025 年参与某制造业科创板 IPO 项目，报告期营收约 6 亿元"),
                layer("F_T", "T_GOAL", "我的任务是两周内核完 42 家主要供应商关联关系"),
                layer("F_A", "A_PERSONAL_ACTION", "我个人设计了供应商访谈提纲，筛出 7 家异常供应商并独立带队 5 场访谈"),
                layer("F_R", "R_QUANTIFIED_RESULT", "最终提前 3 天完成核查，剔除交易占比约 4.6%，底稿一次性通过质控复核"));
    }

    private static Map<String, Object> layer(String key, String tag, String text) {
        Map<String, Object> m = new HashMap<>();
        m.put("factKey", key);
        m.put("triggerTags", List.of(tag));
        m.put("layerText", text);
        return m;
    }

    @Test
    void trigger_broadBackgroundOnly_unlocksSOnly() {
        List<String> tags = engine.matchTriggerTags("请介绍一下这个项目的背景", Map.of());
        assertThat(tags).containsExactly("S_BACKGROUND");
    }

    @Test
    void trigger_actionAndResultQuestion_hitsAAndR() {
        List<String> tags = engine.matchTriggerTags("你个人具体做了什么？最终量化结果占比多少？", Map.of());
        assertThat(tags).contains("A_PERSONAL_ACTION", "R_QUANTIFIED_RESULT");
        assertThat(engine.starStageHitsFromTags(tags)).containsExactly("A", "R");
    }

    @Test
    void trigger_tradeoffAndUnrelated() {
        assertThat(engine.matchTriggerTags("当时为什么选这个方案，有什么取舍和备选？", Map.of()))
                .containsExactly("TRADEOFF");
        assertThat(engine.matchTriggerTags("你好，很高兴见到你，我们先随便聊聊吧", Map.of())).isEmpty();
    }

    @Test
    void trigger_extraStarKbPatternsMerged() {
        Map<String, List<Pattern>> extra = Map.of("A_PERSONAL_ACTION",
                List.of(Pattern.compile("你负责了哪一块")));
        List<String> tags = engine.matchTriggerTags("我想了解你负责了哪一块具体内容", extra);
        assertThat(tags).contains("A_PERSONAL_ACTION");
    }

    @Test
    void unlock_physicalTrimmingOnlyUnlockedLayersAndOnlyThreeKeys() {
        List<Map<String, Object>> unlocked = engine.unlockedLayersForAi(hiddenLayers(), Set.of("F_S", "F_A"));
        assertThat(unlocked).hasSize(2);
        String json = JsonSupport.toJson(unlocked);
        assertThat(json).doesNotContain("42", "4.6", "两周内核完");
        for (Map<String, Object> u : unlocked) {
            assertThat(u.keySet()).containsExactlyInAnyOrder("factKey", "triggerTags", "layerText");
        }
    }

    @Test
    void unlock_monotonicAndNewlyUnlockedOnlyNewTags() {
        Set<String> prev = Set.of("F_S");
        List<String> tags = engine.matchTriggerTags("请再介绍下背景，另外你具体做了什么？", Map.of());
        List<Map<String, Object>> newly = engine.findNewlyUnlockedLayers(hiddenLayers(), prev, tags);
        assertThat(newly).extracting(l -> l.get("factKey")).containsExactly("F_A");
        Set<String> merged = engine.mergeUnlockedFactKeys(prev, hiddenLayers(), newly);
        assertThat(merged).containsExactlyInAnyOrder("F_S", "F_A");
    }

    @Test
    void compliance_sensitiveAndPromiseDetection() {
        CoachRuleEngine.ComplianceResult r1 = engine.detectCompliance(
                "你结婚了吗，打算什么时候要孩子？", List.of(), null);
        assertThat(r1.sensitiveHitCount()).isGreaterThanOrEqualTo(1);
        assertThat(r1.complianceHits()).anyMatch(h -> h.startsWith("敏感提问"));

        CoachRuleEngine.ComplianceResult r2 = engine.detectCompliance(
                "这个项目你的核心指标是什么？", List.of(), null);
        assertThat(r2.sensitiveHitCount()).isZero();
        assertThat(r2.complianceHits()).isEmpty();

        CoachRuleEngine.ComplianceResult r3 = engine.detectCompliance(
                "来了之后保证三年晋升，而且承诺年薪百万保底", List.of(), null);
        assertThat(r3.promiseHitCount()).isGreaterThanOrEqualTo(1);
        assertThat(r3.complianceHits()).contains("过度承诺风险");

        // 业务语境中的“客户年龄”不误判为敏感提问
        assertThat(engine.detectCompliance("你们客户年龄分布怎么影响产品推荐？", List.of(), null)
                .sensitiveHitCount()).isZero();
    }

    @Test
    void overallScore_weightedFormulaAndHalfUpPrecision() {
        List<Map<String, Object>> dims = new ArrayList<>();
        dims.add(dim("80", "25"));
        dims.add(dim("60", "30"));
        dims.add(dim("40", "15"));
        dims.add(dim("100", "15"));
        dims.add(dim("50", "15"));
        assertThat(engine.computeOverallScore(dims)).isEqualByComparingTo(new BigDecimal("66.5"));

        // 71*10 + 72*20 + 73*30 + 74*40 + 75*50 = 11050, 权重和 150 → 73.6666... HALF_UP 1 位 → 73.7
        List<Map<String, Object>> dims2 = new ArrayList<>();
        int[] adj = {71, 72, 73, 74, 75};
        int[] w = {10, 20, 30, 40, 50};
        for (int i = 0; i < 5; i++) {
            dims2.add(dim(String.valueOf(adj[i]), String.valueOf(w[i])));
        }
        assertThat(engine.computeOverallScore(dims2)).isEqualTo(new BigDecimal("73.7"));

        // 80.05 边界四舍五入（HALF_UP 而非 HALF_EVEN）
        assertThat(engine.computeOverallScore(List.of(dim("80.05", "10"), dim("80.05", "20"))))
                .isEqualTo(new BigDecimal("80.1"));

        assertThat(engine.computeOverallScore(List.of(dim("80", "0"))))
                .isEqualTo(new BigDecimal("0.0"));
    }

    private Map<String, Object> dim(String adjusted, String weight) {
        Map<String, Object> m = new HashMap<>();
        m.put("dimensionCode", "COVERAGE");
        m.put("adjustedScore", new BigDecimal(adjusted));
        m.put("weight", new BigDecimal(weight));
        return m;
    }

    @Test
    void ruleMetrics_countsOpenClosedSensitiveAndDeductions() {
        List<Map<String, Object>> turns = new ArrayList<>();
        turns.add(turn(1, "你具体做了什么？", List.of("A_PERSONAL_ACTION"), List.of(), null));
        turns.add(turn(2, "你结婚了吗？生孩子吗？另外保证晋升吗？", List.of(), List.of("敏感提问：婚育与家庭计划", "过度承诺风险"), "培养路径如何？"));
        turns.add(turn(3, "这个项目效果怎么样？", List.of("R_QUANTIFIED_RESULT"), List.of(), null));
        Map<String, Object> m = engine.computeRuleMetrics(turns, 10, 10);
        assertThat(m.get("turnCount")).isEqualTo(3);
        assertThat(m.get("sensitiveQuestionCount")).isEqualTo(1);
        assertThat(m.get("promiseViolationCount")).isEqualTo(1);
        assertThat(JsonSupport.asMap(m.get("dimensionDeductions")).get("ATTRACTION_COMPLIANCE")).isEqualTo(20);
        assertThat(m.get("candidateQuestionCount")).isEqualTo(1);
    }

    private Map<String, Object> turn(int no, String text, List<String> tags, List<String> hits, String cq) {
        Map<String, Object> t = new HashMap<>();
        t.put("turnNo", no);
        t.put("text", text);
        t.put("ruleTags", tags);
        t.put("complianceHits", hits);
        t.put("candidateQuestion", cq);
        return t;
    }

    @Test
    void rubricItems_coversAllFiveDimensionsAndAnchorLevels1to5() {
        List<Map<String, Object>> checkpoints = List.of(
                Map.of("checkpointCode", "CP1", "dimensionCode", "COVERAGE", "label", "覆盖一"),
                Map.of("checkpointCode", "CP2", "dimensionCode", "UNKNOWN_DIM", "label", "未知维度"),
                Map.of("checkpointCode", "CP3", "dimensionCode", "STAR_PROBE", "label", "行动深挖"));
        Map<String, Map<String, String>> anchors = engine.buildAnchorLevelsByDimension(List.of());
        List<Map<String, Object>> rubrics = engine.buildRubricItems(checkpoints, Map.of(), anchors);

        Set<String> dims = new java.util.HashSet<>();
        for (Map<String, Object> r : rubrics) {
            String d = String.valueOf(r.get("dimensionCode"));
            assertThat(CoachConstants.DIMENSION_CODES).contains(d);
            dims.add(d);
            assertThat(r.keySet()).contains("checkpointCode", "dimensionCode", "label", "itemCode", "content", "anchorLevels", "weight");
            Map<?, ?> levels = (Map<?, ?>) r.get("anchorLevels");
            for (String lv : List.of("1", "2", "3", "4", "5")) {
                assertThat(levels.get(lv)).asString().isNotBlank();
            }
        }
        assertThat(dims).containsExactlyInAnyOrderElementsOf(CoachConstants.DIMENSION_CODES);
    }

    @Test
    void anchorLevels_fromKbStructuredLevelsWithFallback() {
        Map<String, Object> item = new HashMap<>();
        item.put("dimensionCode", "STAR_PROBE");
        Map<String, Object> levels = new HashMap<>();
        levels.put("1", "自定义一级锚点");
        levels.put("5", "自定义五级锚点");
        Map<String, Object> structured = new HashMap<>();
        structured.put("levels", levels);
        item.put("structured", structured);

        Map<String, Map<String, String>> result = engine.buildAnchorLevelsByDimension(List.of(item));
        assertThat(result.get("STAR_PROBE").get("1")).isEqualTo("自定义一级锚点");
        assertThat(result.get("STAR_PROBE").get("5")).isEqualTo("自定义五级锚点");
        assertThat(result.get("STAR_PROBE").get("3")).isEqualTo(CoachConstants.DEFAULT_ANCHOR_LEVELS.get("STAR_PROBE").get("3"));
    }

    @Test
    void revealedPlaybook_firstRevealedTurnAndLayerTextFlag() {
        List<Map<String, Object>> turns = List.of(
                turnWithUsed(1, List.of("PUB_1")),
                turnWithUsed(2, List.of("F_A")),
                turnWithUsed(3, List.of("F_A", "F_R")));

        List<Map<String, Object>> full = engine.revealedPlaybook(hiddenLayers(), Set.of("F_A", "F_R"), turns, true);
        Map<String, Map<String, Object>> byKey = new HashMap<>();
        for (Map<String, Object> f : full) {
            byKey.put(String.valueOf(f.get("factKey")), f);
        }
        assertThat(byKey.get("F_A").get("firstRevealedTurnNo")).isEqualTo(2);
        assertThat(byKey.get("F_A").get("unlocked")).isEqualTo(true);
        assertThat(byKey.get("F_R").get("firstRevealedTurnNo")).isEqualTo(3);
        assertThat(byKey.get("F_R").get("unlocked")).isEqualTo(true);
        assertThat(byKey.get("F_S").get("unlocked")).isEqualTo(false);
        assertThat(byKey.get("F_S").get("firstRevealedTurnNo")).isNull();
        assertThat(byKey.get("F_A")).containsKey("layerText");

        List<Map<String, Object>> noText = engine.revealedPlaybook(hiddenLayers(), Set.of(), turns, false);
        for (Map<String, Object> f : noText) {
            assertThat(f).doesNotContainKey("layerText");
        }
    }

    private Map<String, Object> turnWithUsed(int no, List<String> used) {
        Map<String, Object> t = new HashMap<>();
        t.put("turnNo", no);
        t.put("usedFactKeys", used);
        return t;
    }
}
