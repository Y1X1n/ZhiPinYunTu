package com.zhipinyuntu.talent.orgmember.seed;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 120 名固定分布虚构员工基准目录。
 *
 * <p>V1 的 talent_employees 只含主档字段（无绩效/潜力列），故主档表严格按 V1 列写入；
 * 绩效与潜力基准在此以确定性目录形式暴露给受控测试包基准对齐，固定 17 名 HIGH（14.2%）与 26 名 S+A（21.7%），
 * 且各部门内部比例也不超过 20%/30%，GJ0003 固定为 A/HIGH。</p>
 */
public final class DemoRosterBaseline {

    public record OrgSeed(String code, String name, String parentCode, int level, int sortOrder) {
    }

    public record PositionSeed(String code, String name, String orgCode, String jobFamily,
                               String minLevel, String maxLevel, boolean keyPosition, int minSuccessors) {
    }

    public record LevelSeed(String code, String name, int rank) {
    }

    public record EmployeeBaseline(String employeeNo, String displayName, String orgCode, String positionCode,
                                   String jobFamily, String jobLevel, String performanceRating,
                                   String potentialLevel, int levelTenureMonths, double tenureYears,
                                   LocalDate hireDate) {
    }

    private static final List<OrgSeed> ORGS = List.of(
            new OrgSeed("IB", "投行部", null, 1, 10),
            new OrgSeed("IB-MA", "并购组", "IB", 2, 11),
            new OrgSeed("RS", "研究部", null, 1, 20),
            new OrgSeed("WM", "财富管理部", null, 1, 30),
            new OrgSeed("FT", "金融科技部", null, 1, 40),
            new OrgSeed("RC", "风控合规部", null, 1, 50),
            new OrgSeed("HRD", "人力资源部", null, 1, 60));

    private static final List<PositionSeed> POSITIONS = List.of(
            new PositionSeed("IB-EXEC", "投行承做岗", "IB", "投行", "A", "MD", true, 2),
            new PositionSeed("IB-PM", "投行项目负责人岗", "IB", "投行", "VP", "MD", true, 2),
            new PositionSeed("IB-MA-EXEC", "并购执行岗", "IB-MA", "投行", "A", "D", false, 0),
            new PositionSeed("RS-LEAD", "资深研究负责人岗", "RS", "研究", "VP", "MD", true, 2),
            new PositionSeed("RS-ANALYST", "行业研究岗", "RS", "研究", "A", "ED", false, 0),
            new PositionSeed("WM-ADVISOR", "财富管理投顾岗", "WM", "财富管理", "P1", "P5", false, 0),
            new PositionSeed("WM-TEAM", "财富管理团队负责人岗", "WM", "财富管理", "P4", "P6", true, 2),
            new PositionSeed("FT-DEV", "金融科技研发岗", "FT", "金融科技", "P1", "P5", false, 0),
            new PositionSeed("FT-CORE", "核心交易系统负责人岗", "FT", "金融科技", "P4", "P6", true, 2),
            new PositionSeed("RC-COMPLY", "合规管理岗", "RC", "风控合规", "P1", "P5", false, 0),
            new PositionSeed("RC-MODEL", "风险模型复核岗", "RC", "风控合规", "P3", "P6", true, 1),
            new PositionSeed("HR-SPECIALIST", "人力资源专员岗", "HRD", "职能管理", "P1", "P4", false, 0));

    private static final Map<String, List<LevelSeed>> LEVELS = new LinkedHashMap<>();
    private static final Map<String, int[]> LEVEL_COUNTS = new LinkedHashMap<>();
    private static final List<EmployeeBaseline> EMPLOYEES;

