package com.zhipinyuntu.talent.inventory.core;

import com.zhipinyuntu.talent.inventory.core.model.*;
import com.zhipinyuntu.talent.inventory.core.parser.*;
import com.zhipinyuntu.talent.inventory.core.rule.InventoryRuleEngine;
import com.zhipinyuntu.talent.inventory.core.stats.InventoryStatsCalculator;
import org.apache.poi.ss.usermodel.*;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.*;

class InventoryBoundaryTest {
    private final InventoryParser parser = new InventoryParser();
    private final InventoryRefData ref = InventoryRuleEngineTest.sampleRef();

    private List<RawRowRecord> sample(Consumer<Workbook> change) throws Exception {
        byte[] seed = new SampleWorkbookFactory().buildSampleXlsx("NORMAL_SEED");
        try (Workbook workbook = WorkbookFactory.create(new ByteArrayInputStream(seed));
             ByteArrayOutputStream bytes = new ByteArrayOutputStream()) {
            change.accept(workbook);
            workbook.write(bytes);
            return parser.parse("test.xlsx", bytes.toByteArray()).rows();
        }
    }

    private List<IssueDraft> issues(List<RawRowRecord> rows) {
        return new InventoryRuleEngine().evaluate(rows, ref, RuleSettings.defaults()).issues();
    }

    @Test
    @SuppressWarnings("unchecked")
    void nineBoxMissingEmployeeNumber() throws Exception {
        for (boolean blank : List.of(false, true)) {
            var rows = sample(w -> {
                if (blank) w.getSheet("员工底表").getRow(120).getCell(0).setBlank();
            });
            var issues = issues(rows);
            boolean blocked = issues.stream().anyMatch(i -> "R01_REQUIRED_MISSING".equals(i.ruleCode())
                && "employee_no".equals(i.fieldName()) && "BLOCKER".equals(i.severity()));
            assertEquals(blank, blocked);
            var stats = new InventoryStatsCalculator().computeStats("RAW", rows, List.of(), ref);
            var cells = (List<Map<String, Object>>) ((Map<?, ?>) stats.get("nineBox")).get("cells");
            int total = cells.stream().mapToInt(c -> (int) c.get("numerator")).sum();
            assertEquals(9, cells.size());
            assertEquals(120, stats.get("headcount"));
            assertTrue(cells.stream().allMatch(c -> c.get("denominator").equals(total)));
            assertEquals(blank ? 119 : 120, total);
            assertEquals(total, stats.get("nineBoxDenominator"));
            assertEquals(blank ? 1 : 0, stats.get("nineBoxExcludedCount"));
        }
    }

    @Test
    void duplicateKeys() throws Exception {
        for (var name : List.of("员工底表", "岗位编制与人数上报表", "项目经历与历练表")) {
            var rows = sample(w -> {
                Sheet s = w.getSheet(name);
                Row src = s.getRow(1);
                Row copy = s.createRow(s.getLastRowNum() + 1);
                for (Cell c : src) {
                    var dest = copy.createCell(c.getColumnIndex());
                    if (c.getCellType() == CellType.NUMERIC) dest.setCellValue(c.getNumericCellValue());
                    else dest.setCellValue(c.getStringCellValue());
                }
            });
            var issues = issues(rows);
            long n = issues.stream().filter(i -> "R02_DUPLICATE_KEY".equals(i.ruleCode())).count();
            assertEquals(2, n, name);
            assertTrue(issues.stream().filter(i -> i.ruleCode().equals("R02_DUPLICATE_KEY"))
                    .allMatch(i -> "BLOCKER".equals(i.severity()) && name.equals(i.sheetName())));
        }
    }

    @Test
    void inputLimit() throws Exception {
        for (String ext : List.of("csv", "xlsx")) {
            for (int n : List.of(20000, 20001)) {
                byte[] data;
                if (ext.equals("csv")) {
                    data = ("工号\n" + "A\n".repeat(n) + "\n").getBytes(StandardCharsets.UTF_8);
                } else {
                    try (var w = new XSSFWorkbook(); var bytes = new ByteArrayOutputStream()) {
                        Sheet s = w.createSheet("员工底表");
                        s.createRow(0).createCell(0).setCellValue("工号");
                        for (int r = 1; r <= n; r++) s.createRow(r).createCell(0).setCellValue("A");
                        w.createSheet("空白页");
                        s.createRow(n + 1).createCell(0).setBlank();
                        w.write(bytes);
                        data = bytes.toByteArray();
                    }
                }
                String actual;
                try {
                    int parsed = parser.parse("员工底表." + ext, data).rows().size();
                    assertEquals(n, parsed);
                    actual = "accepted";
                } catch (InventoryParseException ex) {
                    actual = String.valueOf(ex.code());
                }
                assertEquals(n > 20000 ? "45006" : "accepted", actual, ext + "/" + n);
            }
        }
    }

