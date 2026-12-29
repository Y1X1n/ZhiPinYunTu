package com.zhipinyuntu.talent.inventory.core.parser;

import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.springframework.stereotype.Component;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

@Component
public class SampleWorkbookFactory {

    private static final List<String> ROSTER_HEADERS = List.of(
            "工号", "姓名", "部门编码", "岗位编码", "职级", "绩效等级", "潜力等级", "现职级任职月数");
    private static final List<String> EST_HEADERS = List.of(
            "部门编码", "岗位编码", "是否关键岗位", "核定编制人数", "上报在岗人数", "最低后备人数要求");
    private static final List<String> SUCC_HEADERS = List.of(
            "岗位编码", "后备员工工号", "上岗准备度", "提名人角色");
    private static final List<String> PROJ_HEADERS = List.of(
            "员工工号", "项目编码", "项目名称", "承担角色", "开始日期", "结束日期", "成果与职责说明");
    private static final List<String> CTRL_HEADERS = List.of("部门编码", "自报总人数", "自报高潜占比");

    private record PosSpec(String orgCode, String positionCode, String positionName, boolean key, int minSucc, int count) {
    }

    private static final List<PosSpec> POSITIONS = List.of(
            new PosSpec("IB", "IB-EXEC", "投行承做岗", true, 2, 20),
            new PosSpec("IB", "IB-PM", "投行项目负责人岗", true, 2, 15),
            new PosSpec("RS", "RS-LEAD", "资深研究负责人岗", true, 2, 5),
            new PosSpec("RS", "RS-ANALYST", "行业研究岗", false, 0, 20),
            new PosSpec("WM", "WM-ADVISOR", "财富管理投顾岗", true, 2, 25),
            new PosSpec("FT", "FT-DEV", "金融科技研发岗", false, 0, 20),
            new PosSpec("RC", "RC-COMPLY", "合规管理岗", false, 0, 10),
            new PosSpec("HRD", "HR-SPECIALIST", "人力资源专员岗", false, 0, 5));

    public List<String> sampleCodes() {
        return List.of("NORMAL_SEED", "HEADCOUNT_MISSING_ISSUES", "RATIO_SUCCESSOR_ISSUES");
    }

    public byte[] buildSampleXlsx(String code) {
        List<List<Object>> roster = baseRoster();
        List<List<Object>> est = baseEstablishment();
        List<List<Object>> succ = baseSuccessors();
        List<List<Object>> proj = baseProjects();

        switch (code) {
            case "NORMAL_SEED" -> {
                // 基准本身无异常
            }
            case "HEADCOUNT_MISSING_ISSUES" -> {
                // Excel 行号 = 数据索引 + 2（表头第 1 行）：HRD 组在行末，改这两行不影响 IB-EXEC 对账组
                int rowA = 115;
                int rowB = 118;
                roster.get(rowA).set(2, ""); // 部门编码缺失（Excel 第 117 行）
                roster.get(rowB).set(5, ""); // 绩效等级缺失（Excel 第 120 行）
                roster.get(30).set(0, roster.get(2).get(0)); // 第 32 行复制第 4 行工号制造重复
                for (List<Object> er : est) {
                    if ("IB".equals(er.get(0)) && "IB-EXEC".equals(er.get(1))) {
                        int reported = ((Number) er.get(4)).intValue();
                        er.set(4, reported + 4);
                    }
                }
                succ.get(0).set(1, "GJ9999");
            }
            case "RATIO_SUCCESSOR_ISSUES" -> {
                for (int i = 0; i < roster.size(); i++) {
                    List<Object> r = roster.get(i);
                    r.set(6, i < 36 ? "HIGH" : (i % 2 == 0 ? "MEDIUM" : "LOW")); // 高潜 36/120 = 30%
                    r.set(5, i < 45 ? (i % 3 == 0 ? "S" : "A") : (i % 2 == 0 ? "B" : "C")); // S+A 45/120 = 37.5%
                }
                // 投行前 20 人设 P3、接下来 8 人设 P2，触发高职级人数倒挂（20 > 8*2）
                int ibIdx = 0;
                for (List<Object> r : roster) {
                    if ("IB".equals(r.get(2))) {
                        String lv = ibIdx < 20 ? "P3" : (ibIdx < 28 ? "P2" : "P1");
                        r.set(4, lv);
                        ibIdx++;
                    }
                }
                succ = succ.stream().filter(row -> !"IB-PM".equals(row.get(0))).collect(java.util.stream.Collectors.toCollection(ArrayList::new));
            }
            default -> throw new IllegalArgumentException("未知的受控测试包编码: " + code);
        }

        // 让 CONTROL_SUM 自报总人数与实际底表行数一致，避免 R06 在正常/比例包误报
        List<List<Object>> ctrlRows = new ArrayList<>();
        ctrlRows.add(new ArrayList<>(List.of("", roster.size(), "")));

        return writeXlsx(List.of(
                Map.entry("员工底表", toTable(ROSTER_HEADERS, roster)),
                Map.entry("岗位编制与人数上报表", toTable(EST_HEADERS, est)),
                Map.entry("关键岗位后备推荐表", toTable(SUCC_HEADERS, succ)),
                Map.entry("项目经历与历练表", toTable(PROJ_HEADERS, proj)),
                Map.entry("汇总控制表", toTable(CTRL_HEADERS, ctrlRows))
        ));
    }

