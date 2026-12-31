package com.zhipinyuntu.talent.inventory.core.model;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;

public record IssueDraft(
        String ruleCode,
        String severity,
        String category,
        String entityType,
        String sheetName,
        Integer rowIndex,
        String bizKey,
        String orgCode,
        String fieldName,
        String rawValue,
        String expectedDesc,
        BigDecimal metricValue,
        BigDecimal compareValue,
        String detail) {

    public IssueDraft {
        rawValue = rawValue == null ? null : rawValue.substring(0, Math.min(rawValue.length(), 500));
        detail = detail == null ? "" : detail.substring(0, Math.min(detail.length(), 480));
    }

    public String fingerprint() {
        String src = String.join("|",
                str(ruleCode), str(sheetName), str(rowIndex), str(fieldName), str(rawValue));
        // R07 为聚合问题，没有原表行号。同一百分比不能让不同部门或指标共用 ACK。
        if ("R07_RATIO_OUT_OF_RANGE".equals(ruleCode)) {
            src += "|" + str(orgCode) + "|" + str(bizKey);
        }
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(md.digest(src.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception ex) {
            throw new IllegalStateException("SHA-256 unavailable", ex);
        }
    }

    private static String str(Object v) {
        return v == null ? "" : String.valueOf(v);
    }
}
