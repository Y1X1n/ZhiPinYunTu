package com.zhipinyuntu.talent.inventory.approval;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.zhipinyuntu.common.mq.EventPublisher;
import com.zhipinyuntu.talent.audit.TalentAuditService;
import com.zhipinyuntu.talent.auth.TalentAccessGuard;
import com.zhipinyuntu.talent.auth.TalentContext;
import com.zhipinyuntu.talent.auth.TalentPermissionCatalog;
import com.zhipinyuntu.talent.config.TalentProperties;
import com.zhipinyuntu.talent.inventory.approval.InventoryInsightRepository.InsightBatch;
import com.zhipinyuntu.talent.inventory.approval.InventoryInsightRepository.IssueBrief;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class InventoryInsightServiceTest {

    private final InventoryInsightRepository repository = mock(InventoryInsightRepository.class);
    private final TalentAccessGuard guard = mock(TalentAccessGuard.class);
    private final TalentProperties properties = new TalentProperties();
    private final EventPublisher eventPublisher = mock(EventPublisher.class);
    private final ObjectMapper objectMapper = new ObjectMapper();
    private final InventoryInsightService service = new InventoryInsightService(
            repository, guard, properties, eventPublisher, objectMapper);

    private static final String STATS_JSON = """
            {
              "headcount": 120, "validPerfDenominator": 120,
              "perfDist": [
                {"key":"S","label":"S（卓越）","count":12,"numerator":12,"denominator":120,"pct":10.0},
                {"key":"A","label":"A（优秀）","count":36,"numerator":36,"denominator":120,"pct":30.0},
                {"key":"B","label":"B（良好）","count":72,"numerator":72,"denominator":120,"pct":60.0}
              ],
              "potentialDist": [
                {"key":"HIGH","label":"高潜力","count":36,"numerator":36,"denominator":120,"pct":30.0},
                {"key":"MEDIUM","label":"中潜力","count":84,"numerator":84,"denominator":120,"pct":70.0}
              ],
              "succession": {"summary": {"keyPositionCount": 10, "noSuccessorCount": 3, "coveragePct": 70.0}}
            }
            """;

    private TalentContext allScopeCtx() {
        return new TalentContext(7L, 1L, Set.of("HR_MANAGER"), Set.of(), true, List.of(), null);
    }

    private InsightBatch batch(String status, String activeToken, String aiJson, String guardJson) {
        return new InsightBatch(10L, 1L, 1, 100L, null, "d".repeat(64),
                STATS_JSON, "{\"blockerCount\":1}", status, activeToken, aiJson, guardJson,
                "2026-12-10T10:00:00Z");
    }

    private List<IssueBrief> twoIssues() {
        return List.of(
                new IssueBrief(10L, "R05", "BLOCKER", "OPEN", "IB", "部门上报人数与底表不一致差2人", null, 3),
                new IssueBrief(11L, "R07", "WARNING", "OPEN", "POS1", "高潜占比偏离参考区间", 28.5, 1));
    }

    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> castList(Object o) {
        return (List<Map<String, Object>>) o;
    }

    @Test
    void insightInputContainsSection64ContractFieldsAndNonNullNumericFacts() {
        when(repository.findBatch(10L)).thenReturn(Optional.of(batch("PENDING", "tok1", null, null)));
        when(repository.findInsightIssues(10L, 1)).thenReturn(twoIssues());
        when(repository.findRuleConfigVersion(100L)).thenReturn(Optional.of(7));

        Map<String, Object> data = service.insightInput(10L);

        assertThat(data.get("traceId")).isInstanceOf(String.class).isNotNull();
        assertThat(data.get("batchId")).isEqualTo(10L);
        assertThat(data.get("dataHash")).isEqualTo("d".repeat(64));
        assertThat(data.get("ruleConfigVersion")).isEqualTo(7);

        Map<String, Object> factsSnapshot = (Map<String, Object>) data.get("factsSnapshot");
        assertThat(factsSnapshot.get("summaryText")).isInstanceOf(String.class);
        List<Map<String, Object>> catalog = castList(factsSnapshot.get("factCatalog"));
        assertThat(catalog.size()).isGreaterThanOrEqualTo(6);

        Set<String> factIds = catalog.stream().map(f -> (String) f.get("factId")).collect(Collectors.toSet());
        assertThat(factIds).contains("f_headcount", "f_high_potential_pct", "f_perf_above_a_pct",
                "f_key_positions", "f_no_successor", "f_open_issues", "f_blocker_issues", "f_warning_issues",
                "issue_10", "issue_11");
        for (Map<String, Object> fact : catalog) {
            assertThat(fact.get("numericValue")).isInstanceOf(Double.class);
            assertThat(fact.get("valueText")).isNotNull();
        }

        Map<String, Object> hp = catalog.stream()
                .filter(f -> "f_high_potential_pct".equals(f.get("factId"))).findFirst().orElseThrow();
        assertThat(hp.get("valueText")).isEqualTo("30.0% (36/120)");
        assertThat(hp.get("numericValue")).isEqualTo(30.0);

        List<Map<String, Object>> baseline = castList(data.get("baselinePendingItems"));
        assertThat(baseline).hasSize(2);
        assertThat(baseline.get(0).get("pendingItemId")).isEqualTo("issue_10");
        assertThat(baseline.get(0).get("bizKey")).isEqualTo("IB");
        assertThat((String) baseline.get(0).get("label")).hasSizeLessThanOrEqualTo(60);
    }

    @Test
    void insightInputProvidesNonEmptyBaselineAndNumericFallbacksWhenIssuesSparse() {
        when(repository.findBatch(10L)).thenReturn(Optional.of(batch("NONE", null, null, null)));
        when(repository.findInsightIssues(10L, 1)).thenReturn(List.of());
        when(repository.findRuleConfigVersion(100L)).thenReturn(Optional.empty());

        Map<String, Object> data = service.insightInput(10L);
        assertThat(data.get("ruleConfigVersion")).isEqualTo(1);
        List<Map<String, Object>> baseline = castList(data.get("baselinePendingItems"));
        assertThat(baseline).hasSize(1);
        assertThat(baseline.get(0).get("pendingItemId")).isEqualTo("baseline_review_scope");
        assertThat(baseline.get(0).get("detail")).isEqualTo("建议复核关键岗位后备名单是否已线下确认");

        // 有 issue 但 metricValue 与 rowIndex 都为 null 时 numericValue 仍非 null
        when(repository.findInsightIssues(10L, 1)).thenReturn(List.of(
                new IssueBrief(77L, "R09", "INFO", "OPEN", null, "后备缺口提示", null, null)));
        Map<String, Object> data2 = service.insightInput(10L);
        Map<String, Object> facts2 = (Map<String, Object>) data2.get("factsSnapshot");
        List<Map<String, Object>> cat2 = castList(facts2.get("factCatalog"));
        assertThat(cat2).allSatisfy(f -> assertThat(f.get("numericValue")).isInstanceOf(Double.class));
    }

    @Test
    void onlineGenerateMarksPendingAndPublishesKafkaAfterCommit() {
        properties.setOfflineRuleMode(false);
        when(guard.require(TalentPermissionCatalog.INV_CALIBRATE)).thenReturn(allScopeCtx());
        when(repository.findBatch(org.mockito.ArgumentMatchers.anyLong(), org.mockito.ArgumentMatchers.eq(10L))).thenReturn(Optional.of(batch("NONE", null, null, null)));

        Map<String, Object> out = service.generate(10L, Map.of("force", false));

        assertThat(out.get("insightStatus")).isEqualTo("PENDING");
        String token = (String) out.get("taskToken");
        assertThat(token).isNotBlank();
        verify(repository).markInsightPending(10L, token);
        verify(eventPublisher).publish(eq("zpy.talent.insight.requested"), eq("talent.insight.requested"),
                argThat(payload -> payload instanceof Map<?, ?> m
                        && Long.valueOf(10L).equals(m.get("batchId"))
                        && token.equals(m.get("taskToken"))
                        && ("d".repeat(64)).equals(m.get("dataHash"))));
        verify(repository, never()).saveOfflineInsight(eq(10L), anyString(), anyString());
    }

    @Test
    void offlineGenerateSavesDoneRuleTemplateInsightWithoutKafka() throws Exception {
        properties.setOfflineRuleMode(true);
        when(guard.require(TalentPermissionCatalog.INV_CALIBRATE)).thenReturn(allScopeCtx());
        when(repository.findBatch(org.mockito.ArgumentMatchers.anyLong(), org.mockito.ArgumentMatchers.eq(10L))).thenReturn(Optional.of(batch("NONE", null, null, null)));
        when(repository.findInsightIssues(10L, 1)).thenReturn(twoIssues());

        Map<String, Object> out = service.generate(10L, Map.of("force", true));
        assertThat(out.get("insightStatus")).isEqualTo("DONE");

        ArgumentCaptor<String> aiCaptor = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<String> guardCaptor = ArgumentCaptor.forClass(String.class);
        verify(repository).saveOfflineInsight(eq(10L), aiCaptor.capture(), guardCaptor.capture());
        verify(eventPublisher, never()).publish(eq("zpy.talent.insight.requested"), anyString(), any());

        Map<String, Object> ai = objectMapper.readValue(aiCaptor.getValue(), new TypeReference<>() { });
        assertThat(ai.get("summarySource")).isEqualTo("RULE_TEMPLATE");
        assertThat(ai.get("model")).isEqualTo("OFFLINE_RULE_ENGINE");
        assertThat(ai.get("factsSummary")).isInstanceOf(String.class).isNotNull();

        List<Map<String, Object>> clues = castList(ai.get("analysisClues"));
        assertThat(clues).hasSizeBetween(1, 2);
        Set<String> validFactIds = Set.of("f_headcount", "f_high_potential_pct", "f_perf_above_a_pct",
                "f_key_positions", "f_no_successor", "f_open_issues", "f_blocker_issues", "f_warning_issues");
        for (Map<String, Object> c : clues) {
            List<String> refs = (List<String>) c.get("factRefs");
            assertThat(refs).isNotEmpty().allMatch(validFactIds::contains);
        }

        List<Map<String, Object>> pv = castList(ai.get("pendingVerification"));
        assertThat(pv).extracting(m -> m.get("pendingItemId"))
                .containsExactly("issue_10", "issue_11");
        assertThat(objectMapper.readValue(guardCaptor.getValue(), Map.class)).containsEntry("droppedClues", 0);
    }

    @Test
    void insightResultRejectsStaleTokenWithoutOverwriting() {
        when(repository.findBatchForUpdate(10L)).thenReturn(Optional.of(batch("PENDING", "tok-new", null, null)));

        Map<String, Object> out = service.insightResult(10L, Map.of(
                "taskToken", "tok-old", "status", "DONE", "dataHash", "d".repeat(64),
                "aiInsight", Map.of("factsSummary", "迟到结果")));

        assertThat(out.get("applied")).isEqualTo(false);
        verify(repository, never()).applyInsightDone(eq(10L), anyString(), any());
        verify(repository, never()).applyInsightFailed(10L);
    }

    @Test
    void insightResultRejectsDataHashMismatchOnDone() {
        when(repository.findBatchForUpdate(10L)).thenReturn(Optional.of(batch("PENDING", "tok1", null, null)));

        Map<String, Object> out = service.insightResult(10L, Map.of(
                "taskToken", "tok1", "status", "DONE", "dataHash", "old-hash",
                "aiInsight", Map.of("factsSummary", "旧数据摘要")));

        assertThat(out.get("applied")).isEqualTo(false);
        verify(repository, never()).applyInsightDone(eq(10L), anyString(), any());
    }

    @Test
    void insightResultAppliesMatchingDoneAndUsesFallbackGuardReport() {
        when(repository.findBatchForUpdate(10L)).thenReturn(Optional.of(batch("PENDING", "tok1", null, null)));

        Map<String, Object> aiInsight = new java.util.LinkedHashMap<>();
        aiInsight.put("factsSummary", "最新高潜占比为30.0%的事实摘要");
        aiInsight.put("summarySource", "AI");
        aiInsight.put("model", "deepseek-chat");
        aiInsight.put("guardReport", Map.of("droppedClues", 1));

        Map<String, Object> body = new java.util.LinkedHashMap<>();
        body.put("taskToken", "tok1");
        body.put("status", "DONE");
        body.put("dataHash", "d".repeat(64));
        body.put("aiInsight", aiInsight);

        Map<String, Object> out = service.insightResult(10L, body);
        assertThat(out.get("applied")).isEqualTo(true);

        ArgumentCaptor<String> guardCaptor = ArgumentCaptor.forClass(String.class);
        verify(repository).applyInsightDone(eq(10L), argThat(s -> s.contains("最新高潜占比")), guardCaptor.capture());
        assertThat(guardCaptor.getValue()).contains("droppedClues");
    }

    @Test
    void insightResultFailedRequiresMatchingToken() {
        when(repository.findBatchForUpdate(10L)).thenReturn(Optional.of(batch("PENDING", "tok1", null, null)));

        assertThat(service.insightResult(10L, Map.of("taskToken", "bad", "status", "FAILED")).get("applied"))
                .isEqualTo(false);
        verify(repository, never()).applyInsightFailed(10L);

        assertThat(service.insightResult(10L, Map.of("taskToken", "tok1", "status", "FAILED", "errorMessage", "timeout"))
                .get("applied")).isEqualTo(true);
        verify(repository).applyInsightFailed(10L);
    }

    @Test
    @SuppressWarnings("unchecked")
    void getInsightsWithoutAiAlwaysReturnsDataFactsAndBaselinePendingVerification() {
        when(guard.require(TalentPermissionCatalog.INV_VIEW)).thenReturn(allScopeCtx());
        when(repository.findBatch(org.mockito.ArgumentMatchers.anyLong(), org.mockito.ArgumentMatchers.eq(10L))).thenReturn(Optional.of(batch("NONE", null, null, null)));
        when(repository.findInsightIssues(10L, 1)).thenReturn(List.of());

        Map<String, Object> data = service.getInsights(10L);
        assertThat(data).containsKey("dataFacts");
        assertThat(data.get("dataFacts")).isInstanceOf(Map.class);
        Map<String, Object> facts = (Map<String, Object>) data.get("dataFacts");
        assertThat(facts).containsKeys("headcount", "openIssueCount", "highPotentialPct", "perfAboveAPct");
        assertThat(facts.get("headcount")).isEqualTo(120L);
        assertThat(data.get("summarySource")).isEqualTo("RULE_TEMPLATE");
        assertThat((List<Object>) data.get("analysisClues")).isEmpty();
        assertThat(data.get("factsSummaryText")).isNull();
        assertThat(data.get("model")).isNull();

        List<Map<String, Object>> pv = castList(data.get("pendingVerification"));
        assertThat(pv).isNotEmpty();
        assertThat(pv.get(0)).containsKeys("pendingItemId", "label", "questionToVerify", "status");
        assertThat(pv.get(0).get("pendingItemId")).isEqualTo("baseline_review_scope");
        assertThat(pv.get(0).get("questionToVerify")).isInstanceOf(String.class).isNotNull();
    }

    @Test
    @SuppressWarnings("unchecked")
    void getInsightsWithoutStatsSnapshotStillReturnsNonNullDataFacts() {
        when(guard.require(TalentPermissionCatalog.INV_VIEW)).thenReturn(allScopeCtx());
        InsightBatch noStats = new InsightBatch(10L, 1L, 1, 100L, null, null, null, null,
                "NONE", null, null, null, null);
        when(repository.findBatch(org.mockito.ArgumentMatchers.anyLong(), org.mockito.ArgumentMatchers.eq(10L))).thenReturn(Optional.of(noStats));
        when(repository.findInsightIssues(10L, 1)).thenReturn(twoIssues());
        when(repository.countEmployeeRows(10L, 1)).thenReturn(36L);

        Map<String, Object> data = service.getInsights(10L);
        assertThat(data.get("dataFacts")).isInstanceOf(Map.class);
        assertThat(((Map<String, Object>) data.get("dataFacts")).get("headcount")).isEqualTo(36L);
        assertThat(((Map<String, Object>) data.get("dataFacts")).get("openIssueCount")).isEqualTo(2L);
        assertThat(castList(data.get("pendingVerification"))).hasSize(2);
    }

    @Test
    void getInsightsMergesAiPendingWithCurrentIssueStatusAndDetail() {
        when(guard.require(TalentPermissionCatalog.INV_VIEW)).thenReturn(allScopeCtx());
        String aiJson = """
                {
                  "factsSummary": "AI事实摘要",
                  "summarySource": "AI",
                  "analysisClues": [{"title":"线索","detail":"详情","inferenceBasis":"依据","factRefs":["f_headcount"]}],
                  "pendingVerification": [{"pendingItemId":"issue_10","questionToVerify":"请确认该部门人数口径差异原因"}],
                  "model": "deepseek-chat"
                }
                """;
        when(repository.findBatch(org.mockito.ArgumentMatchers.anyLong(), org.mockito.ArgumentMatchers.eq(10L))).thenReturn(Optional.of(batch("DONE", null, aiJson, "{\"droppedClues\":0}")));
        when(repository.findInsightIssues(10L, 1)).thenReturn(List.of(
                new IssueBrief(10L, "R05", "WARNING", "ACKNOWLEDGED", "IB", "最新处理后的异常说明详情", null, 1)));

        Map<String, Object> data = service.getInsights(10L);
        assertThat(data.get("summarySource")).isEqualTo("AI");
        assertThat(data.get("factsSummaryText")).isEqualTo("AI事实摘要");
        assertThat(data.get("model")).isEqualTo("deepseek-chat");
        assertThat((Map<String, Object>) data.get("guardReport")).containsEntry("droppedClues", 0);

        List<Map<String, Object>> pv = castList(data.get("pendingVerification"));
        assertThat(pv).hasSize(1);
        assertThat(pv.get(0).get("questionToVerify")).isEqualTo("请确认该部门人数口径差异原因");
        assertThat(pv.get(0).get("label")).isEqualTo("最新处理后的异常说明详情");
        assertThat(pv.get(0).get("status")).isEqualTo("ACKNOWLEDGED");
    }

    @Test
    void insightServiceHasNoOfficialEvaluationOrCalibrationWriteDependency() throws Exception {
        for (var constructor : InventoryInsightService.class.getConstructors()) {
            assertThat(constructor.getParameterTypes()).noneMatch(t ->
                    t == InventoryApprovalRepository.class
                            || t == InventoryApprovalFlowService.class
                            || t == InventoryCalibrationService.class
                            || t == TalentAuditService.class);
        }

        Path base = Path.of("").toAbsolutePath();
        List<Path> candidates = List.of(
                base.resolve("src/main/java/com/zhipinyuntu/talent/inventory/approval/InventoryInsightService.java"),
                base.resolve("zpy-talent-service/src/main/java/com/zhipinyuntu/talent/inventory/approval/InventoryInsightService.java"),
                base.resolve("backend/zpy-talent-service/src/main/java/com/zhipinyuntu/talent/inventory/approval/InventoryInsightService.java"));
        Path found = candidates.stream().filter(Files::exists).findFirst().orElseThrow();
        String source = Files.readString(found);
        assertThat(source).doesNotContain("talent_official_evaluations")
                .doesNotContain("talent_inventory_calibrations")
                .doesNotContain("InventoryApprovalRepository");
    }
}