    @Test
    void distinctProjectsAndLegacyKeysRemainIndependent() {
        var rows = new ArrayList<RawRowRecord>();
        for (String project : List.of("A", "B", "A")) {
            rows.add(new RawRowRecord("PROJECT", "项目", rows.size()+2, "E1", Map.of(),
                    Map.of("employee_no", "E1", "project_code", project)));
        }
        var repeated = issues(rows).stream().filter(i -> "R02_DUPLICATE_KEY".equals(i.ruleCode())).toList();
        assertEquals(List.of(2, 4), repeated.stream().map(IssueDraft::rowIndex).toList());
        assertNotEquals(RawRowRecord.identity("PROJECT", Map.of("employee_no","a|b","project_code","c")),
                RawRowRecord.identity("PROJECT", Map.of("employee_no","a","project_code","b|c")));
    }

    @Test
    @SuppressWarnings("unchecked")
    void previewRespectsOrderAndPreservesSource() {
        var rows = parser.parse("员工底表.csv", ("工号,绩效,潜力\nA,A,HIGH\nA,B,LOW\n,C,LOW\nB,C,LOW\n")
                .getBytes(StandardCharsets.UTF_8)).rows();
        var calc = new InventoryStatsCalculator();
        var raw = calc.computeStats("RAW", rows, List.of(), ref);
        var preview = calc.computeStats("DEDUP_PREVIEW", rows, List.of(), ref);
        assertEquals(4, raw.get("headcount"));
        assertEquals(3, raw.get("nineBoxDenominator"));
        assertEquals(2, preview.get("headcount"));
        assertEquals(1, preview.get("duplicateRowCount"));
        assertEquals(1, preview.get("missingEmployeeNoCount"));
        assertEquals(raw.get("dataHash"), preview.get("dataHash"));
        var perf = (List<Map<String, Object>>) preview.get("perfDist");
        assertEquals(List.of(0,1,0,1,0), perf.stream().map(it -> it.get("count")).toList());
        assertEquals(raw, calc.computeStats("RAW", rows, List.of(), ref));
    }

    private List<IssueDraft> controlIssues(String csv) {
        var rows = new ArrayList<>(parser.parse("员工底表.csv",
                ("工号,部门编码,潜力\nA,IB,HIGH\nB,IB,LOW\nC,RS,LOW\nD,RS,LOW\n").getBytes(StandardCharsets.UTF_8)).rows());
        rows.addAll(parser.parse("汇总控制表.csv",
                ("部门编码,自报总人数,自报高潜占比,自报结构占比\n" + csv).getBytes(StandardCharsets.UTF_8)).rows());
        return issues(rows).stream().filter(i -> i.ruleCode().startsWith("R06") || i.ruleCode().startsWith("R08")).toList();
    }

    @Test
    void controlsSeparateGrandTotalFromDepartmentsAndRatesFromShares() {
        assertTrue(controlIssues(",4,25%,\nIB,2,50%,50%\nRS,2,0%,50%\n").isEmpty());
        assertTrue(controlIssues("IB,2,50.1%,50%\nRS,2,0%,49.9%\n").isEmpty());
        var wrong = controlIssues("IB,3,50.2%,55%\nRS,1,0%,53%\n");
        assertEquals(2, wrong.stream().filter(i -> i.ruleCode().startsWith("R06")).count());
        assertEquals(1, wrong.stream().filter(i -> "reported_high_potential_pct".equals(i.fieldName())).count());
        assertEquals(1, wrong.stream().filter(i -> "reported_share_pct".equals(i.fieldName())).count());
        assertTrue(controlIssues("ZZ,0,20%,\n").get(0).detail().contains("无法核对"));
        assertEquals(2, controlIssues("IB,2,101%,oops\n").size());
    }

