package com.zhipinyuntu.talent.inventory.core.rule;

import com.zhipinyuntu.talent.inventory.core.model.InventoryRefData;
import com.zhipinyuntu.talent.inventory.core.model.IssueDraft;
import com.zhipinyuntu.talent.inventory.core.model.LevelInfo;
import com.zhipinyuntu.talent.inventory.core.model.PositionInfo;
import com.zhipinyuntu.talent.inventory.core.model.ProjectFields;
import com.zhipinyuntu.talent.inventory.core.model.RawRowRecord;
import com.zhipinyuntu.talent.inventory.core.model.RuleSettings;
import com.zhipinyuntu.talent.inventory.core.parser.InventoryParser;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

@Component
public class InventoryRuleEngine {

    private static final List<String> PERF_VALUES = List.of("S", "A", "B", "C", "D");
    private static final List<String> POT_VALUES = List.of("HIGH", "MEDIUM", "LOW");
    private static final Set<String> VALID_READINESS = Set.of("READY_NOW", "READY_1Y", "READY_2Y");

    public RuleEvalResult evaluate(List<RawRowRecord> rows, InventoryRefData ref, Map<String, RuleSettings> settings) {
        List<RawRowRecord> safeRows = rows == null ? List.of() : rows;
        Map<String, RuleSettings> cfg = new LinkedHashMap<>(RuleSettings.defaults());
        if (settings != null) cfg.putAll(settings);
        List<RawRowRecord> emp = byEntity(safeRows, "EMPLOYEE");
        List<RawRowRecord> est = byEntity(safeRows, "ESTABLISHMENT");
        List<RawRowRecord> succ = byEntity(safeRows, "SUCCESSOR");
        List<RawRowRecord> proj = projectScope(byEntity(safeRows, "PROJECT"), emp);
        List<RawRowRecord> ctrl = byEntity(safeRows, "CONTROL_SUM");

        List<IssueDraft> out = new ArrayList<>();
        Map<String, OrgOrPos> orgs = new HashMap<>();
        ref.orgByCode().forEach((k, v) -> orgs.put(k, new OrgOrPos(v.id(), v.orgName())));
        Map<String, PositionInfo> posMap = ref.positionByCode();

        // R01 必填缺失
        if (enabled(cfg, "R01_REQUIRED_MISSING")) {
            RuleSettings s = cfg.get("R01_REQUIRED_MISSING");
            List<String> fields = s.params().get("requiredRosterFields") instanceof List<?> l
                    ? l.stream().map(String::valueOf).toList()
                    : RuleSettings.defaults().get("R01_REQUIRED_MISSING").params().get("requiredRosterFields") instanceof List<?> dl
                        ? dl.stream().map(String::valueOf).toList() : List.of();
            checkRequired(est, List.of("org_code", "position_code", "authorized_headcount", "reported_headcount"), s, out);
            checkRequired(succ, List.of("position_code", "candidate_employee_no", "readiness"), s, out);
            checkRequired(proj, List.of("employee_no", "project_code", "project_name", "role_in_project"), s, out);
            if (emp.isEmpty()) {
                out.add(issue(s, "R01_REQUIRED_MISSING", "MISSING", "EMPLOYEE", null, "EMPLOYEE", null,
                        null, "员工底表", null, null, "员工底表无有效数据行"));
            }
            if (est.isEmpty()) {
                out.add(issue(s, "R01_REQUIRED_MISSING", "MISSING", "ESTABLISHMENT", null, "ESTABLISHMENT", null,
                        null, "ESTABLISHMENT", null, null, "缺少岗位编制与人数上报表数据"));
            }
            checkRequired(emp, fields, s, out);
        }

        // R02 主键重复
        if (enabled(cfg, "R02_DUPLICATE_KEY")) {
            RuleSettings s = cfg.get("R02_DUPLICATE_KEY");
            checkDuplicates(emp, "employee_no", "工号", s, out);
            checkDuplicates(est, "org_code+position_code", "部门与岗位组合", s, out);
            checkDuplicates(proj, "employee_no+project_code", "员工与项目组合", s, out);
        }

        // R03 格式/枚举非法
        if (enabled(cfg, "R03_TYPE_OR_ENUM_INVALID")) {
            RuleSettings s = cfg.get("R03_TYPE_OR_ENUM_INVALID");
            for (RawRowRecord r : emp) {
                checkEnum(s, out, r, "performance_rating", PERF_VALUES, "绩效等级");
                checkEnum(s, out, r, "potential_level", POT_VALUES, "潜力等级");
                checkNonNegativeInt(s, out, r, "level_tenure_months");
            }
            for (RawRowRecord r : est) {
                checkNonNegativeInt(s, out, r, "authorized_headcount");
                checkNonNegativeInt(s, out, r, "reported_headcount");
                checkNonNegativeInt(s, out, r, "min_successors");
                String flag = r.rawMap().get("is_key_position");
                if (flag != null && !flag.isBlank() && !(r.parsedMap().get("is_key_position") instanceof Boolean)) {
                    out.add(issue(s, "R03_TYPE_OR_ENUM_INVALID", "FORMAT", "ESTABLISHMENT", r,
                            "is_key_position", r.bizKey(), str(r.parsedMap().get("org_code")), flag,
                            null, null, "是否关键岗位须填写是或否，留空时使用岗位设置"));
                }
            }
            for (RawRowRecord r : succ) {
                checkEnum(s, out, r, "readiness", List.of("READY_NOW", "READY_1Y", "READY_2Y", "NOT_READY"), "上岗准备度");
            }
            for (RawRowRecord r : ctrl) checkNonNegativeInt(s, out, r, "control_headcount");
            for (RawRowRecord r : proj) {
                LocalDate start = checkDate(r, "start_date", s, out);
                LocalDate end = checkDate(r, "end_date", s, out);
                if (start != null && end != null && end.isBefore(start)) {
                    out.add(issue(s, "R03_TYPE_OR_ENUM_INVALID", "FORMAT", "PROJECT", r, "end_date", r.bizKey(),
                            null, end.toString(), null, null, "项目结束日期早于开始日期"));
                }
            }
        }

        // R04 跨表孤儿引用
        Set<String> empNos = new HashSet<>();
        for (RawRowRecord r : emp) {
            if (str(r.parsedMap().get("employee_no")) != null && !str(r.parsedMap().get("employee_no")).isBlank()) {
                empNos.add(str(r.parsedMap().get("employee_no")));
            }
        }
        Set<String> estPosCodes = new HashSet<>();
        for (RawRowRecord r : est) {
            if (str(r.parsedMap().get("position_code")) != null) {
                estPosCodes.add(str(r.parsedMap().get("position_code")));
            }
        }
        if (enabled(cfg, "R04_ORPHAN_REFERENCE")) {
            RuleSettings s = cfg.get("R04_ORPHAN_REFERENCE");
            for (RawRowRecord r : emp) {
                String oc = str(r.parsedMap().get("org_code"));
                String pc = str(r.parsedMap().get("position_code"));
                if (oc != null && !oc.isBlank() && !orgs.containsKey(oc)) {
                    out.add(issue(s, "R04_ORPHAN_REFERENCE", "REFERENCE", "EMPLOYEE", r, "org_code", r.bizKey(), oc, oc,
                            null, null, "部门编码在组织主数据中不存在：" + oc));
                }
                if (pc != null && !pc.isBlank() && !posMap.containsKey(pc)) {
                    out.add(issue(s, "R04_ORPHAN_REFERENCE", "REFERENCE", "EMPLOYEE", r, "position_code", r.bizKey(), oc, pc,
                            null, null, "岗位编码在岗位主数据中不存在：" + pc));
                }
            }
            for (RawRowRecord r : succ) {
                String pc = str(r.parsedMap().get("position_code"));
                String cand = str(r.parsedMap().get("candidate_employee_no"));
                if (cand != null && !cand.isBlank() && !empNos.contains(cand)) {
                    out.add(issue(s, "R04_ORPHAN_REFERENCE", "REFERENCE", "SUCCESSOR", r, "candidate_employee_no", r.bizKey(),
                            null, cand, null, null, "后备员工工号不在员工底表中：" + cand));
                }
                if (pc != null && !pc.isBlank() && !posMap.containsKey(pc) && !estPosCodes.contains(pc)) {
                    out.add(issue(s, "R04_ORPHAN_REFERENCE", "REFERENCE", "SUCCESSOR", r, "position_code", r.bizKey(),
                            null, pc, null, null, "后备岗位编码不存在：" + pc));
                }
            }
            for (RawRowRecord r : proj) {
                String empNo = str(r.parsedMap().get("employee_no"));
                if (empNo != null && !empNo.isBlank() && !empNos.contains(empNo)) {
                    out.add(issue(s, "R04_ORPHAN_REFERENCE", "REFERENCE", "PROJECT", r, "employee_no", r.bizKey(), null,
                            empNo, null, null, "项目所属员工工号不在员工底表中：" + empNo));
                }
            }
        }

        // R05 上报人数与底表不一致
        Map<String, Integer> empGroupCount = new HashMap<>();
        for (RawRowRecord r : emp) {
            String key = groupKey(str(r.parsedMap().get("org_code")), str(r.parsedMap().get("position_code")));
            if (key != null) {
                empGroupCount.merge(key, 1, Integer::sum);
            }
        }
        if (enabled(cfg, "R05_REPORTED_HEADCOUNT_MISMATCH")) {
            RuleSettings s = cfg.get("R05_REPORTED_HEADCOUNT_MISMATCH");
            for (RawRowRecord r : est) {
                String oc = str(r.parsedMap().get("org_code"));
                String pc = str(r.parsedMap().get("position_code"));
                String key = groupKey(oc, pc);
                Integer reported = intVal(r.parsedMap().get("reported_headcount"));
                if (key == null || reported == null) {
                    continue;
                }
                int actual = empGroupCount.getOrDefault(key, 0);
                if (actual != reported) {
                    out.add(issue(s, "R05_REPORTED_HEADCOUNT_MISMATCH", "HEADCOUNT", "ESTABLISHMENT", r,
                            "reported_headcount", key, oc, String.valueOf(reported), BigDecimal.valueOf(actual),
                            BigDecimal.valueOf(reported), "部门岗位 " + key + "：底表实际 " + actual + " 人 vs 上报在岗 " + reported + " 人"));
                }
            }
        }

        // R06 / R07 / R08 共享全量与部门口径，空部门的行仍计入总数，另由 R01 报错。
        Counts totals = new Counts();
        Map<String, Counts> byOrg = new TreeMap<>();
        for (RawRowRecord employee : emp) {
            totals.add(employee);
            String org = strOrBlank(employee.parsedMap().get("org_code"));
            if (!org.isBlank()) byOrg.computeIfAbsent(org, ignored -> new Counts()).add(employee);
        }
        if (!ctrl.isEmpty()) checkControls(totals, byOrg, ctrl, cfg, out);
        RuleSettings ratioRule = cfg.get("R07_RATIO_OUT_OF_RANGE");
        if (ratioRule.enabled()) {
            checkRatios(ratioRule, totals, null, out);
            byOrg.forEach((org, counts) -> checkRatios(ratioRule, counts, org, out));
        }

        // R09 关键岗位后备缺口
        if (enabled(cfg, "R09_KEY_POSITION_SUCCESSOR_GAP")) {
            RuleSettings s = cfg.get("R09_KEY_POSITION_SUCCESSOR_GAP");
            Map<String, RawRowRecord> keyEst = new LinkedHashMap<>();
            for (RawRowRecord r : est) {
                String pc = str(r.parsedMap().get("position_code"));
                if (pc == null || pc.isBlank()) continue;
                boolean key = r.parsedMap().get("is_key_position") instanceof Boolean b ? b
                        : (posMap.containsKey(pc) && posMap.get(pc).isKeyPosition());
                if (key) keyEst.putIfAbsent(pc, r);
            }
            for (Map.Entry<String, RawRowRecord> e : keyEst.entrySet()) {
                String pc = e.getKey();
                RawRowRecord estRow = e.getValue();
                Integer reportedMin = intVal(estRow.parsedMap().get("min_successors"));
                PositionInfo position = posMap.get(pc);
                int minSucc = reportedMin != null ? reportedMin
                        : position != null ? position.minSuccessors() : s.intParam("minSuccessorsPerKeyPosition", 2);
                int minReady = s.intParam("minReadyNowPerKeyPosition", 0);
                Set<String> incumbents = new HashSet<>();
                for (RawRowRecord r : emp) {
                    if (pc.equals(str(r.parsedMap().get("position_code")))) {
                        incumbents.add(str(r.parsedMap().get("employee_no")));
                    }
                }
                Set<String> nominees = new HashSet<>();
                Set<String> readyNowSet = new HashSet<>();
                for (RawRowRecord sr : succ) {
                    if (!pc.equals(str(sr.parsedMap().get("position_code")))) continue;
                    String cand = str(sr.parsedMap().get("candidate_employee_no"));
                    String rd = str(sr.parsedMap().get("readiness"));
                    if (cand == null || cand.isBlank() || !empNos.contains(cand) || incumbents.contains(cand)) continue;
                    if (rd == null || !VALID_READINESS.contains(rd)) continue;
                    nominees.add(cand);
                    if ("READY_NOW".equals(rd)) readyNowSet.add(cand);
                }
                if (nominees.size() < minSucc || readyNowSet.size() < minReady) {
                    out.add(issue(s, "R09_KEY_POSITION_SUCCESSOR_GAP", "SUCCESSOR", "ESTABLISHMENT", estRow,
                            "successors", pc, str(estRow.parsedMap().get("org_code")),
                            "后备" + nominees.size() + "人(即战" + readyNowSet.size() + "人)",
                            BigDecimal.valueOf(nominees.size()), BigDecimal.valueOf(minSucc),
                            "关键岗位 " + pc + " 后备 " + nominees.size() + " 人（要求 ≥" + minSucc
                                    + " 人），即战后备 " + readyNowSet.size() + " 人（要求 ≥" + minReady + " 人）"));
                }
            }
        }

        // R10 梯队结构断层/倒挂
        if (enabled(cfg, "R10_PIPELINE_STRUCTURE_GAP")) {
            RuleSettings s = cfg.get("R10_PIPELINE_STRUCTURE_GAP");
            double invRatio = s.doubleParam("inversionMaxRatio", 2.0);
            Map<String, Map<String, Integer>> countByFamilyLevel = new HashMap<>();
            Map<String, String> levelLabel = new HashMap<>();
            for (RawRowRecord r : emp) {
                String lv = str(r.parsedMap().get("job_level"));
                if (lv == null || lv.isBlank()) continue;
                String fam = str(r.parsedMap().get("job_family"));
                if (fam == null || fam.isBlank()) {
                    PositionInfo pi = posMap.get(str(r.parsedMap().get("position_code")));
                    fam = pi != null ? pi.jobFamily() : "未分类";
                }
                countByFamilyLevel.computeIfAbsent(fam, k -> new HashMap<>()).merge(lv, 1, Integer::sum);
                levelLabel.put(fam + "|" + lv, lv);
            }
            for (Map.Entry<String, Map<String, Integer>> famE : countByFamilyLevel.entrySet()) {
                String fam = famE.getKey();
                Map<String, Integer> counts = famE.getValue();
                List<String> ordered = counts.keySet().stream()
                        .sorted(Comparator.comparingInt((String lv) -> levelRank(fam, lv, ref.levels())).thenComparing(x -> x))
                        .toList();
                int emitted = 0;
                for (int i = 1; i < ordered.size() && emitted < 2; i++) {
                    String low = ordered.get(i - 1);
                    String high = ordered.get(i);
                    int cl = counts.getOrDefault(low, 0);
                    int ch = counts.getOrDefault(high, 0);
                    if (cl > 0 && ch >= 4 && ch > cl * invRatio) {
                        out.add(issue(s, "R10_PIPELINE_STRUCTURE_GAP", "PIPELINE", "EMPLOYEE", null, "job_level",
                                fam + ":" + high + "/" + low, null, "高职级" + high + "=" + ch + " vs 低一级" + low + "=" + cl,
                                BigDecimal.valueOf(ch), BigDecimal.valueOf(cl),
                                "序列 " + fam + " 职级结构倒挂：" + high + " 层 " + ch + " 人 > " + low + " 层 " + cl + " 人 × " + invRatio));
                        emitted++;
                    }
                }
            }
        }

        // R11 后备逻辑冲突线索
        if (enabled(cfg, "R11_LOGIC_CONFLICT")) {
            RuleSettings s = cfg.get("R11_LOGIC_CONFLICT");
            Map<String, RawRowRecord> empByNo = new HashMap<>();
            Set<String> employeesByPosition = new HashSet<>();
            for (RawRowRecord r : emp) {
                String employee = str(r.parsedMap().get("employee_no"));
                empByNo.put(employee, r);
                employeesByPosition.add(groupKey(employee, str(r.parsedMap().get("position_code"))));
            }
            int minTenure = s.intParam("minReadyNowTenureMonths", s.intParam("minLevelTenureMonthsForReadyNow", 12));
            int maxNom = s.intParam("maxConcurrentNominations", 3);
            Map<String, List<RawRowRecord>> byCand = new HashMap<>();
            for (RawRowRecord sr : succ) {
                String cand = str(sr.parsedMap().get("candidate_employee_no"));
                String pc = str(sr.parsedMap().get("position_code"));
                String rd = str(sr.parsedMap().get("readiness"));
                if (cand == null || cand.isBlank()) continue;
                byCand.computeIfAbsent(cand, k -> new ArrayList<>()).add(sr);
                // 本岗现任者检查
                if (pc != null && !pc.isBlank() && employeesByPosition.contains(groupKey(cand, pc))) {
                    out.add(issue(s, "R11_LOGIC_CONFLICT", "LOGIC", "SUCCESSOR", sr, "candidate_employee_no", sr.bizKey(),
                            null, cand, null, null, "后备候选人是该岗位现任者本人：" + cand));
                }
                Integer tenure = empByNo.get(cand) == null ? null : intVal(empByNo.get(cand).parsedMap().get("level_tenure_months"));
                if ("READY_NOW".equals(rd) && tenure != null && tenure < minTenure) {
                    out.add(issue(s, "R11_LOGIC_CONFLICT", "LOGIC", "SUCCESSOR", sr, "readiness", sr.bizKey(),
                            null, String.valueOf(tenure) + "月", BigDecimal.valueOf(tenure), BigDecimal.valueOf(minTenure),
                            "后备候选人标记即战 READY_NOW，但现职级任职月数 " + tenure + " 个月低于参考下限 " + minTenure + " 个月"));
                }
            }
            for (Map.Entry<String, List<RawRowRecord>> e : byCand.entrySet()) {
                long validCount = e.getValue().stream().filter(r -> {
                    String rd = str(r.parsedMap().get("readiness"));
                    return rd != null && VALID_READINESS.contains(rd);
                }).map(r -> str(r.parsedMap().get("position_code")))
                        .filter(pc -> pc != null && !pc.isBlank()).distinct().count();
                if (validCount > maxNom && !e.getValue().isEmpty()) {
                    out.add(issue(s, "R11_LOGIC_CONFLICT", "LOGIC", "SUCCESSOR", e.getValue().get(0),
                            "candidate_employee_no", e.getKey(), null, String.valueOf(validCount),
                            BigDecimal.valueOf(validCount), BigDecimal.valueOf(maxNom),
                            "同一员工被提名为 " + validCount + " 个岗位后备（超过参考上限 " + maxNom + " 个）"));
                }
            }
        }

        long blocker = out.stream().filter(i -> "BLOCKER".equals(i.severity())).count();
        long warning = out.stream().filter(i -> "WARNING".equals(i.severity())).count();
        long info = out.stream().filter(i -> "INFO".equals(i.severity())).count();
        Map<String, Long> summary = new LinkedHashMap<>();
        summary.put("blockerCount", blocker);
        summary.put("warningCount", warning);
        summary.put("infoCount", info);
        summary.put("totalIssues", (long) out.size());
        return new RuleEvalResult(List.copyOf(out), summary, computeDataHash(safeRows));
    }

