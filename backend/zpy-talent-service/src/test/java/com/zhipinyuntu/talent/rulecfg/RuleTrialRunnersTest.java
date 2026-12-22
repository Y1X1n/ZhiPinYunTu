package com.zhipinyuntu.talent.rulecfg;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class RuleTrialRunnersTest {

    private final CoachScoreRuleTrialRunner coachRunner = new CoachScoreRuleTrialRunner();
    private final DevGateRuleTrialRunner devRunner = new DevGateRuleTrialRunner();

    @Test
    void coachDefaultTrialMatchesDeterministicWeightedFormula() {
        Map<String, Object> result = coachRunner.trialRun(100L, 0L, DefaultRuleConfigs.coachScore());
        assertEquals("COACH_SCORE", result.get("ruleSet"));
        assertEquals(100.0, ((Number) result.get("weightSum")).doubleValue(), 0.0001);
        assertEquals(71.0, ((Number) result.get("overallScore")).doubleValue(), 0.0001);
        assertEquals(false, result.get("persisted"));
        assertEquals(5, ((List<?>) result.get("dimensionScores")).size());
    }

    @Test
    void coachMissingStatusGetsZeroAndDeductionFloorsAtZero() {
        Map<String, Object> config = DefaultRuleConfigs.coachScore();
        config.put("sampleCheckpoints", List.of(
                Map.of("dimensionCode", "COVERAGE", "coverageStatus", "MISSING", "anchorLevel", 5),
                Map.of("dimensionCode", "STAR_PROBE", "coverageStatus", "EVIDENCED", "anchorLevel", 1),
                Map.of("dimensionCode", "QUESTION_QUALITY", "coverageStatus", "EVIDENCED", "anchorLevel", 3),
                Map.of("dimensionCode", "ANCHOR_FEEDBACK", "coverageStatus", "EVIDENCED", "anchorLevel", 3),
                Map.of("dimensionCode", "ATTRACTION_COMPLIANCE", "coverageStatus", "EVIDENCED", "anchorLevel", 3)));
        config.put("dimensionDeductions", Map.of("STAR_PROBE", 50));
        Map<String, Object> result = coachRunner.trialRun(1L, 0L, config);

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> dims = (List<Map<String, Object>>) result.get("dimensionScores");
        assertEquals(0.0, ((Number) dims.get(0).get("rawScore")).doubleValue(), 0.001);
        assertEquals(0.0, ((Number) dims.get(1).get("adjustedScore")).doubleValue(), 0.001);
        assertEquals(20.0, ((Number) dims.get(1).get("rawScore")).doubleValue(), 0.001);
    }

    @Test
    void devGateFollowsSufficientPartialInsufficientFormula() {
        Map<String, Object> sufficient = devRunner.trialRun(1L, 0L, DefaultRuleConfigs.devGate());
        assertEquals("SUFFICIENT", sufficient.get("evidenceLevel"));

        Map<String, Object> partialConfig = DefaultRuleConfigs.devGate();
        partialConfig.put("trialInput", Map.of("officialEvalCount", 1, "projectCount", 0,
                "hasValidWish", true, "hasCompetencyStandard", true));
        Map<String, Object> partial = devRunner.trialRun(1L, 0L, partialConfig);
        assertEquals("PARTIAL", partial.get("evidenceLevel"));

        Map<String, Object> insufficientConfig = DefaultRuleConfigs.devGate();
        insufficientConfig.put("trialInput", Map.of("officialEvalCount", 0, "projectCount", 10,
                "hasValidWish", true, "hasCompetencyStandard", true));
        Map<String, Object> insufficient = devRunner.trialRun(1L, 0L, insufficientConfig);
        assertEquals("INSUFFICIENT", insufficient.get("evidenceLevel"));
        assertEquals(4, ((List<?>) insufficient.get("scenarios")).size());
    }

    @Test
    void devGateThresholdsAndCustomCasesAreRespected() {
        Map<String, Object> config = DefaultRuleConfigs.devGate();
        config.put("minOfficialEvals", 2);
        config.put("minProjects", 3);
        config.put("trialInput", Map.of("cases", List.of(
                Map.of("officialEvalCount", 1, "projectCount", 5, "hasValidWish", true),
                Map.of("officialEvalCount", 2, "projectCount", 2, "hasValidWish", true),
                Map.of("officialEvalCount", 2, "projectCount", 3, "hasValidWish", false, "hasCompetencyStandard", true))));
        Map<String, Object> result = devRunner.trialRun(1L, 0L, config);
        assertEquals(3, result.get("totalCases"));
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> cases = (List<Map<String, Object>>) result.get("cases");
        assertEquals("INSUFFICIENT", cases.get(0).get("evidenceLevel"));
        assertEquals("PARTIAL", cases.get(1).get("evidenceLevel"));
        assertEquals("INSUFFICIENT", cases.get(2).get("evidenceLevel"));
        assertEquals(false, result.get("persisted"));
    }

    @Test
    void ruleSetsMatchContractIdentifiers() {
        assertEquals("COACH_SCORE", coachRunner.ruleSet());
        assertEquals("DEV_GATE", devRunner.ruleSet());
    }
}