    static {
        List<LevelSeed> ibResearch = List.of(
                new LevelSeed("A", "分析师/助理", 1),
                new LevelSeed("SA", "高级分析员", 2),
                new LevelSeed("VP", "副总裁", 3),
                new LevelSeed("SVP", "高级副总裁", 4),
                new LevelSeed("D", "董事", 5),
                new LevelSeed("ED", "执行董事", 6),
                new LevelSeed("MD", "董事总经理", 7));
        List<LevelSeed> professional = List.of(
                new LevelSeed("P1", "P1 初级", 1),
                new LevelSeed("P2", "P2 中级", 2),
                new LevelSeed("P3", "P3 高级", 3),
                new LevelSeed("P4", "P4 资深", 4),
                new LevelSeed("P5", "P5 专家", 5),
                new LevelSeed("P6", "P6 首席专家", 6));
        LEVELS.put("投行", ibResearch);
        LEVELS.put("研究", ibResearch);
        LEVELS.put("财富管理", professional);
        LEVELS.put("金融科技", professional);
        LEVELS.put("风控合规", professional);
        LEVELS.put("职能管理", professional);

        LEVEL_COUNTS.put("投行", new int[]{8, 10, 10, 6, 3, 2, 1});
        LEVEL_COUNTS.put("研究", new int[]{3, 5, 6, 4, 2, 1, 1});
        LEVEL_COUNTS.put("财富管理", new int[]{5, 6, 5, 3, 2, 1});
        LEVEL_COUNTS.put("金融科技", new int[]{4, 5, 4, 3, 1, 1});
        LEVEL_COUNTS.put("风控合规", new int[]{2, 2, 2, 2, 1, 1});
        LEVEL_COUNTS.put("职能管理", new int[]{2, 2, 1, 1, 1, 1});

        EMPLOYEES = List.copyOf(generateEmployees());
    }

    private DemoRosterBaseline() {
    }

    public static List<OrgSeed> orgs() {
        return ORGS;
    }

    public static List<PositionSeed> positions() {
        return POSITIONS;
    }

    public static List<String> jobFamilies() {
        return List.copyOf(LEVELS.keySet());
    }

    public static List<LevelSeed> jobLevels(String jobFamily) {
        return LEVELS.getOrDefault(jobFamily, List.of());
    }

    public static Map<String, List<LevelSeed>> allJobLevels() {
        return Map.copyOf(LEVELS);
    }

    public static List<EmployeeBaseline> employees() {
        return EMPLOYEES;
    }

