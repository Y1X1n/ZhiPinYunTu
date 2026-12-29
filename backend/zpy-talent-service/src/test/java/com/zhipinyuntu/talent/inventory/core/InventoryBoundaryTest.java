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
}
