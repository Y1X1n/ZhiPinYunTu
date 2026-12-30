package com.zhipinyuntu.talent.inventory.core.parser;

import com.zhipinyuntu.talent.inventory.core.model.RawRowRecord;
import com.zhipinyuntu.talent.inventory.core.model.ProjectFields;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipEntry;
import org.apache.commons.csv.CSVFormat;
import org.apache.commons.csv.CSVParser;
import org.apache.commons.csv.CSVRecord;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.CellType;
import org.apache.poi.ss.usermodel.DataFormatter;
import org.apache.poi.ss.usermodel.DateUtil;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.ss.usermodel.WorkbookFactory;
import org.springframework.stereotype.Component;

import java.io.ByteArrayInputStream;
import java.io.InputStreamReader;
import java.math.BigDecimal;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

@Component
public class InventoryParser {

    public static final long MAX_FILE_BYTES = 10L * 1024 * 1024;
    public static final int MAX_SHEET_ROWS = 20000;

    private static final List<String> SENSITIVE_KEYWORDS = List.of(
            "身份证", "手机号", "手机", "电话", "银行卡", "住址", "婚育", "婚姻", "宗教", "健康", "病历", "照片");

    private static final Map<String, String> HEADER_ALIASES = buildAliases();

    public ParsedWorkbook parse(String fileName, byte[] data) {
        if (data == null || data.length == 0) {
            throw new InventoryParseException(45005, "导入文件为空");
        }
        if (data.length > MAX_FILE_BYTES) {
            throw new InventoryParseException(60005, "文件大小超出限制（最大 10MB）");
        }
        String name = fileName == null ? "" : fileName.trim().toLowerCase(Locale.ROOT);
        String fileHash = sha256Hex(data);
        List<RawRowRecord> allRows = new ArrayList<>();
        Map<String, Integer> rowCounts = new LinkedHashMap<>();
        List<String> ignoredColumns = new ArrayList<>();
        int[] ignoredCells = new int[]{0};
        String encoding = "UTF-8";
        try {
            if (name.endsWith(".xlsx") || (!name.endsWith(".csv") && data.length > 2 && data[0] == 'P' && data[1] == 'K')) {
                parseXlsx(data, allRows, rowCounts, ignoredColumns, ignoredCells);
            } else if (name.endsWith(".csv")) {
                String[] csvText = new String[1];
                Charset cs = StandardCharsets.UTF_8;
                try {
                    csvText[0] = new String(data, cs);
                    if (csvText[0].contains("�")) {
                        throw new java.nio.charset.CharacterCodingException();
                    }
                } catch (Exception ex) {
                    cs = Charset.forName("GB18030");
                    csvText[0] = new String(data, cs);
                }
                encoding = cs.name();
                String text = csvText[0].startsWith("﻿") ? csvText[0].substring(1) : csvText[0];
                parseCsvRows(text, fileName, allRows, rowCounts, ignoredColumns, ignoredCells);
            } else {
                throw new InventoryParseException(60001, "仅支持 .xlsx 或 .csv 文件");
            }
        } catch (InventoryParseException ex) {
            throw ex;
        } catch (Exception ex) {
            throw new InventoryParseException(45011, "文件解析失败，请检查是否为有效的 xlsx/csv 文件（" + ex.getClass().getSimpleName() + "）", ex);
        }
        if (allRows.isEmpty()) {
            throw new InventoryParseException(45005, "未解析到任何有效数据行，请核对模板表头与内容");
        }
        return new ParsedWorkbook(List.copyOf(allRows), rowCounts, List.copyOf(ignoredColumns), ignoredCells[0], encoding, fileHash);
    }