    public byte[] buildTemplateXlsx() {
        List<List<Object>> oneRoster = List.of(new ArrayList<Object>(List.of("GJ0001", "示例员工", "IB", "IB-EXEC", "VP", "A", "MEDIUM", 24)));
        List<List<Object>> oneEst = List.of(new ArrayList<Object>(List.of("IB", "IB-EXEC", "是", 20, 20, 2)));
        List<List<Object>> oneSucc = List.of(new ArrayList<Object>(List.of("IB-EXEC", "GJ0002", "READY_NOW", "BIZ")));
        List<List<Object>> oneProj = List.of(new ArrayList<Object>(List.of("GJ0001", "PRJ-001", "示例项目", "核心成员", "2025-01-01", "2025-12-01", "示例成果说明")));
        return writeXlsx(List.of(
                Map.entry("员工底表", toTable(ROSTER_HEADERS, oneRoster)),
                Map.entry("岗位编制与人数上报表", toTable(EST_HEADERS, oneEst)),
                Map.entry("关键岗位后备推荐表", toTable(SUCC_HEADERS, oneSucc)),
                Map.entry("项目经历与历练表", toTable(PROJ_HEADERS, oneProj)),
                Map.entry("汇总控制表", toTable(CTRL_HEADERS, List.of()))
        ));
    }

    public byte[] buildTemplateCsvZip() {
        try {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            try (ZipOutputStream zos = new ZipOutputStream(bos, StandardCharsets.UTF_8)) {
                putZip(zos, "01_员工底表.csv", csv(ROSTER_HEADERS, List.of(List.of("GJ0001", "示例员工", "IB", "IB-EXEC", "VP", "A", "MEDIUM", 24))));
                putZip(zos, "02_岗位编制与人数上报表.csv", csv(EST_HEADERS, List.of(List.of("IB", "IB-EXEC", "是", 20, 20, 2))));
                putZip(zos, "03_关键岗位后备推荐表.csv", csv(SUCC_HEADERS, List.of(List.of("IB-EXEC", "GJ0002", "READY_NOW", "BIZ"))));
                putZip(zos, "04_项目经历与历练表.csv", csv(PROJ_HEADERS, List.of(List.of("GJ0001", "PRJ-001", "示例项目", "核心成员", "2025-01-01", "2025-12-01", "成果"))));
                zos.putNextEntry(new ZipEntry("字段说明.txt"));
                zos.write("按 Sheet 对应模板填写后逐个上传 CSV 即可。敏感列（身份证/手机号等）即使存在也不会入库。\n".getBytes(StandardCharsets.UTF_8));
                zos.closeEntry();
            }
            return bos.toByteArray();
        } catch (Exception ex) {
            throw new IllegalStateException("生成 CSV 模板 zip 失败", ex);
        }
    }

    private void putZip(ZipOutputStream zos, String name, byte[] data) throws Exception {
        zos.putNextEntry(new ZipEntry(name));
        zos.write(data);
        zos.closeEntry();
    }

    private byte[] csv(List<String> headers, List<List<Object>> rows) {
        StringBuilder sb = new StringBuilder("﻿");
        appendCsvRow(sb, headers);
        for (List<Object> r : rows) {
            appendCsvRow(sb, r);
        }
        return sb.toString().getBytes(StandardCharsets.UTF_8);
    }

    private void appendCsvRow(StringBuilder sb, List<?> row) {
        for (int i = 0; i < row.size(); i++) {
            if (i > 0) sb.append(',');
            String s = row.get(i) == null ? "" : String.valueOf(row.get(i));
            if (s.contains(",") || s.contains("\"") || s.contains("\n")) {
                s = "\"" + s.replace("\"", "\"\"") + "\"";
            }
            sb.append(s);
        }
        sb.append("\r\n");
    }

