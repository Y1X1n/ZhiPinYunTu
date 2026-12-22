package com.zhipinyuntu.talent.inventory.importing;

import com.zhipinyuntu.common.error.BizException;
import com.zhipinyuntu.talent.inventory.core.model.IssueDraft;
import com.zhipinyuntu.talent.inventory.core.model.RuleSettings;
import com.zhipinyuntu.talent.inventory.core.rule.InventoryRuleEngine;
import com.zhipinyuntu.talent.inventory.core.rule.RuleEvalResult;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class InventoryImportRuleTrialRunnerTest {

    @Mock
    private InventoryImportRepository repo;
    @Mock
    private InventoryRuleEngine ruleEngine;

    @Test
    void ruleSetIsInventoryAndTrialRunIsReadOnly() {
        InventoryImportRuleTrialRunner runner = new InventoryImportRuleTrialRunner(repo, ruleEngine);
        assertEquals("INVENTORY", runner.ruleSet());
        when(repo.findBatch(10L, 5L)).thenReturn(Map.of("id", 5L, "currentRevision", 2));
        when(repo.loadRawRows(5L, 2, null)).thenReturn(List.of());
        when(repo.loadOrgs(10L)).thenReturn(List.of());
        when(repo.loadPositions(10L)).thenReturn(List.of());
        when(repo.loadLevels(10L)).thenReturn(List.of());
        IssueDraft d = new IssueDraft("R01_REQUIRED_MISSING", "BLOCKER", "MISSING", "EMPLOYEE",
                null, null, null, null, null, null, null, null, null, "缺少底表");
        when(ruleEngine.evaluate(eq(List.of()), any(), any())).thenReturn(
                new RuleEvalResult(List.of(d), Map.of("blockerCount", 1L, "warningCount", 0L, "infoCount", 0L, "totalIssues", 1L), "h"));

        Map<String, Object> res = runner.trialRun(10L, 5L, Map.of());
        assertEquals("INVENTORY", res.get("ruleSet"));
        assertEquals(1L, res.get("blockerCount"));
        assertNotNull(res.get("issues"));
        verify(repo, never()).insertBatch(any(Long.class), org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.anyString(),
                isNull(), org.mockito.ArgumentMatchers.anyString(), any(Long.class), any(Long.class), any(Long.class));
        verify(repo, never()).insertIssues(any(Long.class), any(Long.class), org.mockito.ArgumentMatchers.anyInt(), any(Long.class), org.mockito.ArgumentMatchers.anyList());
        verify(repo, never()).updateBatchAfterImport(any(Long.class), any(Long.class), org.mockito.ArgumentMatchers.anyInt(),
                org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.anyString());
    }

    @Test
    void missingBatchThrowsAndNeverRunsEngine() {
        InventoryImportRuleTrialRunner runner = new InventoryImportRuleTrialRunner(repo, ruleEngine);
        when(repo.findBatch(10L, 99L)).thenReturn(null);
        assertThrows(BizException.class, () -> runner.trialRun(10L, 99L, Map.of()));
        verify(ruleEngine, never()).evaluate(org.mockito.ArgumentMatchers.anyList(), any(), any());
    }
}
