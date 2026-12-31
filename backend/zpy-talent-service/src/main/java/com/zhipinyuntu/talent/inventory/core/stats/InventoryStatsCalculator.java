package com.zhipinyuntu.talent.inventory.core.stats;

import com.zhipinyuntu.talent.inventory.core.model.InventoryRefData;
import com.zhipinyuntu.talent.inventory.core.model.LevelInfo;
import com.zhipinyuntu.talent.inventory.core.model.PositionInfo;
import com.zhipinyuntu.talent.inventory.core.model.RawRowRecord;
import com.zhipinyuntu.talent.inventory.core.rule.InventoryRuleEngine;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

@Component
public class InventoryStatsCalculator {

    private static final List<String> PERFS = List.of("S", "A", "B", "C", "D");
    private static final Map<String, String> PERF_LABELS = Map.of("S", "S（卓越）", "A", "A（优秀）", "B", "B（良好）", "C", "C（待改进）", "D", "D（不合格）");
    private static final List<String> POTS = List.of("HIGH", "MEDIUM", "LOW");
    private static final Map<String, String> POT_LABELS = Map.of("HIGH", "高潜力", "MEDIUM", "中潜力", "LOW", "低潜力");
    private static final List<String> BANDS = List.of("HIGH", "MID", "LOW");
    private static final Map<String, String> BAND_LABELS = Map.of("HIGH", "高绩效", "MID", "中绩效", "LOW", "低绩效");

