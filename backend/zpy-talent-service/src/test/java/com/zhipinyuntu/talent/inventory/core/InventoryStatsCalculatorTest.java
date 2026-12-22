package com.zhipinyuntu.talent.inventory.core;

import com.zhipinyuntu.talent.inventory.core.model.InventoryRefData;
import com.zhipinyuntu.talent.inventory.core.model.RawRowRecord;
import com.zhipinyuntu.talent.inventory.core.parser.InventoryParser;
import com.zhipinyuntu.talent.inventory.core.parser.SampleWorkbookFactory;
import com.zhipinyuntu.talent.inventory.core.stats.InventoryStatsCalculator;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class InventoryStatsCalculatorTest {

    private final InventoryStatsCalculator calc = new InventoryStatsCalculator();
    private final InventoryParser parser = new InventoryParser();
    private final SampleWorkbookFactory factory = new SampleWorkbookFactory();

    @SuppressWarnings("unchecked")
    @Test
    void rawStatsMatchCountsDenominatorsAndNineBoxSum() {
        var pw = parser.parse("n.xlsx", factory.buildSampleXlsx("NORMAL_SEED"));
        InventoryRefData ref = InventoryRuleEngineTest.sampleRef();
        Map<String, Object> stats = calc.computeStats("RAW", pw.rows(), List.of(), ref);
        assertThat(stats.get("headcount")).isEqualTo(120);
        assertThat(stats.get("distinctEmployeeCount")).isEqualTo(120);

        List<Map<String, Object>> perfDist = (List<Map<String, Object>>) stats.get("perfDist");
        int sumPerf = perfDist.stream().mapToInt(m -> (int) m.get("count")).sum();
        assertThat(sumPerf).isEqualTo(120);
        for (Map<String, Object> m : perfDist) {
            int num = (int) m.get("numerator");
            int den = (int) m.get("denominator");
            assertThat(m.get("count")).isEqualTo(num);
            assertThat(den).isEqualTo(120);
            assertThat((Double) m.get("pct")).isCloseTo(num * 100.0 / den, org.assertj.core.data.Offset.offset(0.06));
        }

        Map<String, Object> nineBox = (Map<String, Object>) stats.get("nineBox");
        List<Map<String, Object>> cells = (List<Map<String, Object>>) nineBox.get("cells");
        assertThat(cells).hasSize(9);
        assertThat(cells.stream().mapToInt(m -> (int) m.get("count")).sum()).isEqualTo(120);

        Map<String, Object> succ = (Map<String, Object>) stats.get("succession");
        Map<String, Object> summary = (Map<String, Object>) succ.get("summary");
        assertThat(summary.get("keyPositionCount")).isEqualTo(4);
        assertThat(summary.get("noSuccessorCount")).isEqualTo(0);
        assertThat(summary.get("coveragePct")).isEqualTo(100.0);
    }

    @Test
    void calibrationDraftDoesNotMutateInputOrRawMode() {
        var pw = parser.parse("r.xlsx", factory.buildSampleXlsx("RATIO_SUCCESSOR_ISSUES"));
        InventoryRefData ref = InventoryRuleEngineTest.sampleRef();
        Map<String, Object> rawBefore = calc.computeStats("RAW", pw.rows(), List.of(), ref);
        Map<String, Object> cal = new HashMap<>();
        cal.put("employeeRowKey", "GJ0118"); // 找一个原绩效非 A 的员工（尽量选末位 B/C）
        // 选第一个非 A 员工工号
        String nonAEmp = pw.rows().stream().filter(r -> "EMPLOYEE".equals(r.entityType()))
                .filter(r -> !"A".equals(r.parsedMap().get("performance_rating")) && !"S".equals(r.parsedMap().get("performance_rating")))
                .map(r -> String.valueOf(r.parsedMap().get("employee_no"))).findFirst().orElse("GJ0120");
        cal.put("employeeRowKey", nonAEmp);
        cal.put("proposedPerf", "A");
        cal.put("proposedPotential", "HIGH");
        Map<String, Object> draft = calc.computeStats("CALIBRATION_DRAFT", pw.rows(), List.of(cal), ref);
        Map<String, Object> rawAfter = calc.computeStats("RAW", pw.rows(), List.of(), ref);

        assertThat(rawAfter).isEqualTo(rawBefore);
        assertThat(draft.get("headcount")).isEqualTo(rawBefore.get("headcount"));
        assertThat((int) draft.get("movedCount")).isGreaterThanOrEqualTo(1);
    }

    @Test
    void rawHeadcountUsesOriginalRowCountEvenWhenDuplicateEmployeeNo() {
        var pw = parser.parse("dup.xlsx", factory.buildSampleXlsx("HEADCOUNT_MISSING_ISSUES"));
        InventoryRefData ref = InventoryRuleEngineTest.sampleRef();
        Map<String, Object> stats = calc.computeStats("RAW", pw.rows(), List.of(), ref);
        assertThat(stats.get("headcount")).isEqualTo(120);
        assertThat(((Number) stats.get("distinctEmployeeCount")).longValue()).isEqualTo(119L);
    }

    @Test
    void zeroDenominatorReturnsNullPctNotZero() {
        InventoryRefData ref = InventoryRuleEngineTest.sampleRef();
        Map<String, Object> stats = calc.computeStats("RAW", List.of(), List.of(), ref);
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> perfDist = (List<Map<String, Object>>) stats.get("perfDist");
        assertThat(perfDist.get(0).get("pct")).isNull();
    }
}