    public Map<String, Integer> findOutOfScopeOrgRowIndices(List<RawRowRecord> employeeRows, Set<String> allowedOrgCodes) {
        Map<String, Integer> bad = new LinkedHashMap<>();
        Set<String> allowed = allowedOrgCodes == null ? Set.of() : allowedOrgCodes;
        for (RawRowRecord r : employeeRows) {
            String oc = str(r.parsedMap().get("org_code"));
            if (oc == null || oc.isBlank()) continue;
            if (!allowed.contains(oc)) {
                bad.putIfAbsent(oc, r.rowIndex());
            }
        }
        return bad;
    }

    public static String computeDataHash(List<RawRowRecord> rows) {
        try {
            List<RawRowRecord> sorted = new ArrayList<>(rows == null ? List.of() : rows);
            sorted.sort(Comparator.comparing(RawRowRecord::entityType).thenComparing(RawRowRecord::sheetName).thenComparingInt(RawRowRecord::rowIndex));
            StringBuilder sb = new StringBuilder();
            for (RawRowRecord r : sorted) {
                sb.append(r.entityType()).append('|').append(r.sheetName()).append('|').append(r.rowIndex()).append('=');
                TreeMap<String, String> tm = new TreeMap<>(r.rawMap());
                for (Map.Entry<String, String> e : tm.entrySet()) {
                    sb.append(e.getKey()).append(':').append(e.getValue() == null ? "" : e.getValue()).append(';');
                }
                sb.append('\n');
            }
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(md.digest(sb.toString().getBytes(StandardCharsets.UTF_8)));
        } catch (Exception ex) {
            return "";
        }
    }