    @Test
    void requiredColumnsAndCalendarDatesGetSpecificIssues() throws Exception {
        var rows = sample(w -> {
            w.getSheet("项目经历与历练表").getRow(1).getCell(4).setCellValue("2026-02-29");
            w.getSheet("项目经历与历练表").getRow(2).getCell(1).setBlank();
            w.getSheet("岗位编制与人数上报表").getRow(2).getCell(4).setBlank();
            w.getSheet("关键岗位后备推荐表").getRow(1).getCell(2).setBlank();
            w.getSheet("关键岗位后备推荐表").getRow(2).getCell(2).setCellValue("INVALID");
        });
        var found = issues(rows);
        assertEquals(Set.of("project_code", "reported_headcount", "readiness"), fieldsFor(found, "R01"));
        assertEquals(Set.of("start_date", "readiness"), fieldsFor(found, "R03"));
        assertDoesNotThrow(() -> new InventoryStatsCalculator().computeStats("RAW", rows, List.of(), ref));
    }

    private static Set<String> fieldsFor(List<IssueDraft> issues, String prefix) {
        return issues.stream().filter(i -> i.ruleCode().startsWith(prefix))
                .map(IssueDraft::fieldName).collect(java.util.stream.Collectors.toSet());
    }

    @Test
    @SuppressWarnings("unchecked")
    void ruleAndMatrixBothExcludeOrphansAndIncumbents() throws Exception {
        var rows = sample(w -> {
            var sheet = w.getSheet("关键岗位后备推荐表");
            sheet.getRow(1).getCell(1).setCellValue("UNKNOWN");
            sheet.getRow(2).getCell(1).setCellValue("GJ0001");
        });
        assertTrue(issues(rows).stream().anyMatch(i -> i.ruleCode().startsWith("R09") && "IB-EXEC".equals(i.bizKey())));
        var result = new InventoryStatsCalculator().computeStats("RAW", rows, List.of(), ref);
        var positions = (List<Map<String, Object>>) ((Map<?, ?>) result.get("succession")).get("rows");
        var position = positions.stream().filter(r -> "IB-EXEC".equals(r.get("positionCode"))).findFirst().orElseThrow();
        assertEquals(1, position.get("nomineeCount"));
        assertEquals("BELOW_MIN", position.get("gapStatus"));
    }

    @Test
    void excelCalendarDateKeepsItsRawDisplayAndNormalizesTheValue() throws Exception {
        var rows = sample(w -> {
            var cell = w.getSheet("项目经历与历练表").getRow(1).getCell(4);
            cell.setCellValue(java.time.LocalDate.of(2020, 2, 29));
            var style = w.createCellStyle();
            style.setDataFormat(w.createDataFormat().getFormat("yyyy/mm/dd"));
            cell.setCellStyle(style);
        });
        var project = rows.stream().filter(r -> "PROJECT".equals(r.entityType())).findFirst().orElseThrow();
        assertEquals("2020/02/29", project.rawMap().get("start_date"));
        assertEquals("2020-02-29", project.parsedMap().get("start_date"));
        assertFalse(fieldsFor(issues(rows), "R03").contains("start_date"));
    }

    @Test
    void duplicateAliasesKeepFirstNonEmptyValue() {
        var rows = parser.parse("员工底表.csv", ("工号,员工编号,绩效,潜力\nA,,A,HIGH\n,B,A,HIGH\nC,D,B,LOW\n")
                .getBytes(StandardCharsets.UTF_8)).rows();
        assertEquals(List.of("A","B","C"), rows.stream().map(r -> r.parsedMap().get("employee_no")).toList());
    }

    @Test
    void explicitlyNonKeyPositionsStayOutOfMatrixAndInvalidFlagIsBlocked() throws Exception {
        var rows = sample(w -> {
            var sheet = w.getSheet("岗位编制与人数上报表");
            for (int i = 1; i <= sheet.getLastRowNum(); i++) sheet.getRow(i).getCell(2).setCellValue("否");
        });
        var result = new InventoryStatsCalculator().computeStats("RAW", rows, List.of(), ref);
        assertEquals(List.of(), ((Map<?,?>) result.get("succession")).get("rows"));
        assertTrue(fieldsFor(issues(rows), "R09").isEmpty());
        var invalid = sample(w -> w.getSheet("岗位编制与人数上报表").getRow(1).getCell(2).setCellValue("未确定"));
        assertTrue(fieldsFor(issues(invalid), "R03").contains("is_key_position"));
    }