    public Map<String, Object> computeStats(String mode, List<RawRowRecord> allRows,
                                            List<Map<String, Object>> calibrations, InventoryRefData ref) {
        String m = mode == null || mode.isBlank() ? "RAW" : mode;
        List<RawRowRecord> safe = allRows == null ? List.of() : allRows;
        List<RawRowRecord> empBase = safe.stream().filter(r -> "EMPLOYEE".equals(r.entityType())).toList();

        Map<String, Map<String, Object>> calByEmp = new HashMap<>();
        if ("CALIBRATION_DRAFT".equals(m) && calibrations != null) {
            for (Map<String, Object> c : calibrations) {
                Object k = c.get("employeeRowKey") != null ? c.get("employeeRowKey") : c.get("employee_row_key");
                if (k != null) calByEmp.put(String.valueOf(k), c);
            }
        }

        // 预览只取当前 revision 按暂存顺序出现的首条非空工号，不改变原始行或快照哈希。
        boolean dedup = "DEDUP_PREVIEW".equals(m);
        Set<String> seen = new java.util.HashSet<>();
        int missingIds = 0;
        int duplicateRows = 0;
        List<EffRow> effRows = new ArrayList<>();
        for (RawRowRecord r : empBase) {
            String empNo = str(r.parsedMap().get("employee_no"));
            if (empNo == null || empNo.isBlank()) {
                missingIds++;
                if (dedup) continue;
            } else if (!seen.add(empNo)) {
                duplicateRows++;
                if (dedup) continue;
            }
            String perf = str(r.parsedMap().get("performance_rating"));
            String pot = str(r.parsedMap().get("potential_level"));
            Map<String, Object> cal = empNo == null ? null : calByEmp.get(empNo);
            if (cal != null) {
                if (str(cal.get("proposedPerf")) != null && !str(cal.get("proposedPerf")).isBlank()) {
                    perf = str(cal.get("proposedPerf"));
                } else if (str(cal.get("proposed_perf")) != null && !str(cal.get("proposed_perf")).isBlank()) {
                    perf = str(cal.get("proposed_perf"));
                }
                if (str(cal.get("proposedPotential")) != null && !str(cal.get("proposedPotential")).isBlank()) {
                    pot = str(cal.get("proposedPotential"));
                } else if (str(cal.get("proposed_potential")) != null && !str(cal.get("proposed_potential")).isBlank()) {
                    pot = str(cal.get("proposed_potential"));
                }
            }
            effRows.add(new EffRow(r, empNo, perf, pot));
        }

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("mode", m);
        result.put("headcount", effRows.size());
        result.put("distinctEmployeeCount", seen.size());
        result.put("rawRowCount", empBase.size());
        result.put("missingEmployeeNoCount", missingIds);
        result.put("duplicateRowCount", duplicateRows);

        int perfDenom = (int) effRows.stream().filter(e -> e.perf != null && PERFS.contains(e.perf)).count();
        result.put("validPerfDenominator", perfDenom);
        result.put("perfDist", distList(effRows.stream().map(e -> e.perf).toList(), PERFS, PERF_LABELS, perfDenom));
        int potDenom = (int) effRows.stream().filter(e -> e.pot != null && POTS.contains(e.pot)).count();
        result.put("potentialDist", distList(effRows.stream().map(e -> e.pot).toList(), POTS, POT_LABELS, potDenom));

        // 分子、分母、抽屉明细来自同一组可定位且绩效和潜力有效的记录。
        List<EffRow> eligible = effRows.stream()
                .filter(e -> e.empNo != null && !e.empNo.isBlank())
                .filter(e -> perfBand(e.perf) != null && potBand(e.pot) != null).toList();
        int pairDenom = eligible.size();
        result.put("nineBoxDenominator", pairDenom);
        result.put("nineBoxExcludedCount", effRows.size() - pairDenom);
        List<Map<String, Object>> cells = new ArrayList<>();
        for (String pb : BANDS) {
            for (String potB : List.of("LOW", "MEDIUM", "HIGH")) {
                List<String> nos = eligible.stream()
                        .filter(e -> pb.equals(perfBand(e.perf)) && potB.equals(potBand(e.pot)))
                        .map(e -> e.empNo).toList();
                Map<String, Object> c = new LinkedHashMap<>();
                c.put("perfBand", pb);
                c.put("potentialBand", potB);
                c.put("perfLabel", BAND_LABELS.get(pb));
                c.put("potentialLabel", POT_LABELS.get(potB));
                c.put("count", nos.size());
                c.put("numerator", nos.size());
                c.put("denominator", pairDenom);
                c.put("pct", pct(nos.size(), pairDenom));
                c.put("employeeNos", nos);
                cells.add(c);
            }
        }
        Map<String, Object> nineBox = new LinkedHashMap<>();
        nineBox.put("cells", cells);
        result.put("nineBox", nineBox);

        int moved = 0;
        if ("CALIBRATION_DRAFT".equals(m)) {
            Map<String, RawRowRecord> baseMap = new HashMap<>();
            for (RawRowRecord r : empBase) baseMap.put(str(r.parsedMap().get("employee_no")), r);
            for (EffRow e : effRows) {
                RawRowRecord b = baseMap.get(e.empNo);
                if (b == null) continue;
                String bPerf = str(b.parsedMap().get("performance_rating"));
                String bPot = str(b.parsedMap().get("potential_level"));
                if (!java.util.Objects.equals(perfBand(e.perf), perfBand(bPerf))
                        || !java.util.Objects.equals(potBand(e.pot), potBand(bPot))) {
                    moved++;
                }
            }
        }
        result.put("movedCount", moved);
        result.put("levelPyramid", buildPyramid(effRows, ref));
        // 正式评价快照只含个人评价，不含“被提名岗位→后备人”关系。缺少关系不能推断成零后备。
        result.put("succession", "OFFICIAL".equals(m)
                ? Map.of("available", false, "rows", List.of(), "reason", "NO_NOMINATION_SNAPSHOT")
                : buildSuccession(safe, effRows, ref));
        result.put("dataHash", InventoryRuleEngine.computeDataHash(safe));
        String scope = switch (m) {
            case "CALIBRATION_DRAFT" -> "校准草案预览（未生效）";
            case "DEDUP_PREVIEW" -> "按工号去重预览（保留首行，排除空工号）";
            case "OFFICIAL" -> "正式生效评价快照";
            default -> "员工底表原始行口径";
        };
        result.put("scopeDescription", scope + "，共 " + effRows.size() + " 行，九宫格有效 " + pairDenom + " 行");
        return result;
    }