    private static int levelRank(String fam, String lv, List<LevelInfo> levels) {
        for (LevelInfo l : levels) {
            if (l.levelCode().equals(lv) && (l.jobFamily().equals(fam) || "*".equals(l.jobFamily()))) {
                return l.levelRank();
            }
        }
        if (lv.matches("^[A-Za-z]+(\\d+)$")) {
            try {
                return Integer.parseInt(lv.replaceAll("\\D+", ""));
            } catch (Exception ignored) {
                // fall through
            }
        }
        if (lv.matches("^[A-Za-z]+$")) {
            return switch (lv.toUpperCase()) {
                case "A" -> 1;
                case "SA" -> 2;
                case "VP" -> 3;
                case "SVP" -> 4;
                case "D" -> 5;
                case "ED" -> 6;
                case "MD" -> 7;
                default -> lv.charAt(0);
            };
        }
        return 100;
    }

    private static void checkRequired(List<RawRowRecord> rows, List<String> fields, RuleSettings rule,
                                      List<IssueDraft> out) {
        for (RawRowRecord r : rows) {
            for (String field : fields) {
                String raw = r.rawMap().get(field);
                // 有原值但解析失败归入 R03，不能同时说它缺失。
                if ((raw == null || raw.isBlank()) && strOrBlank(r.parsedMap().get(field)).isBlank()) {
                    out.add(issue(rule, "R01_REQUIRED_MISSING", "MISSING", r.entityType(), r, field, r.bizKey(),
                            str(r.parsedMap().get("org_code")), raw, null, null, "必填字段缺失：" + fieldLabel(field)));
                }
            }
        }
    }