    private static List<EmployeeBaseline> generateEmployees() {
        Map<String, Integer> deptQuotas = new LinkedHashMap<>();
        deptQuotas.put("IB", 32);
        deptQuotas.put("IB-MA", 8);
        deptQuotas.put("RS", 22);
        deptQuotas.put("WM", 22);
        deptQuotas.put("FT", 18);
        deptQuotas.put("RC", 10);
        deptQuotas.put("HRD", 8);

        Map<String, List<String>> slots = new LinkedHashMap<>();
        slots.put("IB", concatSlots(4, "IB-PM", 28, "IB-EXEC"));
        slots.put("IB-MA", concatSlots(0, "", 8, "IB-MA-EXEC"));
        slots.put("RS", concatSlots(3, "RS-LEAD", 19, "RS-ANALYST"));
        slots.put("WM", concatSlots(3, "WM-TEAM", 19, "WM-ADVISOR"));
        slots.put("FT", concatSlots(2, "FT-CORE", 16, "FT-DEV"));
        slots.put("RC", concatSlots(1, "RC-MODEL", 9, "RC-COMPLY"));
        slots.put("HRD", concatSlots(8, "HR-SPECIALIST", 0, ""));

        Map<String, Set<Integer>> usedSlotIdx = new HashMap<>();
        String[] orgByEmp = new String[121];
        String[] posByEmp = new String[121];

        reserveFixed(1, "HRD", "HR-SPECIALIST", slots, usedSlotIdx, orgByEmp, posByEmp);
        reserveFixed(2, "IB", "IB-EXEC", slots, usedSlotIdx, orgByEmp, posByEmp);
        reserveFixed(3, "IB", "IB-EXEC", slots, usedSlotIdx, orgByEmp, posByEmp);
        reserveFixed(4, "RC", "RC-COMPLY", slots, usedSlotIdx, orgByEmp, posByEmp);
        reserveFixed(5, "RS", "RS-ANALYST", slots, usedSlotIdx, orgByEmp, posByEmp);

        int nextEmp = 6;
        for (Map.Entry<String, Integer> dept : deptQuotas.entrySet()) {
            List<String> deptSlots = slots.get(dept.getKey());
            Set<Integer> used = usedSlotIdx.computeIfAbsent(dept.getKey(), k -> new LinkedHashSet<>());
            for (int i = 0; i < deptSlots.size(); i++) {
                if (used.contains(i)) {
                    continue;
                }
                while (nextEmp <= 120 && orgByEmp[nextEmp] != null) {
                    nextEmp++;
                }
                if (nextEmp > 120) {
                    throw new IllegalStateException("部门编制槽位超过 120 人");
                }
                orgByEmp[nextEmp] = dept.getKey();
                posByEmp[nextEmp] = deptSlots.get(i);
                used.add(i);
            }
        }

        Map<String, String> familyByOrg = new HashMap<>();
        for (PositionSeed position : POSITIONS) {
            familyByOrg.put(position.orgCode(), position.jobFamily());
        }

        String[] levelByEmp = new String[121];
        for (String family : LEVELS.keySet()) {
            List<Integer> group = new ArrayList<>();
            for (int n = 1; n <= 120; n++) {
                if (family.equals(familyByOrg.get(orgByEmp[n]))) {
                    group.add(n);
                }
            }
            List<String> pool = new ArrayList<>();
            List<LevelSeed> familyLevels = LEVELS.get(family);
            int[] counts = LEVEL_COUNTS.get(family);
            for (int rankIdx = familyLevels.size() - 1; rankIdx >= 0; rankIdx--) {
                for (int c = 0; c < counts[rankIdx]; c++) {
                    pool.add(familyLevels.get(rankIdx).code());
                }
            }
            if (pool.size() != group.size()) {
                throw new IllegalStateException("职级配额与部门人数不一致 family=" + family);
            }
            final Map<String, Integer> posRank = positionPriorityMap();
            group.sort((a, b) -> {
                int cmp = Integer.compare(posRank.get(posByEmp[b]), posRank.get(posByEmp[a]));
                return cmp != 0 ? cmp : Integer.compare(a, b);
            });
            for (int i = 0; i < group.size(); i++) {
                levelByEmp[group.get(i)] = pool.get(i);
            }
        }
        // GJ0003 固定 VP：与同为 IB-EXEC 的 VP 员工交换（保持全族 VP 人数不变）。
        int swapCandidate = -1;
        for (int n = 6; n <= 120; n++) {
            if ("IB".equals(orgByEmp[n]) && "IB-EXEC".equals(posByEmp[n]) && "VP".equals(levelByEmp[n])) {
                swapCandidate = n;
                break;
            }
        }
        if (swapCandidate > 0) {
            String tmp = levelByEmp[3];
            levelByEmp[3] = levelByEmp[swapCandidate];
            levelByEmp[swapCandidate] = tmp;
        }

        Map<String, Integer> highTargets = new LinkedHashMap<>();
        highTargets.put("HRD", 1);
        highTargets.put("IB", 5);
        highTargets.put("IB-MA", 1);
        highTargets.put("RS", 3);
        highTargets.put("WM", 3);
        highTargets.put("FT", 2);
        highTargets.put("RC", 2);

        Map<String, Integer> saTargets = new LinkedHashMap<>();
        saTargets.put("HRD", 2);
        saTargets.put("IB", 8);
        saTargets.put("IB-MA", 2);
        saTargets.put("RS", 5);
        saTargets.put("WM", 5);
        saTargets.put("FT", 3);
        saTargets.put("RC", 1);

        String[] perfByEmp = new String[121];
        String[] potByEmp = new String[121];
        for (int n = 1; n <= 120; n++) {
            perfByEmp[n] = "B";
            potByEmp[n] = n % 3 == 0 ? "LOW" : "MEDIUM";
        }

        for (Map.Entry<String, Integer> entry : highTargets.entrySet()) {
            List<Integer> members = membersOfOrg(orgByEmp, entry.getKey());
            Set<Integer> selected = selectSpread(members, entry.getValue(),
                    "IB".equals(entry.getKey()) ? 3 : 0);
            for (int n : selected) {
                potByEmp[n] = "HIGH";
            }
        }
        for (Map.Entry<String, Integer> entry : saTargets.entrySet()) {
            List<Integer> members = membersOfOrg(orgByEmp, entry.getKey());
            Set<Integer> selected = selectSpread(members, entry.getValue(),
                    "IB".equals(entry.getKey()) ? 3 : 0);
            int sQuota = Math.max(1, entry.getValue() / 4);
            int sAssigned = 0;
            for (int n : selected) {
                if (n != 3 && sAssigned < sQuota) {
                    perfByEmp[n] = "S";
                    sAssigned++;
                } else {
                    perfByEmp[n] = "A";
                }
            }
        }
        // 兜底固定 GJ0003（正常选择已包含它，此处防止后续参数调整破坏硬约束）。
        if (!"HIGH".equals(potByEmp[3]) || !("A".equals(perfByEmp[3]) || "S".equals(perfByEmp[3]))) {
            for (int n = 6; n <= 120; n++) {
                if ("IB".equals(orgByEmp[n])) {
                    if ("HIGH".equals(potByEmp[n]) && !"HIGH".equals(potByEmp[3])) {
                        potByEmp[n] = "MEDIUM";
                        potByEmp[3] = "HIGH";
                    }
                    if (("A".equals(perfByEmp[n]) || "S".equals(perfByEmp[n])) && !"A".equals(perfByEmp[3])
                            && !"S".equals(perfByEmp[3])) {
                        perfByEmp[n] = "B";
                        perfByEmp[3] = "A";
                    }
                }
            }
        }
        perfByEmp[3] = "A";
        potByEmp[3] = "HIGH";

        List<EmployeeBaseline> result = new ArrayList<>(120);
        for (int n = 1; n <= 120; n++) {
            String family = familyByOrg.get(orgByEmp[n]);
            result.add(new EmployeeBaseline(
                    String.format("GJ%04d", n),
                    String.format("模拟员工%03d", n),
                    orgByEmp[n],
                    posByEmp[n],
                    family,
                    levelByEmp[n],
                    perfByEmp[n],
                    potByEmp[n],
                    18 + (n % 60),
                    2.0 + (n % 12),
                    LocalDate.of(2015 + (n % 10), 1 + (n % 12), 1 + (n % 28))));
        }
        return result;
    }

