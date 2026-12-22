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
}