    private static String strOrBlank(Object value) {
        return value == null ? "" : value.toString().strip();
    }

    private static LocalDate checkDate(RawRowRecord r, String field, RuleSettings rule, List<IssueDraft> out) {
        String date = strOrBlank(r.parsedMap().get(field));
        try {
            return ProjectFields.date(r.parsedMap(), field, "start_date".equals(field) ? "startDate" : "endDate");
        } catch (java.time.format.DateTimeParseException ex) {
            out.add(issue(rule, "R03_TYPE_OR_ENUM_INVALID", "FORMAT", r.entityType(), r, field,
                    r.bizKey(), null, date, null, null, fieldLabel(field) + "须为有效日期 YYYY-MM-DD"));
            return null;
        }
    }

    private static final class Counts {
        int rows;
        int valid;
        int high;
        int perfValid;
        int aboveA;
        int low;
        int levelValid;
        final Map<String, Integer> levels = new TreeMap<>();

        void add(RawRowRecord row) {
            rows++;
            String pot = strOrBlank(row.parsedMap().get("potential_level"));
            if (POT_VALUES.contains(pot)) valid++;
            if ("HIGH".equals(pot)) high++;
            String perf = strOrBlank(row.parsedMap().get("performance_rating"));
            if (PERF_VALUES.contains(perf)) perfValid++;
            if ("S".equals(perf) || "A".equals(perf)) aboveA++;
            if ("C".equals(perf) || "D".equals(perf)) low++;
            String level = strOrBlank(row.parsedMap().get("job_level"));
            if (!level.isBlank()) {
                levelValid++;
                levels.merge(level, 1, Integer::sum);
            }
        }
    }

