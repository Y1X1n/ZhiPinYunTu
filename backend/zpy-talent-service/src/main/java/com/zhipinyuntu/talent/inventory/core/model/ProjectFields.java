package com.zhipinyuntu.talent.inventory.core.model;

import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.Map;

/** Never shorten a business key or silently discard project evidence. */
public final class ProjectFields {
    private ProjectFields() {}

    private record Limit(String key, String alias, String label, int max) {}
    private static final Limit[] LIMITS = {
            new Limit("project_code", "projectCode", "项目编码", 64),
            new Limit("project_name", "projectName", "项目名称", 120),
            new Limit("project_type", "projectType", "项目类型", 32),
            new Limit("role_in_project", "roleInProject", "承担角色", 80),
            new Limit("outcome_summary", "outcomeSummary", "项目成果", 4000)
    };

    public static String lengthError(Map<String, ?> fields) {
        for (Limit limit : LIMITS) {
            Object raw = fields.get(limit.key());
            if (raw == null || raw.toString().isBlank()) raw = fields.get(limit.alias());
            if (raw == null) continue;
            String text = raw.toString().trim();
            if (text.codePointCount(0, text.length()) > limit.max()) {
                return limit.label() + "超过 " + limit.max() + " 字符，请修正原始数据";
            }
        }
        return null;
    }

    public static LocalDate date(Map<String, ?> fields, String key, String alias) {
        Object raw = fields.get(key);
        if (raw == null || raw.toString().isBlank()) raw = fields.get(alias);
        if (raw == null || raw.toString().isBlank()) return null;
        String text = raw.toString().strip();
        if (text.length() != 10 || text.startsWith("0000")) {
            throw new DateTimeParseException("日期须为 YYYY-MM-DD", text, 0);
        }
        return LocalDate.parse(text);
    }
}
