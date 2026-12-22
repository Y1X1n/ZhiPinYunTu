package com.zhipinyuntu.talent.inventory.importing;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class InventoryCsvExporterTest {

    @Test
    void csvStartsWithUtf8Bom() {
        byte[] bytes = InventoryCsvExporter.toCsvBytes(List.of("列A"), List.of(List.of("值1")));
        String text = new String(bytes, StandardCharsets.UTF_8);
        assertTrue(text.startsWith("\uFEFF"));
        assertTrue(text.contains("\"列A\""));
        assertTrue(text.contains("\"值1\""));
    }

    @Test
    void formulaPrefixesAreNeutralized() {
        assertEquals("\"'=1+1\"", InventoryCsvExporter.escapeCell("=1+1"));
        assertEquals("\"'+cmd\"", InventoryCsvExporter.escapeCell("+cmd"));
        assertEquals("\"'-2+3\"", InventoryCsvExporter.escapeCell("-2+3"));
        assertEquals("\"'@SUM(A1)\"", InventoryCsvExporter.escapeCell("@SUM(A1)"));
    }

    @Test
    void leadingWhitespaceFormulaIsNeutralizedAfterTrimCheck() {
        String escaped = InventoryCsvExporter.escapeCell("  =HYPERLINK(\"http://x\")");
        assertTrue(escaped.startsWith("\"'  ="), escaped);
        assertFalse(escaped.startsWith("\"="), escaped);
    }

    @Test
    void quotesAreDoubledAndNullIsEmpty() {
        assertEquals("\"a\"\"b,c\"", InventoryCsvExporter.escapeCell("a\"b,c"));
        assertEquals("\"\"", InventoryCsvExporter.escapeCell(null));
        assertEquals("\"123\"", InventoryCsvExporter.escapeCell(123));
    }

    @Test
    void fullCsvHasNoUnescapedFormulaCell() {
        byte[] bytes = InventoryCsvExporter.toCsvBytes(
                List.of("工号", "备注"),
                List.of(
                        List.of("E001", "=1+1"),
                        List.of("E002", "正常说明"),
                        List.of("E003", "+恶意公式")
                ));
        String text = new String(bytes, StandardCharsets.UTF_8);
        for (String line : text.split("\r\n")) {
            assertFalse(line.startsWith("="), line);
            for (String cell : line.split(",", -1)) {
                String bare = cell.replace("\"", "").trim();
                assertFalse(bare.startsWith("=") || bare.startsWith("+") || bare.startsWith("@"), line);
            }
        }
    }
}