    private static void checkRatios(RuleSettings rule, Counts c, String org, List<IssueDraft> out) {
        checkRatio(rule, org, "potential_level", "HIGH_POTENTIAL", "高潜", c.high, c.valid,
                rule.doubleParam("highPotentialMinPct", 0), rule.doubleParam("highPotentialMaxPct", 20), out);
        checkRatio(rule, org, "performance_rating", "PERF_ABOVE_A", "S+A 高绩效", c.aboveA, c.perfValid,
                rule.doubleParam("perfAboveAMinPct", 0), rule.doubleParam("perfAboveAMaxPct", 30), out);
        checkRatio(rule, org, "performance_rating", "PERF_LOW", "C+D 低绩效", c.low, c.perfValid,
                0, rule.doubleParam("lowPerfMaxPct", 100), out);
        double max = rule.doubleParam("levelMaxPct", 100);
        if (max < 100) {
            c.levels.forEach((level, count) -> checkRatio(rule, org, "job_level", "LEVEL:" + level,
                    "职级 " + level, count, c.levelValid, 0, max, out));
        }
    }

    private static void checkRatio(RuleSettings rule, String org, String field, String key, String label,
                                   int count, int total, double min, double max, List<IssueDraft> out) {
        if (total == 0) return;
        BigDecimal numerator = BigDecimal.valueOf(count * 100L);
        BigDecimal denominator = BigDecimal.valueOf(total);
        boolean below = numerator.compareTo(BigDecimal.valueOf(min).multiply(denominator)) < 0;
        if (!below && numerator.compareTo(BigDecimal.valueOf(max).multiply(denominator)) <= 0) return;
        String scope = org == null ? "全批次" : "部门 " + org;
        String value = pctText(count * 100.0 / total, count, total);
        out.add(issue(rule, "R07_RATIO_OUT_OF_RANGE", "RATIO", null, null, field, key, org, value,
                numerator.divide(denominator, 1, RoundingMode.HALF_UP), BigDecimal.valueOf(below ? min : max),
                scope + " " + label + "占比 " + value + " 超出参考区间 [" + min + "%, " + max + "%]"));
    }

