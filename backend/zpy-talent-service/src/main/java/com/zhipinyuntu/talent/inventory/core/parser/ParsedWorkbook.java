package com.zhipinyuntu.talent.inventory.core.parser;

import com.zhipinyuntu.talent.inventory.core.model.RawRowRecord;

import java.util.List;
import java.util.Map;

public record ParsedWorkbook(
        List<RawRowRecord> rows,
        Map<String, Integer> rowCounts,
        List<String> ignoredSensitiveColumns,
        int ignoredSensitiveCellCount,
        String encoding,
        String fileHash) {
}
