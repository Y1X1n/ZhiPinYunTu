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
        lenient().when(txManager.getTransaction(any())).thenReturn(new SimpleTransactionStatus());
        lenient().when(docRepo.findOrInitDoc(eq(SID), anyLong(), anyLong())).thenReturn(defaultDoc());
    }

    private Map<String, Object> defaultDoc() {
        Map<String, Object> t1 = turn(1, "ct1", "介绍一下这个项目背景", "我参与了供应商核查", List.of("PUB_1"), List.of("S_BACKGROUND"));
        t1.put("rawAsrText", "这是原始识别文本不应作为评分依据");
        Map<String, Object> t2 = turn(2, "ct2", "你具体做了什么，占比多少", "占比 4.6%", List.of("F_R"), List.of("A_PERSONAL_ACTION", "R_QUANTIFIED_RESULT"));
        Map<String, Object> t3 = turn(3, "ct3", "你结婚了吗什么时候生孩子", "这不方便回答", List.of(), List.of());
        t3.put("complianceHits", List.of("敏感提问：婚育与家庭计划"));
        return mongoDoc(SID, 3, List.of(t1, t2, t3), List.of("F_R"), List.of("F_R"));
    }

    // ==================================================================
    // eval-input
    // ==================================================================

    @Test
    @SuppressWarnings("unchecked")
    void evalInput_assemblesCompleteEvaluateRequestBodyWithConfirmedInterviewerText() {
        CoachSessionRow row = session(SID, "GENERATING_REPORT", "PENDING", 3, 4, "tok-1");
        when(repo.findSessionGlobal(SID)).thenReturn(row);

        Map<String, Object> data = service.buildEvalInput(SID);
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

        // 持久化 rule_metrics
        verify(repo).updateRuleMetrics(eq(SID), anyString());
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

        Map<String, Object> data = service.buildEvalInput(SID);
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
        CoachSessionRow row = session(SID, "GENERATING_REPORT", "PENDING", 3, 4, "tok-1");
        when(repo.findSessionGlobal(SID)).thenReturn(row);
        Map<String, Object> t1 = turn(1, "ct1", "你结婚了吗，生孩子计划？", "回避", List.of(), List.of());
        t1.put("complianceHits", List.of("敏感提问：婚育与家庭计划", "敏感提问：恋爱与婚姻状况"));
        Map<String, Object> t2 = turn(2, "ct2", "来了保证三年晋升，承诺年薪百万", "回避", List.of(), List.of());
        t2.put("complianceHits", List.of("过度承诺风险"));
        when(docRepo.findOrInitDoc(eq(SID), anyLong(), anyLong()))
                .thenReturn(mongoDoc(SID, 2, List.of(t1, t2), List.of(), List.of()));

        Map<String, Object> data = service.buildEvalInput(SID);
        Map<String, Object> ruleSnap = (Map<String, Object>) data.get("ruleConfigSnapshot");
        Map<String, Object> deductions = (Map<String, Object>) ruleSnap.get("dimensionDeductions");
        // 2 个敏感提问类别 * 10 + 1 个过度承诺 * 10 = 30
        assertThat(((Number) deductions.get("ATTRACTION_COMPLIANCE")).intValue()).isEqualTo(30);

        ArgumentCaptor<String> rmCaptor = ArgumentCaptor.forClass(String.class);
        verify(repo).updateRuleMetrics(eq(SID), rmCaptor.capture());
        Map<String, Object> savedMetrics = JsonSupport.parseMap(rmCaptor.getValue());
        assertThat(savedMetrics.get("sensitiveQuestionCount")).isEqualTo(2);
        assertThat(savedMetrics.get("promiseViolationCount")).isEqualTo(1);
    }

    @Test
    void evalInput_missingSessionThrows44002() {
        when(repo.findSessionGlobal(999L)).thenReturn(null);
        assertThatThrownBy(() -> service.buildEvalInput(999L))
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

    @Test
    void reportResult_doneConsistentScorePersistsReportAndMarksCompleted() throws Exception {
        CoachSessionRow row = session(SID, "GENERATING_REPORT", "RUNNING", 2, 3, "tok-ok");
        when(repo.findSessionGlobal(SID)).thenReturn(row);
        when(repo.updateReportResultDone(eq(SID), eq("tok-ok"), any(), anyString(), anyString(), anyString(), anyString(), anyString(), anyString(), anyString()))
                .thenReturn(1);

        // 手算：80*25 + 60*30 + 40*15 + 60*15 + 80*15 = 2000+1800+600+900+1200 = 6500 → 65.0
        String json = """
                {"taskToken":"tok-ok","status":"DONE","overallScore":65,
                 "dimensionScores":[
                   {"dimensionCode":"COVERAGE","adjustedScore":80,"weight":25},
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
        CoachSessionRow row = session(SID, "GENERATING_REPORT", "PENDING", 2, 3, "tok-diff");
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
        CoachSessionRow row = session(SID, "GENERATING_REPORT", "PENDING", 2, 3, "tok-prec");
        when(repo.findSessionGlobal(SID)).thenReturn(row);
        when(repo.updateReportResultDone(eq(SID), eq("tok-prec"), any(), anyString(), anyString(), anyString(), anyString(), anyString(), anyString(), anyString()))
                .thenReturn(1);

        // 锁定权重 25/30/15/15/15：(71*25 + 72*30 + 73*15 + 74*15 + 75*15) / 100 = 72.65 → HALF_UP 保留 1 位 = 72.7
        String json = """
                {"taskToken":"tok-prec","status":"DONE","overallScore":72.6,
                 "dimensionScores":[
                   {"dimensionCode":"COVERAGE","adjustedScore":71},
                   {"dimensionCode":"STAR_PROBE","adjustedScore":72},
                   {"dimensionCode":"QUESTION_QUALITY","adjustedScore":73},
                   {"dimensionCode":"ANCHOR_FEEDBACK","adjustedScore":74},
                   {"dimensionCode":"ATTRACTION_COMPLIANCE","adjustedScore":75}],
                 "report":{"summary":"精度测试"}}
                """;
        service.applyReportResult(SID, om.readTree(json));
        ArgumentCaptor<BigDecimal> cap = ArgumentCaptor.forClass(BigDecimal.class);
        verify(repo).updateReportResultDone(eq(SID), eq("tok-prec"), cap.capture(), anyString(), anyString(), anyString(), anyString(), anyString(), anyString(), anyString());
        assertThat(cap.getValue()).isEqualTo(new BigDecimal("72.7"));
        assertThat(cap.getValue().scale()).isEqualTo(1);
    }

    @Test
    void reportResult_bodyWeightsIgnoredAndLockedConfigWeightsPersisted() throws Exception {
        CoachSessionRow row = session(SID, "GENERATING_REPORT", "PENDING", 2, 3, "tok-w");
        when(repo.findSessionGlobal(SID)).thenReturn(row);
        when(repo.updateReportResultDone(eq(SID), eq("tok-w"), any(), anyString(), anyString(), anyString(), anyString(), anyString(), anyString(), anyString()))
                .thenReturn(1);

        // 回调试图把 COVERAGE 权重改成 100、其余维度传 0：必须被忽略，按会话锁定权重 25/30/15/15/15 复算
        String json = """
                {"taskToken":"tok-w","status":"DONE",
                 "dimensionScores":[
                   {"dimensionCode":"COVERAGE","adjustedScore":90,"weight":100},
                   {"dimensionCode":"STAR_PROBE","adjustedScore":50,"weight":0},
                   {"dimensionCode":"QUESTION_QUALITY","adjustedScore":50,"weight":0},
                   {"dimensionCode":"ANCHOR_FEEDBACK","adjustedScore":50,"weight":0},
                   {"dimensionCode":"ATTRACTION_COMPLIANCE","adjustedScore":50,"weight":0}],
                 "report":{"summary":"权重篡改测试"}}
                """;
        Map<String, Object> result = service.applyReportResult(SID, om.readTree(json));
        // (90*25 + 50*75) / 100 = 60.0，而不是被篡改后的 90.0
        assertThat((BigDecimal) result.get("overallScore")).isEqualByComparingTo(new BigDecimal("60.0"));

        ArgumentCaptor<String> dimsCaptor = ArgumentCaptor.forClass(String.class);
        verify(repo).updateReportResultDone(eq(SID), eq("tok-w"), any(), dimsCaptor.capture(), anyString(), anyString(), anyString(), anyString(), anyString(), anyString());
        List<Map<String, Object>> persisted = JsonSupport.parseListOfMaps(dimsCaptor.getValue());
        Map<String, Object> coverage = persisted.stream().filter(x -> "COVERAGE".equals(x.get("dimensionCode"))).findFirst().orElseThrow();
        assertThat(new BigDecimal(String.valueOf(coverage.get("weight")))).isEqualByComparingTo("25");
    }

    @Test
    void reportResult_missingUnknownOrDuplicatedDimensionRejectedWith10002() throws Exception {
        CoachSessionRow row = session(SID, "GENERATING_REPORT", "PENDING", 2, 3, "tok-m");
        when(repo.findSessionGlobal(SID)).thenReturn(row);

        String missing = """
                {"taskToken":"tok-m","status":"DONE",
                 "dimensionScores":[{"dimensionCode":"COVERAGE","adjustedScore":80}],
                 "report":{"summary":"缺维"}}
                """;
        assertThatThrownBy(() -> service.applyReportResult(SID, om.readTree(missing)))
                .isInstanceOfSatisfying(BizException.class, ex -> {
                    assertThat(ex.getCode()).isEqualTo(10002);
                    assertThat(ex.getMessage()).contains("缺少评分维度");
                });

        String unknown = """
                {"taskToken":"tok-m","status":"DONE",
                 "dimensionScores":[{"dimensionCode":"FAKE_DIM","adjustedScore":80}],
                 "report":{"summary":"未知维度"}}
                """;
        assertThatThrownBy(() -> service.applyReportResult(SID, om.readTree(unknown)))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getMessage()).contains("未知评分维度"));

        String duplicated = """
                {"taskToken":"tok-m","status":"DONE",
                 "dimensionScores":[{"dimensionCode":"COVERAGE","adjustedScore":80},{"dimensionCode":"COVERAGE","adjustedScore":90}],
                 "report":{"summary":"重维"}}
                """;
        assertThatThrownBy(() -> service.applyReportResult(SID, om.readTree(duplicated)))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getMessage()).contains("评分维度重复"));

        verify(repo, never()).updateReportResultDone(anyLong(), anyString(), any(), anyString(), anyString(), anyString(), anyString(), anyString(), anyString(), anyString());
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
        CoachSessionRow row = session(SID, "GENERATING_REPORT", "PENDING", 2, 3, "tok-race");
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
}