    private static void checkControls(Counts totals, Map<String, Counts> byOrg, List<RawRowRecord> controls,
                                      Map<String, RuleSettings> cfg, List<IssueDraft> out) {
        String headRule = "R06_TOTAL_HEADCOUNT_MISMATCH";
        String rateRule = "R08_RATIO_SUM_OR_SELF_REPORT_MISMATCH";
        RuleSettings r6 = cfg.get(headRule);
        RuleSettings r8 = cfg.get(rateRule);
        BigDecimal sum = BigDecimal.ZERO;
        RawRowRecord firstShare = null;
        boolean invalidShare = false;
        for (var row : controls) {
            String org = strOrBlank(row.parsedMap().get("org_code"));
            boolean all = org.isBlank() || "ALL".equalsIgnoreCase(org);
            String key = all ? "ALL" : org;
            Counts c = all ? totals : byOrg.getOrDefault(org, new Counts());
            Integer reported = intVal(row.parsedMap().get("control_headcount"));
            if (r6 != null && r6.enabled() && reported != null && reported >= 0
                    && Math.abs(c.rows - reported) > r6.intParam("toleranceRows", 0)) {
                out.add(issue(r6, headRule, "HEADCOUNT", "CONTROL_SUM", row, "control_headcount", key,
                        all ? null : org, reported.toString(), BigDecimal.valueOf(c.rows), BigDecimal.valueOf(reported),
                        key + " 底表 " + c.rows + " 人，上报 " + reported + " 人"));
            }
            if (r8 == null || !r8.enabled()) continue;
            for (String field : List.of("reported_high_potential_pct", "reported_share_pct")) {
                String raw = strOrBlank(row.rawMap().get(field));
                if (raw.isEmpty()) continue;
                boolean share = field.equals("reported_share_pct");
                String number = raw.replaceFirst("[%％]$", "").strip();
                if (!number.matches("[0-9]{1,3}([.][0-9]+)?") || new BigDecimal(number).compareTo(BigDecimal.valueOf(100)) > 0) {
                    if (share) invalidShare = true;
                    out.add(issue(r8, rateRule, "RATIO", "CONTROL_SUM", row, field, key, all ? null : org,
                            raw, null, null, "上报百分比必须在 0 至 100 之间"));
                    continue;
                }
                BigDecimal pct = new BigDecimal(number);
                if (share) {
                    if (firstShare == null) firstShare = row;
                    sum = sum.add(pct);
                    continue;
                }
                // 先交叉相乘比较，避免先舍入导致临界值误报。
                BigDecimal denominator = BigDecimal.valueOf(c.valid);
                BigDecimal numerator = BigDecimal.valueOf(c.high * 100L);
                BigDecimal tolerance = BigDecimal.valueOf(r8.doubleParam("ratioTolerancePct", r8.doubleParam("tolerancePct", 0.1)));
                if (c.valid == 0 || pct.multiply(denominator).subtract(numerator).abs()
                        .compareTo(tolerance.multiply(denominator)) > 0) {
                    BigDecimal actual = c.valid == 0 ? null : numerator.divide(denominator, 1, RoundingMode.HALF_UP);
                    out.add(issue(r8, rateRule, "RATIO", "CONTROL_SUM", row, field, key, all ? null : org,
                            raw, actual, pct, key + " 上报高潜占比 " + pct + "%，"
                                    + (actual == null ? "无有效潜力记录，无法核对" : "底表 " + actual + "%（" + c.high + "/" + c.valid + "）")));
                }
            }
        }
        if (firstShare != null && !invalidShare) {
            BigDecimal target = BigDecimal.valueOf(r8.doubleParam("expectedSumPct", 100));
            if (sum.subtract(target).abs().compareTo(BigDecimal.valueOf(r8.doubleParam("sumTolerancePct", 0.1))) > 0) {
                out.add(issue(r8, rateRule, "RATIO", "CONTROL_SUM", firstShare, "reported_share_pct", "SUM",
                        null, sum + "%", sum, target, "上报结构占比合计 " + sum + "%，应为 " + target + "%"));
            }
        }
    }