    @Test
    void departmentOutliersCannotCancelOrShareAcknowledgements() {
        var csv = new StringBuilder("工号,部门编码,绩效,潜力,职级\n");
        for (int n = 0; n < 10; n++) {
            String org = n < 2 ? "IB" : n < 4 ? "RS" : "WM";
            csv.append(n).append(",").append(org).append(n == 0 || n == 2 ? ",A,HIGH,P1\n" : ",B,LOW,P1\n");
        }
        var rows = parser.parse("员工底表.csv", csv.toString().getBytes(StandardCharsets.UTF_8)).rows();
        var alerts = issues(rows).stream().filter(i -> i.ruleCode().startsWith("R07")).toList();
        assertEquals(4, alerts.size());
        assertTrue(alerts.stream().allMatch(i -> Set.of("IB", "RS").contains(i.orgCode())
                && i.metricValue().doubleValue() == 50.0));
        assertEquals(4, alerts.stream().map(IssueDraft::fingerprint).distinct().count());
    }

    @Test
    void optionalThresholdsUseValidDenominatorsAndTheRightLimit() {
        var rows = parser.parse("员工底表.csv", ("工号,部门编码,绩效,潜力,职级\nA,IB,C,LOW,P1\nB,IB,,,P1\nC,RS,,,\n")
                .getBytes(StandardCharsets.UTF_8)).rows();
        String code = "R07_RATIO_OUT_OF_RANGE";
        var config = new RuleSettings(true, "WARNING", Map.of("lowPerfMaxPct", 60, "levelMaxPct", 90,
                "highPotentialMinPct", 10, "perfAboveAMinPct", 5));
        var results = new InventoryRuleEngine().evaluate(rows, ref, Map.of(code, config)).issues().stream()
                .filter(i -> code.equals(i.ruleCode())).toList();
        assertEquals(8, results.size());
        assertTrue(results.stream().noneMatch(i -> "RS".equals(i.orgCode())));
        var limits = Map.of("PERF_LOW", 60, "LEVEL:P1", 90, "HIGH_POTENTIAL", 10, "PERF_ABOVE_A", 5);
        for (var item : results) assertEquals(limits.get(item.bizKey()), item.compareValue().intValue());
    }

    @Test
    @SuppressWarnings("unchecked")
    void standardSampleKeepsCompanyTotalsWhenDistributedAcrossDepartments() throws Exception {
        var rows = sample(w -> {});
        var result = new InventoryStatsCalculator().computeStats("RAW", rows, List.of(), ref);
        var perf = (List<Map<String, Object>>) result.get("perfDist");
        var pot = (List<Map<String, Object>>) result.get("potentialDist");
        assertEquals(List.of(8,16,48,48,0), perf.stream().map(m -> m.get("count")).toList());
        assertEquals(List.of(17,68,35), pot.stream().map(m -> m.get("count")).toList());
        assertTrue(issues(rows).isEmpty());
    }

    @Test
    void officialEvaluationsAloneCannotProveMissingSuccessors() throws Exception {
        var rows = sample(w -> {}).stream().filter(r -> "EMPLOYEE".equals(r.entityType())).toList();
        var stats = new InventoryStatsCalculator().computeStats("OFFICIAL", rows, List.of(), ref);
        var succession = (Map<?, ?>) stats.get("succession");
        assertEquals(120, stats.get("headcount"));
        assertEquals(false, succession.get("available"));
        assertFalse(succession.containsKey("summary"));
        assertEquals(List.of(), succession.get("rows"));
    }

    @Test
    void explicitRatioToleranceWinsOverLegacyAlias() {
        String code = "R08_RATIO_SUM_OR_SELF_REPORT_MISMATCH";
        var legacy = RuleSettings.fromConfigJson(Map.of(code, Map.of("params", Map.of("tolerancePct", 2))));
        var current = RuleSettings.fromConfigJson(Map.of(code, Map.of("params",
                Map.of("tolerancePct", 2, "ratioTolerancePct", 3))));
        assertEquals(2.0, legacy.get(code).doubleParam("ratioTolerancePct", 0.1));
        assertEquals(3.0, current.get(code).doubleParam("ratioTolerancePct", 0.1));
    }
}
