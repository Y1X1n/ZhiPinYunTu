package com.zhipinyuntu.talent.inventory.core;

import com.zhipinyuntu.talent.inventory.core.model.InventoryRefData;
import com.zhipinyuntu.talent.inventory.core.model.IssueDraft;
import com.zhipinyuntu.talent.inventory.core.model.LevelInfo;
import com.zhipinyuntu.talent.inventory.core.model.OrgInfo;
import com.zhipinyuntu.talent.inventory.core.model.PositionInfo;
import com.zhipinyuntu.talent.inventory.core.model.RawRowRecord;
import com.zhipinyuntu.talent.inventory.core.model.RuleSettings;
import com.zhipinyuntu.talent.inventory.core.parser.InventoryParser;
import com.zhipinyuntu.talent.inventory.core.parser.SampleWorkbookFactory;
import com.zhipinyuntu.talent.inventory.core.rule.InventoryRuleEngine;
import com.zhipinyuntu.talent.inventory.core.rule.RuleEvalResult;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;

class InventoryRuleEngineTest {

    private final InventoryRuleEngine engine = new InventoryRuleEngine();
    private final InventoryParser parser = new InventoryParser();
    private final SampleWorkbookFactory factory = new SampleWorkbookFactory();

    @Test
    void projectDuplicateScopeDependsOnUnambiguousRosterOnly() {
        var a = new RawRowRecord("EMPLOYEE","员工",2,"E",Map.of(),Map.of("employee_no","E","org_code","IB"));
        var b = new RawRowRecord("EMPLOYEE","员工",3,"E",Map.of(),Map.of("employee_no","E","org_code","RS"));
        var projects = Map.<String,Object>of("employee_no","E","project_code","P","org_code","FT");
        var p = new RawRowRecord("PROJECT","项目",2,"E|P",Map.of(),projects);
        var q = new RawRowRecord("PROJECT","项目",3,"E|P",Map.of(),projects);
        for (var rows : List.of(List.of(a,p,q), List.of(a,b,p,q), List.of(p,q))) {
            var issues = engine.evaluate(rows, sampleRef(), Map.of()).issues().stream()
                    .filter(i -> i.ruleCode().equals("R02_DUPLICATE_KEY") && "E|P".equals(i.bizKey())).toList();
            assertThat(issues).hasSize(2);
            for (var issue : issues) assertThat(issue.orgCode()).isEqualTo(rows.size() == 3 ? "IB" : null);
        }
    }

    @Test
    void documentedTenureWinsAndLegacyParameterStillWorks() {
        String rule = "R11_LOGIC_CONFLICT", current = "minReadyNowTenureMonths", old = "minLevelTenureMonthsForReadyNow";
        for (var params : List.of(Map.of(current,18,old,6), Map.of(old,18))) {
            var settings = RuleSettings.fromConfigJson(Map.of(rule, Map.of("params",params)));
            assertThat(settings.get(rule).intParam(current,0)).isEqualTo(18);
        }
    }

    static InventoryRefData sampleRef() {
        List<OrgInfo> orgs = List.of(
                new OrgInfo(1, "IB", "投行部", null), new OrgInfo(2, "RS", "研究部", null),
                new OrgInfo(3, "WM", "财富管理部", null), new OrgInfo(4, "FT", "金融科技部", null),
                new OrgInfo(5, "RC", "风控合规部", null), new OrgInfo(6, "HRD", "人力资源部", null));
        List<PositionInfo> pos = List.of(
                new PositionInfo(1, "IB-EXEC", "投行承做岗", 1L, "投行", true, 2),
                new PositionInfo(2, "IB-PM", "投行项目负责人岗", 1L, "投行", true, 2),
                new PositionInfo(3, "RS-LEAD", "资深研究负责人岗", 2L, "研究", true, 2),
                new PositionInfo(4, "RS-ANALYST", "行业研究岗", 2L, "研究", false, 0),
                new PositionInfo(5, "WM-ADVISOR", "财富管理投顾岗", 3L, "财富管理", true, 2),
                new PositionInfo(6, "FT-DEV", "金融科技研发岗", 4L, "金融科技", false, 0),
                new PositionInfo(7, "RC-COMPLY", "合规管理岗", 5L, "风控合规", false, 0),
                new PositionInfo(8, "HR-SPECIALIST", "人力资源专员岗", 6L, "职能管理", false, 0));
        List<LevelInfo> levels = new ArrayList<>();
        for (int i = 1; i <= 5; i++) {
            levels.add(new LevelInfo("*", "P" + i, "P" + i, i));
        }
        return new InventoryRefData(orgs, pos, levels);
    }

    private RuleEvalResult runSample(String code) {
        var pw = parser.parse(code + ".xlsx", factory.buildSampleXlsx(code));
        return engine.evaluate(pw.rows(), sampleRef(), RuleSettings.defaults());
    }

    @Test
    void normalSeedHasZeroBlockerAndZeroWarning() {
        RuleEvalResult r = runSample("NORMAL_SEED");
        assertThat(r.summaryCounts().get("blockerCount")).isEqualTo(0L);
        assertThat(r.summaryCounts().get("warningCount")).isEqualTo(0L);
        assertThat(r.issues()).isEmpty();
        assertThat(r.dataHash()).hasSize(64);
    }

