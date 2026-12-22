package com.zhipinyuntu.talent.orgmember.seed;

import com.zhipinyuntu.talent.kb.KbPublishValidator;
import com.zhipinyuntu.talent.rulecfg.DefaultRuleConfigs;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.*;

class SeedDataTest {

    @Test
    void rosterHasExactly120FixedEmployeesAndDemoBindings() {
        List<DemoRosterBaseline.EmployeeBaseline> employees = DemoRosterBaseline.employees();
        assertEquals(120, employees.size());
        Set<String> nos = new HashSet<>();
        Map<String, DemoRosterBaseline.EmployeeBaseline> byNo = new HashMap<>();
        for (DemoRosterBaseline.EmployeeBaseline e : employees) {
            assertTrue(nos.add(e.employeeNo()));
            byNo.put(e.employeeNo(), e);
        }
        for (int i = 1; i <= 120; i++) {
            assertNotNull(byNo.get(String.format("GJ%04d", i)));
        }
        assertEquals("HRD", byNo.get("GJ0001").orgCode());
        assertEquals("IB", byNo.get("GJ0002").orgCode());
        assertEquals("IB", byNo.get("GJ0003").orgCode());
        assertEquals("RC", byNo.get("GJ0004").orgCode());
        assertEquals("RS", byNo.get("GJ0005").orgCode());

        var gj3 = byNo.get("GJ0003");
        assertEquals("IB-EXEC", gj3.positionCode());
        assertEquals("VP", gj3.jobLevel());
        assertEquals("A", gj3.performanceRating());
        assertEquals("HIGH", gj3.potentialLevel());
    }

    @Test
    void normalBaselineRatiosAreExactAndDepartmentSafe() {
        List<DemoRosterBaseline.EmployeeBaseline> all = DemoRosterBaseline.employees();
        long high = all.stream().filter(e -> "HIGH".equals(e.potentialLevel())).count();
        long sa = all.stream().filter(e -> List.of("S", "A").contains(e.performanceRating())).count();
        assertEquals(17, high);
        assertEquals(26, sa);
        assertTrue(high * 100.0 / 120 <= 20.0);
        assertTrue(sa * 100.0 / 120 <= 30.0);

        Map<String, List<DemoRosterBaseline.EmployeeBaseline>> byOrg = new HashMap<>();
        for (var e : all) {
            byOrg.computeIfAbsent(e.orgCode(), k -> new java.util.ArrayList<>()).add(e);
        }
        for (var entry : byOrg.entrySet()) {
            List<DemoRosterBaseline.EmployeeBaseline> group = entry.getValue();
            long h = group.stream().filter(e -> "HIGH".equals(e.potentialLevel())).count();
            long s = group.stream().filter(e -> List.of("S", "A").contains(e.performanceRating())).count();
            assertTrue(h * 100.0 / group.size() <= 20.0, "部门高潜超 20%: " + entry.getKey());
            assertTrue(s * 100.0 / group.size() <= 30.0, "部门 S+A 超 30%: " + entry.getKey());
        }
    }

    @Test
    void everyEmployeePositionAndLevelIsConsistentWithMasterCatalog() {
        Map<String, DemoRosterBaseline.PositionSeed> positions = new HashMap<>();
        for (var p : DemoRosterBaseline.positions()) positions.put(p.code(), p);
        Map<String, Set<String>> validLevels = new HashMap<>();
        DemoRosterBaseline.allJobLevels().forEach((family, levels) -> {
            Set<String> codes = new HashSet<>();
            levels.forEach(l -> codes.add(l.code()));
            validLevels.put(family, codes);
        });

        Set<String> requiredCodes = Set.of("IB", "IB-MA", "RS", "WM", "FT", "RC", "HRD");
        Set<String> actualOrgCodes = new HashSet<>();
        DemoRosterBaseline.orgs().forEach(o -> actualOrgCodes.add(o.code()));
        assertTrue(actualOrgCodes.containsAll(requiredCodes));

        Set<String> requiredPosCodes = Set.of("IB-EXEC", "IB-PM", "RS-LEAD", "RS-ANALYST", "WM-ADVISOR", "FT-DEV");
        Set<String> actualPosCodes = positions.keySet();
        assertTrue(actualPosCodes.containsAll(requiredPosCodes));

        for (var e : DemoRosterBaseline.employees()) {
            var pos = positions.get(e.positionCode());
            assertNotNull(pos);
            assertEquals(e.orgCode(), pos.orgCode());
            assertEquals(pos.jobFamily(), e.jobFamily());
            assertTrue(validLevels.get(e.jobFamily()).contains(e.jobLevel()));
            assertTrue(e.levelTenureMonths() >= 12);
        }
        assertEquals(6, DemoRosterBaseline.positions().stream().filter(
                DemoRosterBaseline.PositionSeed::keyPosition).count());
    }