    private static Map<String, Integer> positionPriorityMap() {
        Map<String, Integer> map = new HashMap<>();
        map.put("IB-PM", 120);
        map.put("RS-LEAD", 120);
        map.put("WM-TEAM", 120);
        map.put("FT-CORE", 120);
        map.put("RC-MODEL", 120);
        for (PositionSeed p : POSITIONS) {
            map.putIfAbsent(p.code(), 50);
        }
        return map;
    }

    private static List<Integer> membersOfOrg(String[] orgByEmp, String orgCode) {
        List<Integer> result = new ArrayList<>();
        for (int n = 1; n <= 120; n++) {
            if (orgCode.equals(orgByEmp[n])) {
                result.add(n);
            }
        }
        result.sort(Comparator.naturalOrder());
        return result;
    }

    private static Set<Integer> selectSpread(List<Integer> members, int target, int requiredEmpNo) {
        Set<Integer> selected = new LinkedHashSet<>();
        if (requiredEmpNo > 0 && members.contains(requiredEmpNo) && target > 0) {
            selected.add(requiredEmpNo);
        }
        int cursor = members.size() / Math.max(1, target * 2);
        int guard = 0;
        while (selected.size() < target && guard < members.size() * 4) {
            int candidate = members.get(cursor % members.size());
            selected.add(candidate);
            cursor += Math.max(1, members.size() / Math.max(1, target));
            guard++;
        }
        for (int member : members) {
            if (selected.size() >= target) {
                break;
            }
            selected.add(member);
        }
        return selected;
    }

    private static void reserveFixed(int empNo, String orgCode, String positionCode,
                                     Map<String, List<String>> slots,
                                     Map<String, Set<Integer>> usedSlotIdx,
                                     String[] orgByEmp, String[] posByEmp) {
        List<String> deptSlots = slots.get(orgCode);
        Set<Integer> used = usedSlotIdx.computeIfAbsent(orgCode, k -> new LinkedHashSet<>());
        for (int i = 0; i < deptSlots.size(); i++) {
            if (!used.contains(i) && deptSlots.get(i).equals(positionCode)) {
                used.add(i);
                orgByEmp[empNo] = orgCode;
                posByEmp[empNo] = positionCode;
                return;
            }
        }
        throw new IllegalStateException("固定员工岗位槽位不存在: " + empNo + " " + positionCode);
    }

    private static List<String> concatSlots(int firstCount, String firstCode, int secondCount, String secondCode) {
        List<String> list = new ArrayList<>();
        for (int i = 0; i < firstCount; i++) list.add(firstCode);
        for (int i = 0; i < secondCount; i++) list.add(secondCode);
        return list;
    }
}