    // Project sheets have no authoritative department. Only the same revision's
    // roster may attribute a project to a single department. Fail closed otherwise.
    private static List<RawRowRecord> projectScope(List<RawRowRecord> projects, List<RawRowRecord> roster) {
        if (projects.isEmpty()) return projects;
        Map<String, String> orgByNo = new HashMap<>();
        for (var row : roster) {
            String no = RawRowRecord.identity("EMPLOYEE", row.parsedMap());
            if (no != null) orgByNo.merge(no, strOrBlank(row.parsedMap().get("org_code")),
                    (a, b) -> a.equals(b) ? a : "");
        }
        return projects.stream().map(row -> {
            var fields = new LinkedHashMap<>(row.parsedMap());
            String org = orgByNo.get(RawRowRecord.identity("EMPLOYEE", fields));
            fields.remove("org_code");
            if (org != null && !org.isBlank()) fields.put("org_code", org);
            return new RawRowRecord(row.entityType(), row.sheetName(), row.rowIndex(), row.bizKey(), row.rawMap(), fields);
        }).toList();
    }

    private static void checkDuplicates(List<RawRowRecord> rows, String field, String label,
                                        RuleSettings settings, List<IssueDraft> out) {
        Map<String, List<RawRowRecord>> groups = new LinkedHashMap<>();
        for (RawRowRecord row : rows) {
            String key = RawRowRecord.identity(row.entityType(), row.parsedMap());
            if (key != null) groups.computeIfAbsent(key, ignored -> new ArrayList<>()).add(row);
        }
        groups.forEach((key, group) -> {
            if (group.size() < 2) return;
            String indices = group.stream().limit(10).map(r -> String.valueOf(r.rowIndex()))
                    .collect(java.util.stream.Collectors.joining("、"));
            String detail = label + "重复出现 " + group.size() + " 次（第 " + indices
                    + (group.size() > 10 ? " 等行）" : " 行）");
            for (RawRowRecord row : group) {
                out.add(issue(settings, "R02_DUPLICATE_KEY", "FORMAT", row.entityType(), row,
                        field, key, str(row.parsedMap().get("org_code")), key, null,
                        BigDecimal.valueOf(group.size()), detail));
            }
        });
    }

