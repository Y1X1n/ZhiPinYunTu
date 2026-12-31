package com.zhipinyuntu.talent.rulecfg;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.zhipinyuntu.common.error.BizException;
import com.zhipinyuntu.talent.audit.TalentAuditService;
import com.zhipinyuntu.talent.auth.TalentAccessGuard;
import com.zhipinyuntu.talent.auth.TalentContext;
import com.zhipinyuntu.talent.auth.TalentPermissionCatalog;
import com.zhipinyuntu.talent.kb.KbRepository;
import com.zhipinyuntu.talent.ruleapi.RuleTrialRunner;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class RuleConfigServiceTest {

    @Mock KbRepository repository;
    @Mock TalentAccessGuard guard;
    @Mock TalentAuditService auditService;
    @Mock RuleTrialRunner inventoryRunner;
    @Mock RuleTrialRunner coachRunner;
    RuleConfigService service;

    private final ObjectMapper om = new ObjectMapper();

    @BeforeEach
    void setup() {
        lenient().when(inventoryRunner.ruleSet()).thenReturn("INVENTORY");
        lenient().when(coachRunner.ruleSet()).thenReturn("COACH_SCORE");
        service = new RuleConfigService(repository, guard, auditService,
                List.of(inventoryRunner, coachRunner), om);
        lenient().when(guard.require(anyString())).thenReturn(new TalentContext(9L, 100L,
                Set.of("HR_MANAGER"), Set.of("kb:view", "kb:manage", "kb:publish"), true, List.of(), null));
    }

    private KbRepository.RuleRow row(long id, String ruleSet, String status, boolean active, long version, Object config) {
        try {
            return new KbRepository.RuleRow(id, 100L, ruleSet, 1, om.writeValueAsString(config),
                    status, active, 9L, 9L, "2026-01-01T00:00:00Z", version);
        } catch (Exception ex) {
            throw new RuntimeException(ex);
        }
    }

    @Test
    void listRulesAlwaysReturnsConfigJsonAsParsedObject() {
        KbRepository.RuleRow active = row(1L, "DEV_GATE", "PUBLISHED", true, 0L, DefaultRuleConfigs.devGate());
        when(repository.findRules(100L, null, false, false)).thenReturn(List.of(active));
        List<Map<String, Object>> list = service.listRules(null);
        assertInstanceOf(Map.class, list.get(0).get("configJson"));
    }

    @Test
    void ordinaryViewerOnlySeesPublishedRules() {
        when(guard.require("kb:view")).thenReturn(new TalentContext(9L, 100L, Set.of("INTERVIEWER"),
                Set.of("kb:view"), true, List.of(), null));
        when(repository.findRules(100L, null, true, false)).thenReturn(List.of());
        service.listRules(null);
        verify(repository).findRules(100L, null, true, false);
    }

    @Test
    void createFromActiveCopiesConfigIntoDraft() throws Exception {
        KbRepository.RuleRow active = row(3L, "DEV_GATE", "PUBLISHED", true, 0L, DefaultRuleConfigs.devGate());
        KbRepository.RuleRow draft = new KbRepository.RuleRow(4L, 100L, "DEV_GATE", 2,
                om.writeValueAsString(DefaultRuleConfigs.devGate()), "DRAFT", false, 9L, null, null, 0L);
        when(repository.findActiveRule(100L, "DEV_GATE")).thenReturn(Optional.of(active));
        when(repository.nextRuleVersion(100L, "DEV_GATE")).thenReturn(2);
        when(repository.insertRule(eq(100L), eq("DEV_GATE"), eq(2), anyString(), eq(9L))).thenReturn(4L);
        when(repository.findRule(100L, 4L, false)).thenReturn(Optional.of(draft));

        Map<String, Object> created = service.createRule(Map.of("ruleSet", "DEV_GATE"));
        assertEquals("DRAFT", created.get("status"));
        assertEquals(2, created.get("versionNo"));
        assertInstanceOf(Map.class, created.get("configJson"));
    }

    @Test
    void updateDraftRejectsNonDraftState43010() {
        KbRepository.RuleRow published = row(4L, "DEV_GATE", "PUBLISHED", true, 1L, DefaultRuleConfigs.devGate());
        when(repository.findRule(100L, 4L, true)).thenReturn(Optional.of(published));
        BizException ex = assertThrows(BizException.class, () -> service.updateRule(4L,
                Map.of("configJson", DefaultRuleConfigs.devGate(), "version", 1L)));
        assertEquals(43010, ex.getCode());
    }

    @Test
    void updateRejectsInvalidWeightSumAndRatioThreshold() {
        KbRepository.RuleRow draft = row(4L, "COACH_SCORE", "DRAFT", false, 0L, DefaultRuleConfigs.coachScore());
        when(repository.findRule(100L, 4L, true)).thenReturn(Optional.of(draft));
        Map<String, Object> bad = DefaultRuleConfigs.coachScore();
        @SuppressWarnings("unchecked")
        Map<String, Object> weights = (Map<String, Object>) bad.get("weights");
        weights.put("COVERAGE", 90);
        BizException ex = assertThrows(BizException.class,
                () -> service.updateRule(4L, Map.of("configJson", bad, "version", 0L)));
        assertEquals(10002, ex.getCode());
        assertTrue(ex.getMessage().contains("100"));

        KbRepository.RuleRow invDraft = row(5L, "INVENTORY", "DRAFT", false, 0L, DefaultRuleConfigs.inventory());
        when(repository.findRule(100L, 5L, true)).thenReturn(Optional.of(invDraft));
        Map<String, Object> inv = DefaultRuleConfigs.inventory();
        @SuppressWarnings("unchecked")
        Map<String, Object> r07 = (Map<String, Object>) inv.get("R07_RATIO_OUT_OF_RANGE");
        @SuppressWarnings("unchecked")
        Map<String, Object> params = (Map<String, Object>) r07.get("params");
        params.put("highPotentialMaxPct", 150);
        BizException ratioEx = assertThrows(BizException.class,
                () -> service.updateRule(5L, Map.of("configJson", inv, "version", 0L)));
        assertEquals(10002, ratioEx.getCode());
    }

    @Test
    void updateVersionMismatchReturns40004() {
        KbRepository.RuleRow draft = row(4L, "DEV_GATE", "DRAFT", false, 2L, DefaultRuleConfigs.devGate());
        when(repository.findRule(100L, 4L, true)).thenReturn(Optional.of(draft));
        when(repository.updateRuleDraft(eq(100L), eq(4L), anyString(), eq(2L))).thenReturn(0);
        // row version=2 但 update 返回 0（模拟真实 CAS 冲突）；先传匹配当前 token 再返回 0
        BizException ex = assertThrows(BizException.class, () -> service.updateRule(4L,
                Map.of("configJson", DefaultRuleConfigs.devGate(), "version", 2L)));
        assertEquals(40004, ex.getCode());
    }

    @Test
    void inventoryTrialWithoutBatchIdThrowsParamMissing() {
        KbRepository.RuleRow inv = row(7L, "INVENTORY", "DRAFT", false, 0L, DefaultRuleConfigs.inventory());
        when(repository.findRule(100L, 7L, false)).thenReturn(Optional.of(inv));
        BizException ex = assertThrows(BizException.class, () -> service.trialRun(7L, Map.of()));
        assertEquals(10001, ex.getCode());
        assertTrue(ex.getMessage().contains("batchId"));
        verify(inventoryRunner, never()).trialRun(anyLong(), anyLong(), anyMap());
        verifyNoInteractions(auditService);
    }

    @Test
    void inventoryTrialWithoutRunnerBeanThrowsParamMissing() {
        service = new RuleConfigService(repository, guard, auditService, List.of(coachRunner), om);
        KbRepository.RuleRow inv = row(7L, "INVENTORY", "DRAFT", false, 0L, DefaultRuleConfigs.inventory());
        when(repository.findRule(100L, 7L, false)).thenReturn(Optional.of(inv));
        BizException ex = assertThrows(BizException.class, () -> service.trialRun(7L, Map.of("batchId", 50L)));
        assertEquals(10001, ex.getCode());
    }

    @Test
    void coachTrialAllowsNullBatchIdAndWritesZeroRowsOrAudit() {
        KbRepository.RuleRow coach = row(8L, "COACH_SCORE", "DRAFT", false, 0L, DefaultRuleConfigs.coachScore());
        when(repository.findRule(100L, 8L, false)).thenReturn(Optional.of(coach));
        Map<String, Object> computed = Map.of("overallScore", 80.5, "persisted", false);
        when(coachRunner.trialRun(eq(100L), eq(0L), anyMap())).thenReturn(computed);

        Map<String, Object> result = service.trialRun(8L, Map.of("sampleInput",
                Map.of("checkpoints", List.of(Map.of("dimensionCode", "COVERAGE", "anchorLevel", 5)))));
        assertEquals(80.5, result.get("overallScore"));
        assertEquals(8L, result.get("ruleConfigId"));
        verify(coachRunner).trialRun(eq(100L), eq(0L), argThat(m -> m.containsKey("trialInput")));
        verifyNoInteractions(auditService);
        verify(repository, never()).updateRuleDraft(anyLong(), anyLong(), anyString(), anyLong());
        verify(repository, never()).insertRule(anyLong(), anyString(), anyInt(), anyString(), anyLong());
    }

    @Test
    void trialRejectsCrossCompanyOrInvisibleBatch() {
        KbRepository.RuleRow inv = row(7L, "INVENTORY", "DRAFT", false, 0L, DefaultRuleConfigs.inventory());
        when(repository.findRule(100L, 7L, false)).thenReturn(Optional.of(inv));
        when(repository.findInventoryBatchScope(100L, 999L)).thenReturn(Optional.empty());
        BizException ex = assertThrows(BizException.class, () -> service.trialRun(7L, Map.of("batchId", 999L)));
        assertEquals(10002, ex.getCode());
        verify(inventoryRunner, never()).trialRun(anyLong(), anyLong(), anyMap());
    }

    @Test
    void publishRuleDeactivatesPreviousActiveAndKeepsPublishedHistory() {
        KbRepository.RuleRow draft = row(10L, "DEV_GATE", "DRAFT", false, 0L, DefaultRuleConfigs.devGate());
        KbRepository.RuleRow published = row(10L, "DEV_GATE", "PUBLISHED", true, 1L, DefaultRuleConfigs.devGate());
        when(repository.findRule(100L, 10L, true)).thenReturn(Optional.of(draft));
        when(repository.findRule(100L, 10L, false)).thenReturn(Optional.of(published));
        when(repository.publishRule(100L, 10L, true, 9L)).thenReturn(1);

        Map<String, Object> result = service.publishRule(10L, Map.of("isActive", true));
        assertEquals("PUBLISHED", result.get("status"));
        assertEquals(true, result.get("isActive"));
        assertInstanceOf(Map.class, result.get("configJson"));
        verify(repository).deactivateOtherRules(100L, "DEV_GATE", 10L);
        verify(auditService).record(eq(100L), eq("RULE_CONFIG_PUBLISH"), anyString(), eq("10"), anyString());
    }

    @Test
    void publishRejectsInvalidConfigBeforeDeactivatingActive() {
        KbRepository.RuleRow bad = row(10L, "DEV_GATE", "DRAFT", false, 0L, Map.of("minProjects", -2));
        when(repository.findRule(100L, 10L, true)).thenReturn(Optional.of(bad));
        BizException ex = assertThrows(BizException.class, () -> service.publishRule(10L, Map.of("isActive", true)));
        assertEquals(10002, ex.getCode());
        verify(repository, never()).deactivateOtherRules(anyLong(), anyString(), anyLong());
    }

    @Test
    void inventoryRatioRangesCannotBeInvertedEvenWhenUpperLimitIsDefault() {
        var config = Map.<String, Object>of("R07_RATIO_OUT_OF_RANGE", Map.of("params", Map.of(
                "highPotentialMinPct", 21, "perfAboveAMinPct", 40, "perfAboveAMaxPct", 30)));
        assertEquals(2, RuleConfigValidator.validate("INVENTORY", config).size());
        assertTrue(RuleConfigValidator.validate("INVENTORY", DefaultRuleConfigs.inventory()).isEmpty());
    }
}