    private void parseXlsx(byte[] data, List<RawRowRecord> allRows, Map<String, Integer> rowCounts,
                           List<String> ignoredColumns, int[] ignoredCells) throws Exception {
        checkExpandedSize(data);
        DataFormatter fmt = new DataFormatter(Locale.CHINA);
        try (Workbook wb = WorkbookFactory.create(new ByteArrayInputStream(data))) {
            for (int s = 0; s < wb.getNumberOfSheets(); s++) {
                Sheet sheet = wb.getSheetAt(s);
                String sheetName = sheet.getSheetName();
                int headerRowIdx = -1;
                for (int r = 0; r <= Math.min(sheet.getLastRowNum(), 50); r++) {
                    Row row = sheet.getRow(r);
                    if (row != null && countNonBlank(row, fmt) > 0) {
                        headerRowIdx = r;
                        break;
                    }
                }
                if (headerRowIdx < 0) {
                    continue;
                }
                Row headerRow = sheet.getRow(headerRowIdx);
                int maxCol = Math.max(0, headerRow.getLastCellNum());
                List<String> rawHeaders = new ArrayList<>();
                List<String> keys = new ArrayList<>();
                List<Boolean> sensitiveFlags = new ArrayList<>();
                for (int c = 0; c < maxCol; c++) {
                    String h = cellText(headerRow.getCell(c), fmt);
                    rawHeaders.add(h);
                    boolean sens = isSensitiveHeader(h);
                    sensitiveFlags.add(sens);
                    keys.add(sens ? null : mapHeader(h));
                    if (sens && !h.isBlank() && !ignoredColumns.contains(h)) {
                        ignoredColumns.add(h);
                    }
                }
                String entity = detectEntity(sheetName, keys, "");
                List<RawRowRecord> sheetRecords = new ArrayList<>();
                for (int r = headerRowIdx + 1; r <= sheet.getLastRowNum(); r++) {
                    Row row = sheet.getRow(r);
                    if (row == null) {
                        continue;
                    }
                    Map<String, String> rawMap = new LinkedHashMap<>();
                    Map<String, Object> parsedMap = new LinkedHashMap<>();
                    boolean anyNonBlank = false;
                    for (int c = 0; c < rawHeaders.size(); c++) {
                        String h = rawHeaders.get(c);
                        String val = c < maxCol ? cellText(row.getCell(c), fmt) : "";
                        if (!val.isBlank()) {
                            anyNonBlank = true;
                        }
                        if (Boolean.TRUE.equals(sensitiveFlags.get(c))) {
                            if (!val.isBlank()) {
                                ignoredCells[0]++;
                            }
                            continue;
                        }
                        String key = keys.get(c);
                        if (key == null || key.isBlank()) {
                            continue;
                        }
                        if (!rawMap.getOrDefault(key, "").isBlank()) {
                            continue;
                        }
                        rawMap.put(key, val);
                        Cell cell = row.getCell(c);
                        if (("start_date".equals(key) || "end_date".equals(key)) && cell != null
                                && cell.getCellType() == CellType.NUMERIC && DateUtil.isCellDateFormatted(cell)) {
                            // 保留原表显示值，按 Excel 日期系统解析，避免地区格式导致合法日期被误报。
                            parsedMap.put(key, cell.getLocalDateTimeCellValue().toLocalDate().toString());
                        } else {
                            parsedMap.put(key, parseValue(key, val));
                        }
                    }
                    if (!anyNonBlank || entity == null) {
                        continue;
                    }
                    checkRowLimit(sheetRecords.size());
                    sheetRecords.add(new RawRowRecord(entity, sheetName, r + 1, buildBizKey(entity, parsedMap), rawMap, parsedMap));
                }
                allRows.addAll(sheetRecords);
                rowCounts.merge(entity == null ? "UNKNOWN" : entity, sheetRecords.size(), Integer::sum);
            }
        }
    }