    private static void checkEnum(RuleSettings s, List<IssueDraft> out, RawRowRecord r, String field, List<String> valid, String label) {
        Object v = r.parsedMap().get(field);
        if (v == null || String.valueOf(v).isBlank()) return;
        if (!valid.contains(String.valueOf(v))) {
            out.add(issue(s, "R03_TYPE_OR_ENUM_INVALID", "FORMAT", r.entityType(), r, field, r.bizKey(),
                    str(r.parsedMap().get("org_code")), r.rawMap().get(field), null, null,
                    label + "取值非法：\"" + r.rawMap().get(field) + "\"（允许 " + String.join("/", valid) + "）"));
        }
    }

    private static void checkNonNegativeInt(RuleSettings s, List<IssueDraft> out, RawRowRecord r, String field) {
        String raw = r.rawMap().get(field);
        if (raw == null || raw.isBlank()) return;
        Object v = r.parsedMap().get(field);
        if (!(v instanceof Integer iv) || iv < 0) {
            out.add(issue(s, "R03_TYPE_OR_ENUM_INVALID", "FORMAT", r.entityType(), r, field, r.bizKey(),
                    str(r.parsedMap().get("org_code")), raw, null, null, "数值字段须为 ≥0 的整数：" + fieldLabel(field) + "=\"" + raw + "\""));
        }
    }

    private static IssueDraft issue(RuleSettings s, String code, String category, String entityType, RawRowRecord r,
                                    String fieldName, String bizKey, String orgCode, String rawVal,
                                    BigDecimal metric, BigDecimal compare, String detail) {
        String rowSheet = r != null ? r.sheetName() : null;
        Integer rowIdx = r != null ? r.rowIndex() : null;
        String rawText = rawVal != null ? rawVal : (r != null && fieldName != null ? r.rawMap().get(fieldName) : null);
        String sev = s != null ? s.severity() : "WARNING";
        return new IssueDraft(code, sev, category, entityType, rowSheet, rowIdx, bizKey, orgCode,
                fieldName, rawText, compare != null ? "阈值/要求=" + compare : null, metric, compare, detail);
    }

    private static List<RawRowRecord> byEntity(List<RawRowRecord> rows, String type) {
        return rows.stream().filter(r -> type.equals(r.entityType())).toList();
    }

    private static boolean enabled(Map<String, RuleSettings> cfg, String code) {
        return !cfg.containsKey(code) || cfg.get(code).enabled();
    }

    private static String groupKey(String org, String pos) {
        if (org == null || org.isBlank() || pos == null || pos.isBlank()) return null;
        return org + "|" + pos;
    }

    private static Integer intVal(Object v) {
        if (v instanceof Integer i) return i;
        if (v instanceof Number n) return n.intValue();
        return null;
    }

    private static String str(Object v) {
        return v == null ? null : String.valueOf(v);
    }

    private static String pctText(double pct, long num, long den) {
        return BigDecimal.valueOf(pct).setScale(1, RoundingMode.HALF_UP) + "%（" + num + "/" + den + "）";
    }

    private static String fieldLabel(String f) {
        return switch (f) {
            case "employee_no" -> "工号";
            case "project_code" -> "项目编码";
            case "project_name" -> "项目名称";
            case "role_in_project" -> "承担角色";
            case "candidate_employee_no" -> "后备员工工号";
            case "readiness" -> "上岗准备度";
            case "start_date" -> "开始日期";
            case "end_date" -> "结束日期";
            case "authorized_headcount" -> "核定编制人数";
            case "reported_headcount" -> "上报在岗人数";
            case "org_code" -> "部门编码";
            case "position_code" -> "岗位编码";
            case "job_level" -> "职级";
            case "performance_rating" -> "绩效等级";
            case "potential_level" -> "潜力等级";
            default -> f;
        };
    }

    private record OrgOrPos(long id, String name) {
    }
}
