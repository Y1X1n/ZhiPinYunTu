package com.zhipinyuntu.talent.inventory.importing;

import java.util.List;

/**
 * 盘点 CSV 导出工具：UTF-8 BOM、双引号转义与公式注入中和。
 */
public final class InventoryCsvExporter {

    public static final String BOM = "\uFEFF";
    private static final char[] FORMULA_PREFIXES = {'=', '+', '-', '@'};

    private InventoryCsvExporter() {
    }

    /**
     * 转义单个 CSV 单元格：公式危险前缀前置单引号，内部双引号翻倍，统一用双引号包裹。
     */
    public static String escapeCell(Object value) {
        String s = value == null ? "" : String.valueOf(value);
        String trimmed = s.trim();
        // 数值类型（如对账差值 -3）不是公式，不做中和，避免 Excel 把负数当文本损坏
        if (!(value instanceof Number) && !trimmed.isEmpty() && isFormulaStart(trimmed.charAt(0))) {
            s = "'" + s;
        }
        String escaped = s.replace("\"", "\"\"");
        return "\"" + escaped + "\"";
    }

    private static boolean isFormulaStart(char c) {
        for (char p : FORMULA_PREFIXES) {
            if (p == c) {
                return true;
            }
        }
        return false;
    }

    public static byte[] toCsvBytes(List<String> headers, List<List<Object>> rows) {
        StringBuilder sb = new StringBuilder();
        sb.append(BOM);
        appendLine(sb, headers);
        if (rows != null) {
            for (List<Object> row : rows) {
                appendLine(sb, row);
            }
        }
        return sb.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8);
    }

    private static void appendLine(StringBuilder sb, List<?> cells) {
        if (cells != null) {
            for (int i = 0; i < cells.size(); i++) {
                if (i > 0) {
                    sb.append(',');
                }
                sb.append(escapeCell(cells.get(i)));
            }
        }
        sb.append("\r\n");
    }
}