    @Test
    void knowledgeSeedMeetsAllFiveTypeHardRequirements() {
        List<SeedKnowledgeCatalog.SeedItem> items = SeedKnowledgeCatalog.items();
        Set<String> codes = new HashSet<>();
        for (var item : items) assertTrue(codes.add(item.itemCode()), "重复 itemCode: " + item.itemCode());

        List<SeedKnowledgeCatalog.SeedItem> measures = items.stream()
                .filter(i -> "DEV_MEASURE".equals(i.kbType())).toList();
        assertEquals(30, measures.size());
        Set<String> actionTypes = new HashSet<>();
        Set<String> coveredDims = new HashSet<>();
        Set<String> measurePatternCodes = new HashSet<>();
        for (var m : measures) {
            assertTrue(m.itemCode().matches("^[A-Z0-9_-]{3,40}$"));
            assertTrue(measurePatternCodes.add(m.itemCode()));
            String action = String.valueOf(m.structured().get("actionType"));
            assertTrue(Set.of("TRAINING", "ROTATION", "PROJECT_STRETCH", "MENTORING").contains(action));
            actionTypes.add(action);
            @SuppressWarnings("unchecked")
            List<String> targetDims = (List<String>) m.structured().get("targetDimensions");
            assertNotNull(targetDims);
            assertFalse(targetDims.isEmpty());
            coveredDims.addAll(targetDims);
        }
        assertEquals(4, actionTypes.size());

        List<SeedKnowledgeCatalog.SeedItem> competencies = items.stream()
                .filter(i -> "COMPETENCY".equals(i.kbType())).toList();
        assertTrue(competencies.size() >= 4);
        Set<String> compFamilies = new HashSet<>();
        for (var c : competencies) {
            compFamilies.add(c.jobFamily());
            assertTrue(coveredDims.contains(String.valueOf(c.structured().get("dimensionCode"))),
                    "能力维度缺反向发展措施: " + c.structured().get("dimensionCode"));
        }
        assertTrue(compFamilies.size() >= 4);

        List<SeedKnowledgeCatalog.SeedItem> anchors = items.stream()
                .filter(i -> "ANCHOR".equals(i.kbType())).toList();
        Set<String> anchorDims = new HashSet<>();
        for (var a : anchors) {
            anchorDims.add(a.dimensionCode());
            Map<Integer, String> levels = KbPublishValidator.extractLevels(a.structured().get("levels"));
            assertEquals(Set.of(1, 2, 3, 4, 5), levels.keySet());
            levels.values().forEach(v -> assertFalse(v.isBlank()));
        }
        assertTrue(anchorDims.containsAll(DefaultRuleConfigs.COACH_DIMENSIONS));

        List<SeedKnowledgeCatalog.SeedItem> stars = items.stream()
                .filter(i -> "STAR_METHOD".equals(i.kbType())).toList();
        assertTrue(stars.size() >= 5);
        for (var star : stars) {
            @SuppressWarnings("unchecked")
            List<String> keywords = (List<String>) star.structured().get("triggerKeywords");
            assertNotNull(keywords);
            assertFalse(keywords.isEmpty());
            keywords.forEach(Pattern::compile);
        }

        List<SeedKnowledgeCatalog.SeedItem> attraction = items.stream()
                .filter(i -> "ATTRACTION".equals(i.kbType())).toList();
        assertTrue(attraction.size() >= 3);
        for (var att : attraction) {
            @SuppressWarnings("unchecked")
            List<String> forbidden = (List<String>) att.structured().get("forbiddenPromises");
            assertNotNull(forbidden);
            assertFalse(forbidden.isEmpty());
        }
    }

    @Test
    void defaultRuleConfigsFollowFlatContractShapes() {
        Map<String, Object> coach = DefaultRuleConfigs.coachScore();
        assertFalse(coach.containsKey("coachScore"));
        assertTrue(coach.containsKey("weights"));
        assertTrue(coach.containsKey("dimensionNames"));
        assertTrue(coach.containsKey("anchorLevelScores"));
        assertTrue(coach.containsKey("dimensionDeductions"));
        @SuppressWarnings("unchecked")
        Map<String, Object> weights = (Map<String, Object>) coach.get("weights");
        assertEquals(5, weights.size());

        Map<String, Object> inv = DefaultRuleConfigs.inventory();
        long ruleKeys = inv.keySet().stream().filter(k -> k.matches("R\\d{2}_.+")).count();
        assertEquals(12, ruleKeys);
        assertFalse(inv.containsKey("inventory"));

        Map<String, Object> dev = DefaultRuleConfigs.devGate();
        assertEquals(1, dev.get("minOfficialEvals"));
        assertEquals(1, dev.get("minProjects"));
        assertFalse(dev.containsKey("devGate"));
    }
}