    private void parseCsvRows(String text, String fileName, List<RawRowRecord> allRows, Map<String, Integer> rowCounts,
                              List<String> ignoredColumns, int[] ignoredCells) throws Exception {
        CSVFormat format = CSVFormat.DEFAULT.builder().setSkipHeaderRecord(false).setIgnoreEmptyLines(false).build();
        try (CSVParser parser = format.parse(new java.io.StringReader(text))) {
            var records = parser.iterator();
            if (!records.hasNext()) {
                return;
            }
            CSVRecord headerRec = records.next();
            int cols = headerRec.size();
            List<String> rawHeaders = new ArrayList<>();
            List<String> keys = new ArrayList<>();
            List<Boolean> sensitiveFlags = new ArrayList<>();
            for (int c = 0; c < cols; c++) {
                String h = headerRec.get(c) == null ? "" : headerRec.get(c).trim();
                rawHeaders.add(h);
                boolean sens = isSensitiveHeader(h);
                sensitiveFlags.add(sens);
                keys.add(sens ? null : mapHeader(h));
                if (sens && !h.isBlank() && !ignoredColumns.contains(h)) {
                    ignoredColumns.add(h);
                }
            }
            String entity = detectEntity(fileName == null ? "CSV" : fileName, keys, "");
            List<RawRowRecord> csvRecords = new ArrayList<>();
            while (records.hasNext()) {
                CSVRecord rec = records.next();
                Map<String, String> rawMap = new LinkedHashMap<>();
                Map<String, Object> parsedMap = new LinkedHashMap<>();
                boolean anyNonBlank = false;
                for (int c = 0; c < cols; c++) {
                    String val = c < rec.size() ? (rec.get(c) == null ? "" : rec.get(c).trim()) : "";
                    if (!val.isBlank()) {
                        anyNonBlank = true;
                    }
                    if (Boolean.TRUE.equals(sensitiveFlags.get(c))) {
                        if (!val.isBlank()) {
                            ignoredCells[0]++;
                        }
                        continue;
                    }
                    String key = keys.get(c);
                    if (key == null || key.isBlank()) {
                        continue;
                    }
                    if (!rawMap.getOrDefault(key, "").isBlank()) {
                        continue;
                    }
                    rawMap.put(key, val);
                    parsedMap.put(key, parseValue(key, val));
                }
                if (!anyNonBlank) {
                    continue;
                }
                checkRowLimit(csvRecords.size());
                csvRecords.add(new RawRowRecord(entity == null ? "EMPLOYEE" : entity, fileName == null ? "CSV" : fileName,
                        Math.toIntExact(rec.getRecordNumber()), buildBizKey(entity == null ? "EMPLOYEE" : entity, parsedMap), rawMap, parsedMap));
            }
            allRows.addAll(csvRecords);
            rowCounts.merge(entity == null ? "EMPLOYEE" : entity, csvRecords.size(), Integer::sum);
        }
    }

    // Bound work before constructing the POI object graph. Do not change process-wide POI settings.
    static void checkExpandedSize(byte[] data) throws java.io.IOException {
        final long mib = 1024L * 1024;
        byte[] buffer = new byte[16384];
        long total = 0;
        int parts = 0;
        try (var zip = new ZipInputStream(new ByteArrayInputStream(data))) {
            for (ZipEntry entry; (entry = zip.getNextEntry()) != null; ) {
                if (++parts > 2048) throw new InventoryParseException(60005, "工作簿组件过多，请拆分导入");
                long size = 0;
                for (int n; (n = zip.read(buffer)) != -1; ) {
                    size += n;
                    total += n;
                    if (size > 24 * mib || total > 48 * mib) {
                        throw new InventoryParseException(60005, "工作簿展开后过大，请拆分导入");
                    }
                }
            }
        }
    }

    private static void checkRowLimit(int acceptedRows) {
        if (acceptedRows >= MAX_SHEET_ROWS) {
            throw new InventoryParseException(45006, "单表数据行数超过上限（20000 行），请拆分后再导入");
        }
    }

    private static String cellText(Cell cell, DataFormatter fmt) {
        if (cell == null) {
            return "";
        }
        String s = fmt.formatCellValue(cell);
        if (s == null) {
            return "";
        }
        s = s.trim();
        if (s.matches("^-?\\d+\\.0+$")) {
            s = s.replaceAll("\\.0+$", "");
        }
        return s;
    }

    private static int countNonBlank(Row row, DataFormatter fmt) {
        int n = 0;
        for (int c = 0; c < row.getLastCellNum(); c++) {
            if (!cellText(row.getCell(c), fmt).isBlank()) {
                n++;
            }
        }
        return n;
    }

