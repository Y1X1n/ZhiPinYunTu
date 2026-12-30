package com.zhipinyuntu.talent.coach.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.zhipinyuntu.common.error.BizException;
import com.zhipinyuntu.talent.audit.TalentAuditService;
import com.zhipinyuntu.talent.coach.CoachConstants;
import com.zhipinyuntu.talent.coach.JsonSupport;
import com.zhipinyuntu.talent.coach.domain.CoachSessionRow;
import com.zhipinyuntu.talent.coach.repository.CoachJdbcRepository;
import com.zhipinyuntu.talent.coach.repository.CoachSessionDocRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static com.zhipinyuntu.talent.coach.service.CoachTestFixtures.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class CoachInternalServiceTest {

    private static final long SID = 100L;
    private static final long CID = 1L;

    @Mock
    private CoachJdbcRepository repo;
    @Mock
    private CoachSessionDocRepository docRepo;
    @Mock
    private TalentAuditService auditService;
    @Mock
    private PlatformTransactionManager txManager;

    private final ObjectMapper om = new ObjectMapper();
    private CoachRuleEngine ruleEngine;
    private CoachInternalService service;

    @BeforeEach
    void setUp() {
        ruleEngine = new CoachRuleEngine();
        service = new CoachInternalService(repo, docRepo, ruleEngine,
                new CoachOfflineReportGenerator(ruleEngine), auditService, om, txManager);
        lenient().when(repo.findRuleConfigJson(1L, 8L)).thenReturn("{}");
        lenient().when(txManager.getTransaction(any())).thenReturn(new SimpleTransactionStatus());
        lenient().when(docRepo.findDoc(SID)).thenReturn(defaultDoc());
    }

    private Map<String, Object> scoringDoc(List<Map<String, Object>> turns) {
        var doc = mongoDoc(SID, turns.size(), turns, List.of("F_R"), List.of("F_R"));
        doc.put("companyId", CID);
        doc.put("interviewerUserId", 100L);
        return doc;
    }

    private Map<String, Object> defaultDoc() {
        Map<String, Object> t1 = turn(1, "ct1", "介绍一下这个项目背景", "我参与了供应商核查", List.of("PUB_1"), List.of("S_BACKGROUND"));
        t1.put("rawAsrText", "这是原始识别文本不应作为评分依据");
        Map<String, Object> t2 = turn(2, "ct2", "你具体做了什么，占比多少", "占比 4.6%", List.of("F_R"), List.of("A_PERSONAL_ACTION", "R_QUANTIFIED_RESULT"));
        Map<String, Object> t3 = turn(3, "ct3", "你结婚了吗什么时候生孩子", "这不方便回答", List.of(), List.of());
        t3.put("complianceHits", List.of("敏感提问：婚育与家庭计划"));
        return scoringDoc(List.of(t1, t2, t3));
    }

    // ==================================================================
    // eval-input
    // ==================================================================

    @Test
    @SuppressWarnings("unchecked")
    void evalInput_assemblesCompleteEvaluateRequestBodyWithConfirmedInterviewerText() {
        CoachSessionRow row = session(SID, "GENERATING_REPORT", "PENDING", 3, 4, "tok-1");
        when(repo.findSessionGlobal(SID)).thenReturn(row);

        Map<String, Object> data = service.buildEvalInput(SID, "tok-1");
        assertThat(data).containsKeys("traceId", "sessionId", "kbPackageId", "turns", "scenarioSnapshot",
                "rubricItems", "ruleConfigSnapshot");
        assertThat(data.get("sessionId")).isEqualTo(SID);
        assertThat(data.get("kbPackageId")).isEqualTo(7L);

        List<Map<String, Object>> turns = (List<Map<String, Object>>) data.get("turns");
        assertThat(turns).hasSize(3);
        assertThat(turns.get(0).get("interviewerText")).isEqualTo("介绍一下这个项目背景");
        assertThat(JsonSupport.toJson(turns)).doesNotContain("这是原始识别文本不应作为评分依据");
        assertThat(turns.get(0)).containsKeys("turnNo", "interviewerText", "candidateText", "candidateQuestion", "ruleTags");
        assertThat(turns.get(1).get("ruleTags")).asList().contains("A_PERSONAL_ACTION");

        // scenarioSnapshot 剥离内部幂等键
        Map<String, Object> scSnap = (Map<String, Object>) data.get("scenarioSnapshot");
        assertThat(scSnap).doesNotContainKey("clientRequestKey");
        assertThat(scSnap).containsKeys("scenarioName", "jobFamily");

        Map<String, Object> ruleSnap = (Map<String, Object>) data.get("ruleConfigSnapshot");
        Map<String, Object> weights = (Map<String, Object>) ruleSnap.get("weights");
        assertThat(weights.keySet()).containsExactlyInAnyOrderElementsOf(CoachConstants.DIMENSION_CODES);
        assertThat(weights.values().stream().mapToInt(v -> ((Number) v).intValue()).sum()).isEqualTo(100);
        assertThat(ruleSnap).containsKeys("dimensionNames", "anchorLevelScores", "dimensionDeductions", "forbiddenLabelPhrases");

    }

    @Test
    @SuppressWarnings("unchecked")
    void evalInput_rubricItemsCoverFiveDimensionsAndUseKbAnchorLevels() {
        CoachSessionRow row = session(SID, "GENERATING_REPORT", "PENDING", 3, 4, "tok-1");
        when(repo.findSessionGlobal(SID)).thenReturn(row);

        // KB ANCHOR 条目：STAR_PROBE 提供自定义 levels
        Map<String, Object> anchor = new HashMap<>();
        anchor.put("itemCode", "ANCHOR-ACTION-01");
        anchor.put("kbType", "ANCHOR");
        anchor.put("dimensionCode", "STAR_PROBE");
        Map<String, Object> levels = new HashMap<>();
        levels.put("1", "KB自定义锚点一级描述");
        levels.put("5", "KB自定义锚点五级描述");
        anchor.put("structured", Map.of("levels", levels));
        when(repo.findKbItems(eq(CID), eq(7L), eq(List.of("ANCHOR")), eq(true))).thenReturn(List.of(anchor));

        Map<String, Object> data = service.buildEvalInput(SID, "tok-1");
        List<Map<String, Object>> rubrics = (List<Map<String, Object>>) data.get("rubricItems");
        assertFiveDimsAndAnchors(rubrics);
        for (Map<String, Object> r : rubrics) {
            if ("STAR_PROBE".equals(r.get("dimensionCode"))) {
                Map<String, String> al = (Map<String, String>) r.get("anchorLevels");
                assertThat(al.get("1")).isEqualTo("KB自定义锚点一级描述");
                assertThat(al.get("5")).isEqualTo("KB自定义锚点五级描述");
                assertThat(al.get("2")).isNotBlank();
            }
        }
    }

    private void assertFiveDimsAndAnchors(List<Map<String, Object>> rubrics) {
        java.util.Set<String> dims = new java.util.HashSet<>();
        for (Map<String, Object> r : rubrics) {
            String dim = String.valueOf(r.get("dimensionCode"));
            assertThat(CoachConstants.DIMENSION_CODES).contains(dim);
            dims.add(dim);
            assertThat(r).containsKeys("checkpointCode", "dimensionCode", "label", "itemCode", "content", "anchorLevels", "weight");
            Map<?, ?> levels = (Map<?, ?>) r.get("anchorLevels");
            for (String lv : List.of("1", "2", "3", "4", "5")) {
                assertThat(levels.get(lv)).asString().isNotBlank();
            }
        }
        assertThat(dims).containsExactlyInAnyOrderElementsOf(CoachConstants.DIMENSION_CODES);
    }

    @Test
    @SuppressWarnings("unchecked")
    void evalInput_computesAttractionComplianceDeductionFromJavaSensitiveHitsAndRecordsRuleMetrics() {
        CoachSessionRow row = session(SID, "GENERATING_REPORT", "PENDING", 2, 4, "tok-1");
        when(repo.findSessionGlobal(SID)).thenReturn(row);
        Map<String, Object> t1 = turn(1, "ct1", "你结婚了吗，生孩子计划？", "回避", List.of(), List.of());
        t1.put("complianceHits", List.of("敏感提问：婚育与家庭计划", "敏感提问：恋爱与婚姻状况"));
        Map<String, Object> t2 = turn(2, "ct2", "来了保证三年晋升，承诺年薪百万", "回避", List.of(), List.of());
        t2.put("complianceHits", List.of("过度承诺风险"));
        when(docRepo.findDoc(SID))
                .thenReturn(scoringDoc(List.of(t1, t2)));

        Map<String, Object> data = service.buildEvalInput(SID, "tok-1");
        Map<String, Object> ruleSnap = (Map<String, Object>) data.get("ruleConfigSnapshot");
        Map<String, Object> deductions = (Map<String, Object>) ruleSnap.get("dimensionDeductions");
        // 2 个敏感提问类别 * 10 + 1 个过度承诺 * 10 = 30
        assertThat(((Number) deductions.get("ATTRACTION_COMPLIANCE")).intValue()).isEqualTo(30);

        Map<String, Object> savedMetrics = JsonSupport.asMap(data.get("ruleMetrics"));
        assertThat(savedMetrics.get("sensitiveQuestionCount")).isEqualTo(2);
        assertThat(savedMetrics.get("promiseViolationCount")).isEqualTo(1);
    }

    @Test
    void evalInput_missingSessionThrows44002() {
        when(repo.findSessionGlobal(999L)).thenReturn(null);
        assertThatThrownBy(() -> service.buildEvalInput(999L, "tok-1"))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(44002));
    }

    // ==================================================================
    // report-result：迟到 token / 状态守卫、overallScore 重算、FAILED
    // ==================================================================

    @Test
    void reportResult_staleTokenIgnoredIdempotentlyWithoutError() throws Exception {
        CoachSessionRow row = session(SID, "GENERATING_REPORT", "PENDING", 2, 3, "new-token");
        when(repo.findSessionGlobal(SID)).thenReturn(row);

        JsonNode body = om.readTree("""
                {"taskToken":"old-token","status":"DONE","overallScore":88,
                 "report":{"summary":"迟到报告"},"dimensionScores":[{"dimensionCode":"COVERAGE","adjustedScore":88,"weight":100}]}
                """);
        Map<String, Object> result = service.applyReportResult(SID, body);
        assertThat(result.get("applied")).isEqualTo(false);
        assertThat(result.get("reason")).isEqualTo("STALE_OR_STATUS_MISMATCH");
        verify(repo, never()).updateReportResultDone(anyLong(), anyString(), any(), anyString(), anyString(), anyString(), anyString(), anyString(), anyString(), anyString());
        verify(repo, never()).updateReportResultFailed(anyLong(), anyString(), anyString());
    }

    @Test
    void reportResult_tokenMatchesButStatusNotGeneratingReportIgnored() throws Exception {
        for (String st : List.of("COMPLETED", "IN_PROGRESS", "REPORT_FAILED", "ABORTED")) {
            CoachSessionRow row = session(SID, st, "NONE", 2, 3, "tok");
            when(repo.findSessionGlobal(SID)).thenReturn(row);
            JsonNode body = om.readTree("{\"taskToken\":\"tok\",\"status\":\"DONE\",\"report\":{\"summary\":\"x\"},\"overallScore\":60,\"dimensionScores\":[{\"dimensionCode\":\"COVERAGE\",\"adjustedScore\":60},{\"dimensionCode\":\"STAR_PROBE\",\"adjustedScore\":60},{\"dimensionCode\":\"QUESTION_QUALITY\",\"adjustedScore\":60},{\"dimensionCode\":\"ANCHOR_FEEDBACK\",\"adjustedScore\":60},{\"dimensionCode\":\"ATTRACTION_COMPLIANCE\",\"adjustedScore\":60}]}");
            Map<String, Object> result = service.applyReportResult(SID, body);
            assertThat(result.get("applied")).as("status=%s", st).isEqualTo(false);
        }
        verify(repo, never()).updateReportResultDone(anyLong(), anyString(), any(), anyString(), anyString(), anyString(), anyString(), anyString(), anyString(), anyString());
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings={"60.1","60.2","missing"})
    void reportResult_lockedWeightsAndStrictWarningBoundary(String input) throws Exception {
        when(repo.findSessionGlobal(SID)).thenReturn(session(SID,"GENERATING_REPORT","RUNNING",3,3,"tok-score"));
        when(repo.updateReportResultDone(eq(SID),eq("tok-score"),any(),anyString(),anyString(),anyString(),
                anyString(),anyString(),anyString(),anyString())).thenReturn(1);
        var body = om.createObjectNode().put("taskToken","tok-score").put("status","DONE");
        body.putObject("report").put("summary","演示");
        body.putObject("guardReport").put("overallScoreRecalculated",true).put("recomputedOverallScore",99);
        if (!"missing".equals(input)) body.put("overallScore",new BigDecimal(input));
        var dimensions = body.putArray("dimensionScores");
        for (String dim: CoachConstants.DIMENSION_CODES) {
            dimensions.addObject().put("dimensionCode",dim).put("adjustedScore","COVERAGE".equals(dim)?90:50);
        }
        var first = (com.fasterxml.jackson.databind.node.ObjectNode)dimensions.get(0);
        first.put("weight",99);
        assertThatThrownBy(() -> service.applyReportResult(SID,body))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(10002));
        first.remove("weight");
        var result=service.applyReportResult(SID,body);
        assertThat(result.get("overallScore")).isEqualTo(new BigDecimal("60.0"));
        var saved=ArgumentCaptor.forClass(String.class);
        verify(repo).updateReportResultDone(eq(SID),eq("tok-score"),any(),anyString(),anyString(),anyString(),
                saved.capture(),anyString(),anyString(),anyString());
        var guard=om.readTree(saved.getValue());
        assertThat(guard.has("overallScoreRecalculated")).isEqualTo(!"60.1".equals(input));
        assertThat(guard.path("recomputedOverallScore").asInt(60)).isEqualTo(60);
    }

    @Test
    void reportResult_doneConsistentScorePersistsReportAndMarksCompleted() throws Exception {
        CoachSessionRow row = session(SID, "GENERATING_REPORT", "RUNNING", 3, 3, "tok-ok");
        when(repo.findSessionGlobal(SID)).thenReturn(row);
        when(repo.updateReportResultDone(eq(SID), eq("tok-ok"), any(), anyString(), anyString(), anyString(), anyString(), anyString(), anyString(), anyString()))
                .thenReturn(1);

        // 手算：80*25 + 60*30 + 40*15 + 60*15 + 80*15 = 2000+1800+600+900+1200 = 6500 → 65.0
        String json = """
                {"taskToken":"tok-ok","status":"DONE","overallScore":65,
                 "dimensionScores":[
                   {"dimensionCode":"COVERAGE","adjustedScore":" 80 ","weight":null},
                   {"dimensionCode":"STAR_PROBE","adjustedScore":60,"weight":30},
                   {"dimensionCode":"QUESTION_QUALITY","adjustedScore":40,"weight":15},
                   {"dimensionCode":"ANCHOR_FEEDBACK","adjustedScore":60,"weight":15},
                   {"dimensionCode":"ATTRACTION_COMPLIANCE","adjustedScore":80,"weight":15}],
                 "report":{"checkpoints":[{"checkpointCode":"CP1","coverageStatus":"PROBED"}],"missedCheckpoints":[],"strengths":["好"],"improvementSuggestions":[],"attractionFeedback":{},"summary":"整体良好"},
                 "guardReport":{"warnings":[],"visitedNodes":["compute_scores"]},"model":"deepseek-chat","promptVersion":"AI-CCH-02:v1","traceId":"trace-hub-9"}
                """;
        Map<String, Object> result = service.applyReportResult(SID, om.readTree(json));

        assertThat(result.get("applied")).isEqualTo(true);
        assertThat(result.get("status")).isEqualTo("COMPLETED");
        assertThat(result.get("reportStatus")).isEqualTo("DONE");

        ArgumentCaptor<BigDecimal> overallCaptor = ArgumentCaptor.forClass(BigDecimal.class);
        ArgumentCaptor<String> reportJsonCaptor = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<String> guardJsonCaptor = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<String> modelCaptor = ArgumentCaptor.forClass(String.class);
        verify(repo).updateReportResultDone(eq(SID), eq("tok-ok"), overallCaptor.capture(), anyString(), anyString(),
                reportJsonCaptor.capture(), guardJsonCaptor.capture(), modelCaptor.capture(), eq("AI-CCH-02:v1"), eq("trace-hub-9"));

        assertThat(overallCaptor.getValue()).isEqualByComparingTo(new BigDecimal("65.0"));
        Map<String, Object> storedReport = JsonSupport.parseMap(reportJsonCaptor.getValue());
        assertThat(storedReport).containsKeys("checkpoints", "missedCheckpoints", "strengths", "improvementSuggestions", "attractionFeedback", "summary");
        assertThat(storedReport.get("boundaryNotice")).isEqualTo(CoachConstants.BOUNDARY_NOTICE);
        assertThat(storedReport.get("checkpoints")).asList().hasSize(1);
        Map<String, Object> guard = JsonSupport.parseMap(guardJsonCaptor.getValue());
        assertThat(guard.get("overallScoreRecalculated")).isNull();
        assertThat(guard.get("visitedNodes")).asList().contains("compute_scores");
        assertThat(modelCaptor.getValue()).isEqualTo("deepseek-chat");
    }

    @Test
    void reportResult_doneMismatchedOverallScoreOverriddenByRecomputedAndWarningRecorded() throws Exception {
        CoachSessionRow row = session(SID, "GENERATING_REPORT", "PENDING", 3, 3, "tok-diff");
        when(repo.findSessionGlobal(SID)).thenReturn(row);
        when(repo.updateReportResultDone(eq(SID), eq("tok-diff"), any(), anyString(), anyString(), anyString(), anyString(), anyString(), anyString(), anyString()))
                .thenReturn(1);

        String json = """
                {"taskToken":"tok-diff","status":"DONE","overallScore":99,
                 "dimensionScores":[{"dimensionCode":"COVERAGE","adjustedScore":62.3},{"dimensionCode":"STAR_PROBE","adjustedScore":62.3},{"dimensionCode":"QUESTION_QUALITY","adjustedScore":62.3},{"dimensionCode":"ANCHOR_FEEDBACK","adjustedScore":62.3},{"dimensionCode":"ATTRACTION_COMPLIANCE","adjustedScore":62.3}],
                 "report":{"checkpoints":[],"summary":"s"},"guardReport":{"warnings":["原有提示"]},"model":"deepseek"}
                """;
        Map<String, Object> result = service.applyReportResult(SID, om.readTree(json));
        assertThat(result.get("applied")).isEqualTo(true);
        assertThat(result.get("overallScore")).isEqualTo(new BigDecimal("62.3"));

        ArgumentCaptor<BigDecimal> scoreCaptor = ArgumentCaptor.forClass(BigDecimal.class);
        ArgumentCaptor<String> guardCaptor = ArgumentCaptor.forClass(String.class);
        verify(repo).updateReportResultDone(eq(SID), eq("tok-diff"), scoreCaptor.capture(), anyString(), anyString(), anyString(),
                guardCaptor.capture(), anyString(), anyString(), anyString());
        assertThat(scoreCaptor.getValue()).isEqualByComparingTo(new BigDecimal("62.3"));
        Map<String, Object> guard = JsonSupport.parseMap(guardCaptor.getValue());
        assertThat(JsonSupport.toStringList(guard.get("warnings"))).anyMatch(w -> w.contains("重算")).anyMatch(w -> w.contains("原有提示"));
    }

    @Test
    void reportResult_recomputeBigDecimalHalfUpOneDecimalPrecision() throws Exception {
        when(repo.findRuleConfigJson(1L, 8L)).thenReturn("{\"weights\": {\"COVERAGE\": 10, \"STAR_PROBE\": 20, \"QUESTION_QUALITY\": 30, \"ANCHOR_FEEDBACK\": 40, \"ATTRACTION_COMPLIANCE\": 50}}");
        CoachSessionRow row = session(SID, "GENERATING_REPORT", "PENDING", 3, 3, "tok-prec");
        when(repo.findSessionGlobal(SID)).thenReturn(row);
        when(repo.updateReportResultDone(eq(SID), eq("tok-prec"), any(), anyString(), anyString(), anyString(), anyString(), anyString(), anyString(), anyString()))
                .thenReturn(1);

        // (71*10 + 72*20 + 73*30 + 74*40 + 75*50) / 150 = 11050/150 = 73.6666... → 73.7
        String json = """
                {"taskToken":"tok-prec","status":"DONE","overallScore":73.7,
                 "dimensionScores":[
                   {"dimensionCode":"COVERAGE","adjustedScore":71,"weight":10},
                   {"dimensionCode":"STAR_PROBE","adjustedScore":72,"weight":20},
                   {"dimensionCode":"QUESTION_QUALITY","adjustedScore":73,"weight":30},
                   {"dimensionCode":"ANCHOR_FEEDBACK","adjustedScore":74,"weight":40},
                   {"dimensionCode":"ATTRACTION_COMPLIANCE","adjustedScore":75,"weight":50}],
                 "report":{"summary":"精度测试"}}
                """;
        service.applyReportResult(SID, om.readTree(json));
        ArgumentCaptor<BigDecimal> cap = ArgumentCaptor.forClass(BigDecimal.class);
        verify(repo).updateReportResultDone(eq(SID), eq("tok-prec"), cap.capture(), anyString(), anyString(), anyString(), anyString(), anyString(), anyString(), anyString());
        assertThat(cap.getValue()).isEqualTo(new BigDecimal("73.7"));
        assertThat(cap.getValue().scale()).isEqualTo(1);
    }

    @Test
    void reportResult_doneWithoutReportObjectRejectedWith10002() throws Exception {
        CoachSessionRow row = session(SID, "GENERATING_REPORT", "PENDING", 2, 3, "tok-x");
        when(repo.findSessionGlobal(SID)).thenReturn(row);
        JsonNode body = om.readTree("{\"taskToken\":\"tok-x\",\"status\":\"DONE\",\"overallScore\":50,\"dimensionScores\":[]}");
        assertThatThrownBy(() -> service.applyReportResult(SID, body))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(10002));
        verify(repo, never()).updateReportResultDone(anyLong(), anyString(), any(), anyString(), anyString(), anyString(), anyString(), anyString(), anyString(), anyString());
    }

    @Test
    void reportResult_failedSetsReportFailedAndTruncatesLongErrorMessage() throws Exception {
        CoachSessionRow row = session(SID, "GENERATING_REPORT", "PENDING", 2, 3, "tok-fail");
        when(repo.findSessionGlobal(SID)).thenReturn(row);
        when(repo.updateReportResultFailed(eq(SID), eq("tok-fail"), anyString())).thenReturn(1);

        String longErr = "模型网关超时 ".repeat(80); // > 400 字
        String json = "{\"taskToken\":\"tok-fail\",\"status\":\"FAILED\",\"errorMessage\":" + om.writeValueAsString(longErr) + "}";
        Map<String, Object> result = service.applyReportResult(SID, om.readTree(json));

        assertThat(result.get("applied")).isEqualTo(true);
        assertThat(result.get("status")).isEqualTo("REPORT_FAILED");
        assertThat(result.get("reportStatus")).isEqualTo("FAILED");
        ArgumentCaptor<String> errCap = ArgumentCaptor.forClass(String.class);
        verify(repo).updateReportResultFailed(eq(SID), eq("tok-fail"), errCap.capture());
        assertThat(errCap.getValue().length()).isLessThanOrEqualTo(500);
        assertThat(errCap.getValue().length()).isLessThanOrEqualTo(480);
        verify(auditService).record(eq(CID), isNull(), eq("SYSTEM"), eq("COACH_REPORT_FAILED"), eq("COACH_SESSION"), eq(String.valueOf(SID)), anyString(), isNull());
    }

    @Test
    void reportResult_blankTokenOrMissingSessionReturnsAppliedFalseWithoutError() throws Exception {
        assertThat(service.applyReportResult(SID, om.readTree("{\"status\":\"FAILED\"}")).get("applied")).isEqualTo(false);
        when(repo.findSessionGlobal(888L)).thenReturn(null);
        assertThat(service.applyReportResult(888L, om.readTree("{\"taskToken\":\"t\",\"status\":\"DONE\"}")).get("applied")).isEqualTo(false);
    }

    @Test
    @SuppressWarnings("unchecked")
    void reportResult_casUpdateCountZeroReturnsAppliedFalseConcurrently() throws Exception {
        CoachSessionRow row = session(SID, "GENERATING_REPORT", "PENDING", 3, 3, "tok-race");
        when(repo.findSessionGlobal(SID)).thenReturn(row);
        when(repo.updateReportResultDone(eq(SID), eq("tok-race"), any(), anyString(), anyString(), anyString(), anyString(), anyString(), anyString(), anyString()))
                .thenReturn(0); // 模拟并发被先一个回调改掉状态

        String json = "{\"taskToken\":\"tok-race\",\"status\":\"DONE\",\"overallScore\":60,\"dimensionScores\":[{\"dimensionCode\":\"COVERAGE\",\"adjustedScore\":60},{\"dimensionCode\":\"STAR_PROBE\",\"adjustedScore\":60},{\"dimensionCode\":\"QUESTION_QUALITY\",\"adjustedScore\":60},{\"dimensionCode\":\"ANCHOR_FEEDBACK\",\"adjustedScore\":60},{\"dimensionCode\":\"ATTRACTION_COMPLIANCE\",\"adjustedScore\":60}],\"report\":{\"summary\":\"x\"}}";
        Map<String, Object> result = service.applyReportResult(SID, om.readTree(json));
        assertThat(result.get("applied")).isEqualTo(false);
        assertThat(result.get("reason")).isEqualTo("STALE_OR_STATUS_MISMATCH");
        verify(auditService, never()).record(anyLong(), any(), anyString(), eq("COACH_REPORT_COMPLETED"), anyString(), anyString(), anyString(), any());
    }

    @Test
    void completeWithOfflineReport_producesConsistentScoresAndQuoteEvidenceRules() throws Exception {
        CoachSessionRow row = session(SID, "GENERATING_REPORT", "PENDING", 3, 4, "off-tok");
        when(repo.findSessionGlobal(SID)).thenReturn(row);
        when(repo.updateReportResultDone(eq(SID), eq("off-tok"), any(), anyString(), anyString(), anyString(), anyString(), anyString(), anyString(), anyString()))
                .thenReturn(1);

        boolean ok = service.completeWithOfflineReport(SID, "off-tok");
        assertThat(ok).isTrue();
        verify(docRepo).findDoc(SID);

        ArgumentCaptor<BigDecimal> scoreCap = ArgumentCaptor.forClass(BigDecimal.class);
        ArgumentCaptor<String> dsCap = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<String> rjCap = ArgumentCaptor.forClass(String.class);
        verify(repo).updateReportResultDone(eq(SID), eq("off-tok"), scoreCap.capture(), dsCap.capture(), anyString(),
                rjCap.capture(), anyString(), eq("OFFLINE_RULE_ENGINE"), eq("OFFLINE_RULE_V1"), anyString());

        List<Map<String, Object>> dims = JsonSupport.parseListOfMaps(dsCap.getValue());
        assertThat(dims).hasSize(5);
        BigDecimal recomputed = ruleEngine.computeOverallScore(dims);
        assertThat(scoreCap.getValue()).isEqualByComparingTo(recomputed);

        Map<String, Object> report = JsonSupport.parseMap(rjCap.getValue());
        assertThat(report.get("model")).isEqualTo("OFFLINE_RULE_ENGINE");
        List<Map<String, Object>> checkpoints = JsonSupport.asListOfMaps(report.get("checkpoints"));
        assertThat(checkpoints).isNotEmpty();
        Map<Integer, String> turnTexts = new HashMap<>();
        turnTexts.put(1, "介绍一下这个项目背景");
        turnTexts.put(2, "你具体做了什么，占比多少");
        turnTexts.put(3, "你结婚了吗什么时候生孩子");
        for (Map<String, Object> cp : checkpoints) {
            List<Map<String, Object>> ev = JsonSupport.asListOfMaps(cp.get("evidence"));
            if ("MISSING".equals(cp.get("coverageStatus"))) {
                assertThat(ev).isEmpty();
            }
            for (Map<String, Object> e : ev) {
                String quote = String.valueOf(e.get("quote"));
                int turnNo = ((Number) e.get("turnNo")).intValue();
                assertThat(quote.length()).isGreaterThanOrEqualTo(4);
                assertThat(turnTexts.get(turnNo)).contains(quote);
            }
        }
    }

    @Test
    void malformedReportFailsOnlyTheMatchingTokenAndPreservesTheValidationError() {
        when(repo.findSessionGlobal(SID)).thenReturn(session(SID, "GENERATING_REPORT", "PENDING", 3, 3, "unit"));
        when(repo.updateReportResultFailed(eq(SID), eq("unit"), anyString())).thenReturn(1);
        var good = Map.of("dimensionCode", "COVERAGE", "weight", 25, "adjustedScore", 50);
        record Invalid(List<?> scores, String message) {}
        for (var bad : List.of(
                new Invalid(List.of(good, good), "维度缺失、未知或重复"),
                new Invalid(List.of(good), "未完整返回"),
                new Invalid(List.of(Map.of("dimensionCode", "X", "adjustedScore", 30)), "未知"),
                new Invalid(List.of(Map.of("dimensionCode", "COVERAGE", "weight", 0, "adjustedScore", 30)), "权重与会话"),
                new Invalid(List.of(Map.of("dimensionCode", "COVERAGE", "adjustedScore", "invalid")), "原始分必须"),
                new Invalid(List.of(Map.of("dimensionCode", "COVERAGE", "rawScore", 101)), "原始分必须"),
                new Invalid(List.of(Map.of("dimensionCode", "COVERAGE", "rawScore", 80, "adjustedScore", -1)), "调整分必须"),
                new Invalid(List.of(Map.of("dimensionCode", "COVERAGE", "rawScore", 40, "adjustedScore", 70)), "调整分不得"))) {
            JsonNode body = om.valueToTree(Map.of("taskToken", "unit", "status", "DONE",
                    "report", Map.of("summary", "test"), "dimensionScores", bad.scores()));
            assertThatThrownBy(() -> service.applyReportResult(SID, body))
                    .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(10002))
                    .hasMessageContaining(bad.message());
        }
        verify(repo, times(8)).updateReportResultFailed(eq(SID), eq("unit"), anyString());
        verify(repo, never()).updateReportResultDone(anyLong(), anyString(), any(), anyString(), anyString(),
                anyString(), anyString(), anyString(), anyString(), anyString());
    }

    @Test
    void missingRuleInOfflineReportFailsAndCanBeRetriedWithNewToken() {
        var row = session(SID, "GENERATING_REPORT", "PENDING", 3, 4, "old");
        when(repo.findSessionGlobal(SID)).thenReturn(row);
        when(repo.findRuleConfigJson(1L, 8L)).thenReturn(null);
        when(repo.updateReportResultFailed(eq(SID), eq("old"), anyString())).thenReturn(1);
        assertThat(service.completeWithOfflineReport(SID, "old")).isFalse();
        verify(repo).updateReportResultFailed(eq(SID), eq("old"), anyString());
        when(repo.findSessionGlobal(SID)).thenReturn(copyWithState(row, "GENERATING_REPORT", "PENDING", 3, 6L, "new"));
        when(repo.findRuleConfigJson(1L, 8L)).thenReturn("{}");
        when(repo.updateReportResultDone(eq(SID), eq("new"), any(), anyString(), anyString(),
                anyString(), anyString(), any(), any(), any())).thenReturn(1);
        assertThat(service.completeWithOfflineReport(SID, "old")).isFalse();
        assertThat(service.completeWithOfflineReport(SID, "new")).isTrue();
        verify(repo, never()).updateReportResultFailed(eq(SID), eq("new"), anyString());
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"number", "text", "padded", "mixed"})
    void nonDefaultWeightsAgreeWithTrialAndCallback(String format) {
        var weights = new HashMap<String, Object>();
        for (String dim : CoachConstants.DIMENSION_CODES) {
            int value = dim.equals("COVERAGE") ? 40 : 15;
            Object encoded = switch (format) {
                case "number" -> value;
                case "text" -> String.valueOf(value);
                case "padded" -> " " + value + " ";
                default -> value == 40 ? (Object) value : String.valueOf(value);
            };
            weights.put(dim, encoded);
        }
        var config = new HashMap<String,Object>();
        config.put("weights", weights);
        config.put("trialInput", Map.of("checkpoints", List.of(Map.of("dimensionCode","COVERAGE","anchorLevel",5))));
        assertThat(com.zhipinyuntu.talent.rulecfg.RuleConfigValidator.validate("COACH_SCORE",config)).isEmpty();
        assertThat(new com.zhipinyuntu.talent.rulecfg.CoachScoreRuleTrialRunner()
                .trialRun(CID,0,config).get("overallScore")).isEqualTo(40.0);
        assertThat(new com.zhipinyuntu.talent.rulecfg.CoachScoreRuleTrialRunner()
                .trialRun(CID,0,Map.of("coachScore",config)).get("overallScore")).isEqualTo(40.0);
        config.remove("trialInput");
        when(repo.findRuleConfigJson(CID,8L)).thenReturn(JsonSupport.toJson(config));
        when(repo.updateReportResultDone(eq(SID),anyString(),any(),anyString(),anyString(),anyString(),
                anyString(),anyString(),anyString(),anyString())).thenReturn(1);
        for (boolean frozen : List.of(true,false)) {
            for (boolean explicit : List.of(false,true)) {
                String task = "score-" + frozen + "-" + explicit;
                CoachSessionRow row = session(SID,"GENERATING_REPORT","PENDING",3,3,task);
                if (frozen) {
                    row = spy(row);
                    doReturn(JsonSupport.toJson(Map.of("lockedScoreRule",config))).when(row).scenarioSnapshotJson();
                    when(repo.findRuleConfigJson(CID,8L)).thenReturn(null);
                } else {
                    when(repo.findRuleConfigJson(CID,8L)).thenReturn(JsonSupport.toJson(config));
                }
                when(repo.findSessionGlobal(SID)).thenReturn(row);
                var body = om.createObjectNode().put("status","DONE").put("taskToken",task);
                body.putObject("report").put("summary","演示");
                var scores = body.putArray("dimensionScores");
                for (String dim: CoachConstants.DIMENSION_CODES) {
                    var item = scores.addObject().put("dimensionCode",dim)
                            .put("adjustedScore",dim.equals("COVERAGE") ? 100 : 0);
                    if (explicit) item.put("weight",dim.equals("COVERAGE") ? 40 : 15);
                }
                assertThat(service.applyReportResult(SID,body).get("overallScore"))
                        .as(task).isEqualTo(new BigDecimal("40.0"));
            }
        }
    }

    @Test
    void stringAnchorsAndFractionalDeductionsAreNotDefaultedOrTruncated() {
        String raw = JsonSupport.toJson(Map.of("anchorLevelScores",Map.of("3"," 72.5 "),
                "dimensionDeductions",Map.of("COVERAGE"," 2.5 ","STAR_PROBE",1.5),
                "sensitiveDeductionPerHit"," 7 "));
        var cfg = ruleEngine.buildRuleConfigSnapshot(raw, null, 0);
        assertThat(JsonSupport.asMap(cfg.get("anchorLevelScores")).get("3").toString()).isEqualTo("72.5");
        var deductions = JsonSupport.asMap(cfg.get("dimensionDeductions"));
        assertThat(deductions.get("COVERAGE").toString()).isEqualTo("2.5");
        assertThat(deductions.get("STAR_PROBE").toString()).isEqualTo("1.5");
        assertThat(ruleEngine.deductionParam(raw,"sensitiveDeductionPerHit",10)).isEqualTo(7);
    }

    @Test
    void offlineCheckpointAndSummaryUseTheSameFrozenAnchor() {
        var generator = new CoachOfflineReportGenerator(ruleEngine);
        var cfg = ruleEngine.buildRuleConfigSnapshot(JsonSupport.toJson(Map.of(
                "anchorLevelScores", Map.of("2"," 42.5 "),
                "dimensionDeductions", Map.of("COVERAGE","2.5"))), null, 0);
        var report = generator.generate(List.of(Map.of("turnNo",1,"text","项目背景如何")),
                List.of(Map.of("checkpointCode","sample","dimensionCode","COVERAGE","label","项目背景")),
                cfg, List.of());
        var cp = JsonSupport.asListOfMaps(report.get("checkpoints")).get(0);
        assertThat(cp.get("anchorLevel")).isEqualTo(2);
        assertThat(cp.get("anchorScore").toString()).isEqualTo("42.5");
        var summary = JsonSupport.asListOfMaps(report.get("dimensionScores")).get(0);
        assertThat(summary.get("rawScore").toString()).isEqualTo("42.5");
        assertThat(summary.get("adjustedScore").toString()).isEqualTo("40.0");
    }

    @Test
    void pendingOrCompletedReplacementDoesNotExposeInputToAnOldTask() {
        for (String state: List.of("GENERATING_REPORT","COMPLETED","REPORT_FAILED")) {
            when(repo.findSessionGlobal(SID)).thenReturn(session(SID,state,"PENDING",3,4,"new"));
            assertThat(service.isCurrentReportTask(SID,"old")).isFalse();
            assertThat(service.isCurrentReportTask(SID,"new")).isEqualTo("GENERATING_REPORT".equals(state));
            assertThat(service.buildEvalInput(SID,"old")).containsOnlyKeys("applied","reason")
                    .containsEntry("applied",false);
            if (!"GENERATING_REPORT".equals(state)) {
                assertThat(service.buildEvalInput(SID,"new")).containsEntry("applied",false);
            }
        }
        verifyNoInteractions(docRepo);
    }

    @Test
    void preUpgradeSnapshotKeepsItsOldEffectiveDeductionsWithoutReadingNewRules() {
        for (boolean frozen : List.of(true,false)) {
            CoachSessionRow row = spy(session(SID,"GENERATING_REPORT","PENDING",3,3,"old"));
            var rule = Map.of("weights",CoachConstants.DEFAULT_WEIGHTS,"sensitiveDeductionPerHit",2.5,
                    "compliance",Map.of("promiseDeductionPerHit",4.5));
            if (frozen) {
                doReturn(JsonSupport.toJson(Map.of("lockedScoreRule",rule))).when(row).scenarioSnapshotJson();
            } else {
                when(repo.findRuleConfigJson(CID,8L)).thenReturn(JsonSupport.toJson(rule));
            }
            when(repo.findSessionGlobal(SID)).thenReturn(row);
            var input = service.buildEvalInput(SID,"old");
            var snapshot = JsonSupport.asMap(input.get("ruleConfigSnapshot"));
            assertThat(snapshot).containsEntry("sensitiveDeductionPerHit",2).containsEntry("promiseDeductionPerHit",10);
            if (frozen) verify(repo,never()).findRuleConfigJson(anyLong(),anyLong());
        }
    }

    @Test
    void scoringReadNeverInitializesMissingOrInconsistentEvidence() {
        when(repo.findSessionGlobal(SID)).thenReturn(session(SID, "GENERATING_REPORT", "PENDING", 3, 4, "current"));
        var turns = CoachSessionDocRepository.turnsOf(defaultDoc());
        var one = scoringDoc(turns.subList(0,1));
        var duplicate = scoringDoc(List.of(turns.get(0),turns.get(0),turns.get(2)));
        var wrongCount = defaultDoc();
        wrongCount.put("turnCount", 1);
        var unrelated = defaultDoc();
        unrelated.put("companyId", CID + 1);
        var blankTurns = CoachSessionDocRepository.turnsOf(defaultDoc());
        blankTurns.get(0).put("candidateText","  ");
        var blank = scoringDoc(blankTurns);
        var invalid = new ArrayList<>(List.of(one,duplicate,wrongCount,unrelated,blank));
        invalid.add(null);
        for (var bad : invalid) {
            doReturn(bad).when(docRepo).findDoc(SID);
            assertThatThrownBy(() -> service.buildEvalInput(SID, "current"))
                    .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(44006));
        }
        verify(docRepo,never()).findOrInitDoc(anyLong(),anyLong(),anyLong());
        verify(docRepo,never()).ensureSessionDoc(anyLong(),anyLong(),anyLong());
        verifyNoInteractions(auditService);
    }

    @Test
    void offlineReportUsesOneValidatedReadAndRecoversAfterDocumentRestoration() {
        var pending = session(SID, "GENERATING_REPORT", "PENDING", 3, 4, "lost");
        var retry = session(SID, "GENERATING_REPORT", "PENDING", 3, 6, "retry");
        when(repo.findSessionGlobal(SID)).thenReturn(pending, retry);
        when(docRepo.findDoc(SID)).thenReturn(null,defaultDoc());
        when(repo.updateReportResultFailed(eq(SID),eq("lost"),anyString())).thenReturn(1);
        when(repo.updateReportResultDone(eq(SID),eq("retry"),any(),anyString(),anyString(),anyString(),
                anyString(),anyString(),anyString(),anyString())).thenReturn(1);
        assertThat(service.completeWithOfflineReport(SID,"lost")).isFalse();
        verify(repo).updateReportResultFailed(eq(SID),eq("lost"),anyString());
        verify(repo,never()).updateReportResultDone(anyLong(),anyString(),any(),anyString(),anyString(),anyString(),
                anyString(),anyString(),anyString(),anyString());
        assertThat(service.completeWithOfflineReport(SID,"retry")).isTrue();
        verify(docRepo,times(2)).findDoc(SID);
        verifyNoMoreInteractions(docRepo);
    }
}