    private List<Map<String, Object>> distList(List<String> values, List<String> keys, Map<String, String> labels, int denom) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (String k : keys) {
            int count = (int) values.stream().filter(v -> k.equals(v)).count();
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("key", k);
            row.put("label", labels.getOrDefault(k, k));
            row.put("count", count);
            row.put("numerator", count);
            row.put("denominator", denom);
            row.put("pct", pct(count, denom));
            out.add(row);
        }
        return out;
    }

    private List<Map<String, Object>> buildPyramid(List<EffRow> effRows, InventoryRefData ref) {
        Map<String, List<EffRow>> byFam = new LinkedHashMap<>();
        for (EffRow e : effRows) {
            String fam = str(e.row.parsedMap().get("job_family"));
            if (fam == null || fam.isBlank()) {
                PositionInfo pi = ref.positionByCode().get(str(e.row.parsedMap().get("position_code")));
                fam = pi != null ? pi.jobFamily() : "其他";
            }
            byFam.computeIfAbsent(fam, k -> new ArrayList<>()).add(e);
        }
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map.Entry<String, List<EffRow>> en : byFam.entrySet()) {
            String fam = en.getKey();
            List<EffRow> list = en.getValue();
            int denom = list.size();
            Map<String, Integer> counts = new LinkedHashMap<>();
            for (EffRow e : list) {
                String lv = str(e.row.parsedMap().get("job_level"));
                if (lv != null && !lv.isBlank()) counts.merge(lv, 1, Integer::sum);
            }
            List<Map.Entry<String, Integer>> sorted = counts.entrySet().stream()
                    .sorted(Comparator.comparingInt((Map.Entry<String, Integer> x) -> rankOf(fam, x.getKey(), ref.levels())).thenComparing(Map.Entry::getKey))
                    .toList();
            List<Map<String, Object>> levels = new ArrayList<>();
            for (Map.Entry<String, Integer> lv : sorted) {
                Map<String, Object> l = new LinkedHashMap<>();
                l.put("levelCode", lv.getKey());
                l.put("levelName", levelName(fam, lv.getKey(), ref.levels()));
                l.put("levelRank", rankOf(fam, lv.getKey(), ref.levels()));
                l.put("count", lv.getValue());
                l.put("pct", pct(lv.getValue(), denom));
                levels.add(l);
            }
            Map<String, Object> group = new LinkedHashMap<>();
            group.put("jobFamily", fam);
            group.put("totalCount", denom);
            group.put("levels", levels);
            out.add(group);
        }
        return out;
    }

    private Map<String, Object> buildSuccession(List<RawRowRecord> allRows, List<EffRow> effRows, InventoryRefData ref) {
        List<RawRowRecord> est = allRows.stream().filter(r -> "ESTABLISHMENT".equals(r.entityType())).toList();
        List<RawRowRecord> succ = allRows.stream().filter(r -> "SUCCESSOR".equals(r.entityType())).toList();

        Map<String, Map<String, Object>> keyPositions = new LinkedHashMap<>();
        Map<String, PositionInfo> refPos = ref.positionByCode();
        for (RawRowRecord r : est) {
            String pc = str(r.parsedMap().get("position_code"));
            if (pc == null || pc.isBlank()) continue;
            boolean isKey = r.parsedMap().get("is_key_position") instanceof Boolean b ? b
                    : (refPos.get(pc) != null && refPos.get(pc).isKeyPosition());
            if (isKey) keyPositions.putIfAbsent(pc, new LinkedHashMap<>(r.parsedMap()));
        }
        if (est.isEmpty()) {
            for (PositionInfo pi : ref.positions()) {
                if (pi.isKeyPosition()) {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("position_code", pi.positionCode());
                    m.put("min_successors", pi.minSuccessors());
                    m.put("is_key_position", true);
                    keyPositions.put(pi.positionCode(), m);
                }
            }
        }

        Map<String, RawRowRecord> empByNo = new HashMap<>();
        for (EffRow e : effRows) {
            empByNo.putIfAbsent(e.empNo, e.row);
        }

        List<Map<String, Object>> rows = new ArrayList<>();
        int covered = 0, noSucc = 0, readyGap = 0;
        for (Map.Entry<String, Map<String, Object>> en : keyPositions.entrySet()) {
            String pc = en.getKey();
            Map<String, Object> p = en.getValue();
            PositionInfo pi = refPos.get(pc);
            String posName = pi != null ? pi.positionName() : pc;
            String orgName = str(p.get("org_name"));
            if (orgName == null) {
                String oc = str(p.get("org_code"));
                if (oc != null && ref.orgByCode().get(oc) != null) orgName = ref.orgByCode().get(oc).orgName();
            }
            Integer auth = p.get("authorized_headcount") instanceof Number n ? n.intValue() : null;
            int minSucc = p.get("min_successors") instanceof Number n ? n.intValue()
                    : (pi != null ? pi.minSuccessors() : 2);
            int incumbents = (int) effRows.stream().filter(e -> pc.equals(str(e.row.parsedMap().get("position_code")))).count();

            Map<String, Map<String, Object>> nomineesMap = new LinkedHashMap<>();
            for (RawRowRecord sr : succ) {
                if (!pc.equals(str(sr.parsedMap().get("position_code")))) continue;
                String rd = str(sr.parsedMap().get("readiness"));
                if (rd == null || !Set.of("READY_NOW", "READY_1Y", "READY_2Y").contains(rd)) continue;
                String cand = str(sr.parsedMap().get("candidate_employee_no"));
                if (cand == null || cand.isBlank()) continue;
                RawRowRecord er = empByNo.get(cand);
                if (er == null) continue;
                String curPosCode = str(er.parsedMap().get("position_code"));
                if (pc.equals(curPosCode)) continue;
                Map<String, Object> nm = nomineesMap.computeIfAbsent(cand, k -> new LinkedHashMap<>());
                nm.put("employeeNo", cand);
                nm.put("displayName", str(er.parsedMap().get("display_name")));
                nm.put("jobLevel", str(er.parsedMap().get("job_level")));
                nm.put("levelTenureMonths", er.parsedMap().get("level_tenure_months"));
                nm.put("currentPositionName", refPos.get(curPosCode) != null ? refPos.get(curPosCode).positionName() : curPosCode);
                // 同一人多次提名只计一次，与 R09 的即战优先口径一致。
                String previous = str(nm.get("readiness"));
                if (previous == null || "READY_NOW".equals(rd) || "READY_2Y".equals(previous)) {
                    nm.put("readiness", rd);
                }
            }
            List<Map<String, Object>> nominees = new ArrayList<>(nomineesMap.values());
            int nomineeCount = nominees.size();
            int readyNow = (int) nominees.stream().filter(x -> "READY_NOW".equals(x.get("readiness"))).count();
            int ready1y = (int) nominees.stream().filter(x -> "READY_1Y".equals(x.get("readiness"))).count();
            int ready2y = (int) nominees.stream().filter(x -> "READY_2Y".equals(x.get("readiness"))).count();

            String gapStatus;
            if (nomineeCount == 0) gapStatus = "NO_SUCCESSOR";
            else if (nomineeCount < minSucc) gapStatus = "BELOW_MIN";
            else if (readyNow == 0) gapStatus = "NO_READY_NOW";
            else gapStatus = "OK";
            boolean ok = nomineeCount >= minSucc && minSucc > 0 || (minSucc == 0 && nomineeCount > 0);
            if (ok) covered++;
            if (nomineeCount == 0) noSucc++;
            if (readyNow == 0) readyGap++;

            Map<String, Object> r = new LinkedHashMap<>();
            r.put("positionCode", pc);
            r.put("positionName", posName);
            r.put("orgName", orgName);
            r.put("authorizedHeadcount", auth);
            r.put("incumbentCount", incumbents);
            r.put("nomineeCount", nomineeCount);
            r.put("readyNowCount", readyNow);
            r.put("ready1YCount", ready1y);
            r.put("ready2YCount", ready2y);
            r.put("minSuccessors", minSucc);
            r.put("gapStatus", gapStatus);
            r.put("nominees", nominees);
            rows.add(r);
        }

        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("keyPositionCount", rows.size());
        summary.put("coveredCount", covered);
        summary.put("coveragePct", pct(covered, rows.size()));
        summary.put("noSuccessorCount", noSucc);
        summary.put("readyNowGapCount", readyGap);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("summary", summary);
        out.put("rows", rows);
        return out;
    }

    private static String perfBand(String perf) {
        if (perf == null) return null;
        return switch (perf) {
            case "S", "A" -> "HIGH";
            case "B" -> "MID";
            case "C", "D" -> "LOW";
            default -> null;
        };
    }

    private static String potBand(String pot) {
        return (pot != null && POTS.contains(pot)) ? pot : null;
    }

    private static int rankOf(String fam, String lv, List<LevelInfo> levels) {
        for (LevelInfo l : levels) {
            if (l.levelCode().equals(lv) && (l.jobFamily().equals(fam) || "*".equals(l.jobFamily()))) return l.levelRank();
        }
        if (lv.matches(".*\\d+$")) {
            try { return Integer.parseInt(lv.replaceAll("\\D+", "")); } catch (Exception ignored) { }
        }
        return 50 + lv.charAt(0);
    }

    private static String levelName(String fam, String lv, List<LevelInfo> levels) {
        for (LevelInfo l : levels) {
            if (l.levelCode().equals(lv) && (l.jobFamily().equals(fam) || "*".equals(l.jobFamily()))) return l.levelName();
        }
        return lv;
    }

    private static Double pct(long num, long den) {
        if (den <= 0) return null;
        return BigDecimal.valueOf(num * 100.0).divide(BigDecimal.valueOf(den), 1, RoundingMode.HALF_UP).doubleValue();
    }

    private static String str(Object o) {
        return o == null ? null : String.valueOf(o);
    }

    private record EffRow(RawRowRecord row, String empNo, String perf, String pot) {
    }
}