    static boolean isSensitiveHeader(String header) {
        if (header == null || header.isBlank()) {
            return false;
        }
        String compact = header.replaceAll("[\\s（）()\\[\\]【】]", "");
        for (String kw : SENSITIVE_KEYWORDS) {
            if (compact.contains(kw)) {
                return true;
            }
        }
        return false;
    }

    static String mapHeader(String header) {
        if (header == null) {
            return null;
        }
        String h = header.trim();
        String compact = h.replaceAll("\\s+", "");
        if (HEADER_ALIASES.containsKey(compact)) {
            return HEADER_ALIASES.get(compact);
        }
        if (KNOWN_KEYS.contains(h)) {
            return h;
        }
        return "extra:" + h;
    }

    private static final Set<String> KNOWN_KEYS = Set.of(
            "employee_no", "display_name", "org_code", "position_code", "job_family", "job_level",
            "performance_rating", "potential_level", "level_tenure_months", "tenure_years",
            "is_key_position", "authorized_headcount", "reported_headcount", "min_successors",
            "candidate_employee_no", "readiness", "nomination_source", "project_code", "project_name",
            "project_type", "role_in_project", "start_date", "end_date", "outcome_summary", "skill_tags",
            "control_headcount", "reported_high_potential_pct", "reported_share_pct");

    private static String detectEntity(String sheetOrFileName, List<String> keys, String fallback) {
        String name = sheetOrFileName == null ? "" : sheetOrFileName;
        Set<String> ks = keys.stream().filter(k -> k != null && !k.startsWith("extra:")).collect(java.util.stream.Collectors.toSet());
        if (ks.contains("reported_share_pct") || ks.contains("reported_high_potential_pct") || ks.contains("control_headcount") || name.contains("汇总控制")) {
            return "CONTROL_SUM";
        }
        if (name.contains("员工底表") || name.contains("花名册")) {
            return "EMPLOYEE";
        }
        if (name.contains("编制")) {
            return "ESTABLISHMENT";
        }
        if (name.contains("后备")) {
            return "SUCCESSOR";
        }
        if (name.contains("项目经历") || name.contains("历练表")) {
            return "PROJECT";
        }
        if (ks.contains("performance_rating") || ks.contains("potential_level")) {
            return "EMPLOYEE";
        }
        if (ks.contains("reported_headcount") || ks.contains("authorized_headcount")) {
            return "ESTABLISHMENT";
        }
        if (ks.contains("candidate_employee_no")) {
            return "SUCCESSOR";
        }
        if (ks.contains("project_code")) {
            return "PROJECT";
        }
        return fallback == null || fallback.isEmpty() ? null : fallback;
    }

    private static Object parseValue(String key, String val) {
        if (val == null || val.isBlank()) {
            return null;
        }
        switch (key) {
            case "performance_rating" -> {
                String v = val.trim().toUpperCase(Locale.ROOT);
                return Set.of("S", "A", "B", "C", "D").contains(v) ? v : val.trim();
            }
            case "potential_level" -> {
                return switch (val.trim()) {
                    case "高", "HIGH" -> "HIGH";
                    case "中", "MEDIUM" -> "MEDIUM";
                    case "低", "LOW" -> "LOW";
                    default -> val.trim().toUpperCase(Locale.ROOT);
                };
            }
            case "readiness" -> {
                return switch (val.trim()) {
                    case "即战", "READY_NOW", "0-1年" -> "READY_NOW";
                    case "1年", "1年内", "一年内", "READY_1Y" -> "READY_1Y";
                    case "2年", "2年内", "两年内", "READY_2Y" -> "READY_2Y";
                    case "暂不推荐", "NOT_READY" -> "NOT_READY";
                    default -> val.trim().toUpperCase(Locale.ROOT);
                };
            }
            case "is_key_position" -> {
                String v = val.trim().toLowerCase(Locale.ROOT);
                if (Set.of("是", "y", "yes", "true", "1").contains(v)) {
                    return Boolean.TRUE;
                }
                if (Set.of("否", "n", "no", "false", "0").contains(v)) {
                    return Boolean.FALSE;
                }
                return null;
            }
            case "authorized_headcount", "reported_headcount", "min_successors", "level_tenure_months", "control_headcount" -> {
                try {
                    BigDecimal bd = new BigDecimal(val.trim());
                    if (bd.stripTrailingZeros().scale() <= 0) {
                        return bd.intValueExact();
                    }
                    return null;
                } catch (Exception ex) {
                    return null;
                }
            }
            case "tenure_years" -> {
                try {
                    return Double.parseDouble(val.trim());
                } catch (Exception ex) {
                    return null;
                }
            }
            case "skill_tags" -> Arrays.stream(val.split("[,，、]")).map(String::trim).filter(s -> !s.isEmpty()).toList();
            default -> val.trim();
        }
        return val.trim();
    }