    @Test
    void headcountMissingIssuesHitsExpectedRulesAndRows() {
        RuleEvalResult r = runSample("HEADCOUNT_MISSING_ISSUES");
        Set<String> codes = r.issues().stream().map(IssueDraft::ruleCode).collect(Collectors.toSet());
        assertThat(codes).contains("R01_REQUIRED_MISSING", "R02_DUPLICATE_KEY",
                "R05_REPORTED_HEADCOUNT_MISMATCH", "R04_ORPHAN_REFERENCE");
        assertThat(r.summaryCounts().get("blockerCount")).isGreaterThan(0L);
        assertThat(r.issues()).anyMatch(i -> "R01_REQUIRED_MISSING".equals(i.ruleCode()) && Integer.valueOf(117).equals(i.rowIndex()));
        IssueDraft r05 = r.issues().stream().filter(i -> "R05_REPORTED_HEADCOUNT_MISMATCH".equals(i.ruleCode())).findFirst().orElseThrow();
        assertThat(r05.compareValue().subtract(r05.metricValue()).intValue()).isEqualTo(4);
        assertThat(r.issues()).anyMatch(i -> "R04_ORPHAN_REFERENCE".equals(i.ruleCode()) && String.valueOf(i.rawValue()).contains("GJ9999"));
    }

    @Test
    void ratioSuccessorIssuesHitsRatiosGapAndPipelineWithoutBlockers() {
        RuleEvalResult r = runSample("RATIO_SUCCESSOR_ISSUES");
        Set<String> codes = r.issues().stream().map(IssueDraft::ruleCode).collect(Collectors.toSet());
        assertThat(codes).contains("R07_RATIO_OUT_OF_RANGE", "R09_KEY_POSITION_SUCCESSOR_GAP", "R10_PIPELINE_STRUCTURE_GAP");
        assertThat(codes).doesNotContain("R05_REPORTED_HEADCOUNT_MISMATCH", "R02_DUPLICATE_KEY", "R01_REQUIRED_MISSING");
        assertThat(r.summaryCounts().get("blockerCount")).isEqualTo(0L);
        assertThat(r.issues()).anyMatch(i -> "R07_RATIO_OUT_OF_RANGE".equals(i.ruleCode()) && i.metricValue().doubleValue() == 30.0);
        assertThat(r.issues()).anyMatch(i -> "R09_KEY_POSITION_SUCCESSOR_GAP".equals(i.ruleCode()) && "IB-PM".equals(i.bizKey()));
    }

    @Test
    void settingsOverrideSupportsNestedInventoryAndDisableAndSeverity() {
        Map<String, Object> nested = new HashMap<>();
        nested.put("enabled", false);
        nested.put("severity", "WARNING");
        Map<String, Object> root = Map.of("inventory", Map.of("R02_DUPLICATE_KEY", nested,
                "R07_RATIO_OUT_OF_RANGE", Map.of("params", Map.of("highPotentialMaxPct", 50.0))));
        Map<String, RuleSettings> cfg = RuleSettings.fromConfigJson(root);
        assertThat(cfg.get("R02_DUPLICATE_KEY").enabled()).isFalse();
        assertThat(cfg.get("R02_DUPLICATE_KEY").severity()).isEqualTo("WARNING");
        assertThat(cfg.get("R07_RATIO_OUT_OF_RANGE").doubleParam("highPotentialMaxPct", 20)).isEqualTo(50.0);

        var pw = parser.parse("dup.xlsx", factory.buildSampleXlsx("HEADCOUNT_MISSING_ISSUES"));
        Map<String, RuleSettings> custom = new HashMap<>(cfg);
        RuleEvalResult r = engine.evaluate(pw.rows(), sampleRef(), custom);
        assertThat(r.issues()).noneMatch(i -> "R02_DUPLICATE_KEY".equals(i.ruleCode()));
        // R07 上限改 50 后比例异常包 30% 不触发 R07
        var ratioPw = parser.parse("ratio.xlsx", factory.buildSampleXlsx("RATIO_SUCCESSOR_ISSUES"));
        RuleEvalResult ratioR = engine.evaluate(ratioPw.rows(), sampleRef(), custom);
        assertThat(ratioR.issues()).noneMatch(i -> "R07_RATIO_OUT_OF_RANGE".equals(i.ruleCode())
                && i.metricValue().doubleValue() <= 35.0);
    }

    @Test
    void scopeCheckReturnsOffendingOrgFirstRows() {
        RawRowRecord r1 = new RawRowRecord("EMPLOYEE", "s", 2, "A", Map.of("org_code", "IB"), Map.of("org_code", "IB"));
        RawRowRecord r2 = new RawRowRecord("EMPLOYEE", "s", 3, "B", Map.of("org_code", "RS"), Map.of("org_code", "RS"));
        RawRowRecord r3 = new RawRowRecord("EMPLOYEE", "s", 4, "C", Map.of("org_code", "RS"), Map.of("org_code", "RS"));
        Map<String, Integer> bad = engine.findOutOfScopeOrgRowIndices(List.of(r1, r2, r3), Set.of("IB"));
        assertThat(bad).containsExactly(Map.entry("RS", 3));
    }

    @Test
    void fingerprintIsStableAndRawValueTruncated() {
        String longText = "x".repeat(700);
        IssueDraft a = new IssueDraft("R01", "BLOCKER", "MISSING", "EMPLOYEE", "s", 2, "GJ1", "IB", "f", longText, "req", null, null, "detail");
        IssueDraft b = new IssueDraft("R01", "BLOCKER", "MISSING", "EMPLOYEE", "s", 2, "GJ1", "IB", "f", longText, "req", null, null, "other detail");
        assertThat(a.rawValue()).hasSize(500);
        assertThat(a.fingerprint()).isEqualTo(b.fingerprint());
    }
}