    private List<List<Object>> baseRoster() {
        List<List<Object>> rows = new ArrayList<>();
        int seq = 1;
        int otherPerf = 0;
        int otherPotential = 0;
        for (PosSpec p : POSITIONS) {
            for (int k = 0; k < p.count(); k++) {
                String empNo = String.format("GJ%04d", seq);
                String name = "模拟员工" + String.format("%03d", seq);
                String level = k < Math.ceil(p.count() * 0.5) ? "P1" : (k < Math.floor(p.count() * 0.8) ? "P2" : "P3");
                // 员工按部门排序。交错分配样例等级，避免将所有高潜/高绩效集中在第一个部门。
                // 全批次仍为 S/A/B/C = 8/16/48/48，潜力高/中/低 = 17/68/35。
                String perf = seq % 5 == 3 ? (seq % 3 == 0 ? "S" : "A") : (otherPerf++ % 2 == 0 ? "B" : "C");
                String pot = seq % 7 == 3 ? "HIGH" : (otherPotential++ % 3 == 0 ? "LOW" : "MEDIUM");
                int tenure = 24 + (seq % 12);
                rows.add(new ArrayList<>(List.of(empNo, name, p.orgCode(), p.positionCode(), level, perf, pot, tenure)));
                seq++;
            }
        }
        return rows;
    }

    private List<List<Object>> baseEstablishment() {
        List<List<Object>> rows = new ArrayList<>();
        for (PosSpec p : POSITIONS) {
            rows.add(new ArrayList<>(List.of(p.orgCode(), p.positionCode(), p.key() ? "是" : "否", p.count(), p.count(), p.minSucc())));
        }
        return rows;
    }

    private List<List<Object>> baseSuccessors() {
        // 每个关键岗位选 3 名来自【不同 position_code】的员工，避免候选人即本岗现任者
        Map<String, String> sourcePosForKey = new LinkedHashMap<>();
        sourcePosForKey.put("IB-EXEC", "IB-PM");
        sourcePosForKey.put("IB-PM", "IB-EXEC");
        sourcePosForKey.put("RS-LEAD", "RS-ANALYST");
        sourcePosForKey.put("WM-ADVISOR", "FT-DEV");

        Map<String, List<String>> empByPos = new LinkedHashMap<>();
        for (List<Object> r : baseRoster()) {
            String pos = (String) r.get(3);
            empByPos.computeIfAbsent(pos, k -> new ArrayList<>()).add((String) r.get(0));
        }
        List<List<Object>> rows = new ArrayList<>();
        for (Map.Entry<String, String> e : sourcePosForKey.entrySet()) {
            List<String> pool = empByPos.get(e.getValue());
            rows.add(new ArrayList<>(List.of(e.getKey(), pool.get(0), "READY_NOW", "BIZ")));
            rows.add(new ArrayList<>(List.of(e.getKey(), pool.get(1), "READY_1Y", "HR")));
            rows.add(new ArrayList<>(List.of(e.getKey(), pool.get(2), "READY_1Y", "HR")));
        }
        return rows;
    }

    private List<List<Object>> baseProjects() {
        List<List<Object>> rows = new ArrayList<>();
        for (int i = 0; i < 30; i++) {
            String emp = String.format("GJ%04d", i + 1);
            rows.add(new ArrayList<>(List.of(emp, "PRJ-" + (i + 1), "重点业务模拟项目" + (i + 1),
                    i % 2 == 0 ? "项目核心成员" : "模块负责人", "2025-01-10", "2025-11-20", "按期交付模拟项目模块成果并通过质量验收")));
        }
        return rows;
    }

    private List<List<Object>> toTable(List<String> headers, List<List<Object>> rows) {
        List<List<Object>> out = new ArrayList<>();
        out.add(new ArrayList<Object>(headers));
        out.addAll(rows);
        return out;
    }

    private byte[] writeXlsx(List<Map.Entry<String, List<List<Object>>>> sheets) {
        try (XSSFWorkbook wb = new XSSFWorkbook(); ByteArrayOutputStream bos = new ByteArrayOutputStream()) {
            for (Map.Entry<String, List<List<Object>>> entry : sheets) {
                Sheet sh = wb.createSheet(entry.getKey());
                List<List<Object>> data = entry.getValue();
                for (int r = 0; r < data.size(); r++) {
                    Row row = sh.createRow(r);
                    List<Object> vals = data.get(r);
                    for (int c = 0; c < vals.size(); c++) {
                        Object v = vals.get(c);
                        if (v == null) {
                            row.createCell(c).setCellValue("");
                        } else if (v instanceof Number n) {
                            row.createCell(c).setCellValue(n.doubleValue());
                        } else {
                            row.createCell(c).setCellValue(String.valueOf(v));
                        }
                    }
                }
            }
            wb.write(bos);
            return bos.toByteArray();
        } catch (Exception ex) {
            throw new IllegalStateException("生成 XLSX 失败", ex);
        }
    }
}
