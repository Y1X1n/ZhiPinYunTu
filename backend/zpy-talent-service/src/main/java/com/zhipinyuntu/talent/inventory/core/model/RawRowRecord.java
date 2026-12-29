package com.zhipinyuntu.talent.inventory.core.model;

import java.util.Map;

public record RawRowRecord(
        String entityType,
        String sheetName,
        int rowIndex,
        String bizKey,
        Map<String, String> rawMap,
        Map<String, Object> parsedMap) {

    public RawRowRecord {
        rawMap = rawMap == null ? Map.of() : java.util.Collections.unmodifiableMap(new java.util.LinkedHashMap<>(rawMap));
        parsedMap = parsedMap == null ? Map.of() : java.util.Collections.unmodifiableMap(new java.util.LinkedHashMap<>(parsedMap));
    }

    /** R02 按原字段重建，兼容旧暂存行中只有工号或被截断的 biz_key。 */
    public static String identity(String type, Map<String, Object> parsed) {
        return switch (type) {
            case "EMPLOYEE" -> part(parsed.get("employee_no"));
            case "ESTABLISHMENT" -> pair(parsed.get("org_code"), parsed.get("position_code"));
            case "PROJECT" -> pair(parsed.get("employee_no"), parsed.get("project_code"));
            default -> null;
        };
    }

    private static String part(Object value) {
        if (value == null || value.toString().isBlank()) return null;
        return value.toString().strip();
    }

    private static String pair(Object left, Object right) {
        String a = part(left);
        String b = part(right);
        if (a == null || b == null) return null;
        return escape(a) + "|" + escape(b);
    }

    private static String escape(String value) {
        return value.replace("%", "%25").replace("|", "%7C");
    }
}
