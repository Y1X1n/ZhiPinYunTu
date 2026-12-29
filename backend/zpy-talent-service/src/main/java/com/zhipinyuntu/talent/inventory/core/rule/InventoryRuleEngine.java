package com.zhipinyuntu.talent.inventory.core.rule;

import com.zhipinyuntu.talent.inventory.core.model.InventoryRefData;
import com.zhipinyuntu.talent.inventory.core.model.IssueDraft;
import com.zhipinyuntu.talent.inventory.core.model.LevelInfo;
import com.zhipinyuntu.talent.inventory.core.model.PositionInfo;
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
        Map<String, RuleSettings> cfg = settings == null || settings.isEmpty() ? RuleSettings.defaults() : settings;
        List<RawRowRecord> emp = byEntity(safeRows, "EMPLOYEE");
        List<RawRowRecord> est = byEntity(safeRows, "ESTABLISHMENT");
        List<RawRowRecord> succ = byEntity(safeRows, "SUCCESSOR");
        List<RawRowRecord> proj = byEntity(safeRows, "PROJECT");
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
            if (emp.isEmpty()) {
                out.add(issue(s, "R01_REQUIRED_MISSING", "MISSING", "EMPLOYEE", null, "EMPLOYEE", null,
                        null, "员工底表", null, null, "员工底表无有效数据行"));
            }
            if (est.isEmpty()) {
                out.add(issue(s, "R01_REQUIRED_MISSING", "MISSING", "ESTABLISHMENT", null, "ESTABLISHMENT", null,
                        null, "ESTABLISHMENT", null, null, "缺少岗位编制与人数上报表数据"));
            }
            for (RawRowRecord r : emp) {
                for (String f : fields) {
                    Object v = r.parsedMap().get(f);
                    if (v == null || String.valueOf(v).isBlank()) {
                        out.add(issue(s, "R01_REQUIRED_MISSING", "MISSING", "EMPLOYEE", r, f, r.bizKey(),
                                str(r.parsedMap().get("org_code")), r.rawMap().get(f), null, null,
                                "必填字段缺失：" + fieldLabel(f)));
                    }
                }
            }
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
            }
            for (RawRowRecord r : proj) {
                String sd = str(r.parsedMap().get("start_date"));
                String ed = str(r.parsedMap().get("end_date"));
                if (sd != null && ed != null && sd.matches("\\d{4}-\\d{2}-\\d{2}") && ed.matches("\\d{4}-\\d{2}-\\d{2}")) {
                    try {
                        if (LocalDate.parse(sd).isAfter(LocalDate.parse(ed))) {
                            out.add(issue(s, "R03_TYPE_OR_ENUM_INVALID", "FORMAT", "PROJECT", r, "end_date", r.bizKey(),
                                    null, ed, null, null, "项目结束日期早于开始日期（" + sd + " > " + ed + "）"));
                        }
                    } catch (Exception ignored) {
                        // 日期格式无效忽略，由其它规则提示
                    }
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

        // R06 总人数不一致
        if (enabled(cfg, "R06_TOTAL_HEADCOUNT_MISMATCH") && !ctrl.isEmpty()) {
            RuleSettings s = cfg.get("R06_TOTAL_HEADCOUNT_MISMATCH");
            long controlSum = 0;
            boolean any = false;
            for (RawRowRecord r : ctrl) {
                Integer h = intVal(r.parsedMap().get("control_headcount"));
                if (h != null) {
                    controlSum += h;
                    any = true;
                }
            }
            if (any && controlSum != emp.size()) {
                out.add(issue(s, "R06_TOTAL_HEADCOUNT_MISMATCH", "HEADCOUNT", "CONTROL_SUM", ctrl.get(0),
                        "control_headcount", "ALL", null, String.valueOf(controlSum), BigDecimal.valueOf(emp.size()),
                        BigDecimal.valueOf(controlSum), "底表总人数 " + emp.size() + " 与汇总控制自报人数 " + controlSum + " 不一致"));
            }
        }

        // R07 单项比例越界
        if (enabled(cfg, "R07_RATIO_OUT_OF_RANGE")) {
            RuleSettings s = cfg.get("R07_RATIO_OUT_OF_RANGE");
            int potDenom = 0, high = 0, perfDenom = 0, aboveA = 0;
            for (RawRowRecord r : emp) {
                String pot = str(r.parsedMap().get("potential_level"));
                if (pot != null && POT_VALUES.contains(pot)) {
                    potDenom++;
                    if ("HIGH".equals(pot)) high++;
                }
                String perf = str(r.parsedMap().get("performance_rating"));
                if (perf != null && PERF_VALUES.contains(perf)) {
                    perfDenom++;
                    if ("S".equals(perf) || "A".equals(perf)) aboveA++;
                }
            }
            if (potDenom > 0) {
                double maxP = s.doubleParam("highPotentialMaxPct", 20.0);
                double minP = s.doubleParam("highPotentialMinPct", 0.0);
                double pct = high * 100.0 / potDenom;
                if (pct > maxP + 1e-6 || (minP > 0 && pct < minP - 1e-6)) {
                    out.add(issue(s, "R07_RATIO_OUT_OF_RANGE", "RATIO", null, null, "potential_level", "HIGH_POTENTIAL",
                            null, pctText(pct, high, potDenom), BigDecimal.valueOf(pct).setScale(1, RoundingMode.HALF_UP),
                            BigDecimal.valueOf(maxP), "高潜占比 " + pctText(pct, high, potDenom) + " 超出参考区间 ["
                            + (minP > 0 ? minP : 0) + "%, " + maxP + "%]"));
                }
            }
            if (perfDenom > 0) {
                double maxP = s.doubleParam("perfAboveAMaxPct", 30.0);
                double pct = aboveA * 100.0 / perfDenom;
                if (pct > maxP + 1e-6) {
                    out.add(issue(s, "R07_RATIO_OUT_OF_RANGE", "RATIO", null, null, "performance_rating", "PERF_ABOVE_A",
                            null, pctText(pct, aboveA, perfDenom), BigDecimal.valueOf(pct).setScale(1, RoundingMode.HALF_UP),
                            BigDecimal.valueOf(maxP), "S+A 高绩效占比 " + pctText(pct, aboveA, perfDenom) + " 超出参考上限 " + maxP + "%"));
                }
            }
        }

        // R08 比例加总异常
        if (enabled(cfg, "R08_RATIO_SUM_OR_SELF_REPORT_MISMATCH") && !ctrl.isEmpty()) {
            RuleSettings s = cfg.get("R08_RATIO_SUM_OR_SELF_REPORT_MISMATCH");
            List<BigDecimal> vals = new ArrayList<>();
            for (RawRowRecord r : ctrl) {
                String raw = r.rawMap().get("reported_high_potential_pct");
                if (raw != null && !raw.isBlank()) {
                    try {
                        vals.add(new BigDecimal(raw.replace("%", "").trim()));
                    } catch (NumberFormatException ignored) {
                        // 非数值跳过
                    }
                }
            }
            if (vals.size() >= 2) {
                BigDecimal sum = vals.stream().reduce(BigDecimal.ZERO, BigDecimal::add);
                double tol = s.doubleParam("ratioTolerancePct", 0.5);
                if (sum.subtract(BigDecimal.valueOf(100)).abs().doubleValue() > tol) {
                    out.add(issue(s, "R08_RATIO_SUM_OR_SELF_REPORT_MISMATCH", "RATIO", "CONTROL_SUM", ctrl.get(0),
                            "reported_high_potential_pct", "SUM", null, sum + "%", sum, BigDecimal.valueOf(100),
                            "上报比例加总为 " + sum + "%，与 100% 偏差超过容差 " + tol + "%"));
                }
            }
        }

        // R09 关键岗位后备缺口
        Map<String, String> readinessByNominee = new LinkedHashMap<>();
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
                int minSucc = intVal(estRow.parsedMap().get("min_successors")) != null
                        ? intVal(estRow.parsedMap().get("min_successors")) : s.intParam("minSuccessorsPerKeyPosition", 2);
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
                    if (cand == null || cand.isBlank() || incumbents.contains(cand)) continue;
                    if (rd == null || !VALID_READINESS.contains(rd)) continue;
                    nominees.add(cand);
                    if ("READY_NOW".equals(rd)) readyNowSet.add(cand);
                }
                readinessByNominee.put(pc, nominees.size() + "/" + readyNowSet.size());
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
            for (RawRowRecord r : emp) empByNo.put(str(r.parsedMap().get("employee_no")), r);
            int minTenure = s.intParam("minReadyNowTenureMonths", 12);
            int maxNom = s.intParam("maxConcurrentNominations", 3);
            Map<String, List<RawRowRecord>> byCand = new HashMap<>();
            for (RawRowRecord sr : succ) {
                String cand = str(sr.parsedMap().get("candidate_employee_no"));
                String pc = str(sr.parsedMap().get("position_code"));
                String rd = str(sr.parsedMap().get("readiness"));
                if (cand == null || cand.isBlank()) continue;
                byCand.computeIfAbsent(cand, k -> new ArrayList<>()).add(sr);
                // 本岗现任者检查
                boolean selfNom = false;
                for (RawRowRecord er : emp) {
                    if (cand.equals(str(er.parsedMap().get("employee_no"))) && pc != null && pc.equals(str(er.parsedMap().get("position_code")))) {
                        selfNom = true;
                        break;
                    }
                }
                if (selfNom) {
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
                long validCount = e.getValue().stream().map(r -> str(r.parsedMap().get("readiness")))
                        .filter(rd -> rd != null && VALID_READINESS.contains(rd)).count();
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
            out.add(issue(s, "R03_TYPE_OR_ENUM_INVALID", "FORMAT", "EMPLOYEE", r, field, r.bizKey(),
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