    private static String buildBizKey(String entityType, Map<String, Object> p) {
        if ("PROJECT".equals(entityType)) {
            String error = ProjectFields.lengthError(p);
            if (error != null) throw new InventoryParseException(45011, error);
        }
        switch (entityType) {
            case "EMPLOYEE", "ESTABLISHMENT", "PROJECT" -> {
                return RawRowRecord.identity(entityType, p);
            }
            case "SUCCESSOR" -> {
                Object pos = p.get("position_code");
                Object emp = p.get("candidate_employee_no");
                return (pos == null ? "" : pos) + "|" + (emp == null ? "" : emp);
            }
            default -> {
                Object o = p.get("org_code");
                return o == null || String.valueOf(o).isBlank() ? "ALL" : String.valueOf(o);
            }
        }
    }

    public static String sha256Hex(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (Exception ex) {
            throw new IllegalStateException(ex);
        }
    }

    private static Map<String, String> buildAliases() {
        Map<String, String> m = new LinkedHashMap<>();
        m.put("工号", "employee_no");
        m.put("员工工号", "employee_no");
        m.put("员工编号", "employee_no");
        m.put("人员编号", "employee_no");
        m.put("姓名", "display_name");
        m.put("姓名/代号", "display_name");
        m.put("姓名或代号", "display_name");
        m.put("部门编码", "org_code");
        m.put("部门代码", "org_code");
        m.put("岗位编码", "position_code");
        m.put("岗位代码", "position_code");
        m.put("序列", "job_family");
        m.put("岗位序列", "job_family");
        m.put("职级", "job_level");
        m.put("绩效等级", "performance_rating");
        m.put("绩效", "performance_rating");
        m.put("潜力等级", "potential_level");
        m.put("潜力", "potential_level");
        m.put("现职级任职月数", "level_tenure_months");
        m.put("司龄（年）", "tenure_years");
        m.put("司龄", "tenure_years");
        m.put("是否关键岗位", "is_key_position");
        m.put("核定编制人数", "authorized_headcount");
        m.put("核定编制", "authorized_headcount");
        m.put("上报在岗人数", "reported_headcount");
        m.put("上报人数", "reported_headcount");
        m.put("最低后备人数要求", "min_successors");
        m.put("最低后备人数", "min_successors");
        m.put("后备员工工号", "candidate_employee_no");
        m.put("后备工号", "candidate_employee_no");
        m.put("候选人工号", "candidate_employee_no");
        m.put("上岗准备度", "readiness");
        m.put("准备度", "readiness");
        m.put("提名人角色", "nomination_source");
        m.put("项目编码", "project_code");
        m.put("项目名称", "project_name");
        m.put("项目类型", "project_type");
        m.put("承担角色", "role_in_project");
        m.put("开始日期", "start_date");
        m.put("结束日期", "end_date");
        m.put("成果与职责说明", "outcome_summary");
        m.put("成果说明", "outcome_summary");
        m.put("技能/能力标签", "skill_tags");
        m.put("技能标签", "skill_tags");
        m.put("自报总人数", "control_headcount");
        m.put("控制人数", "control_headcount");
        m.put("自报高潜占比", "reported_high_potential_pct");
        m.put("自报结构占比", "reported_share_pct");
        return m;
    }
}
