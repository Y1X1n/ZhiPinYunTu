package com.zhipinyuntu.talent.kb;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.zhipinyuntu.talent.orgmember.seed.SeedKnowledgeCatalog;
import com.zhipinyuntu.talent.rulecfg.DefaultRuleConfigs;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class KbPublishValidatorTest {

    private final ObjectMapper om = new ObjectMapper();
    private final KbPublishValidator validator = new KbPublishValidator(om);

    private List<KbRepository.ItemRow> seedRows() {
        List<KbRepository.ItemRow> rows = new ArrayList<>();
        long id = 1L;
        for (SeedKnowledgeCatalog.SeedItem item : SeedKnowledgeCatalog.items()) {
            try {
                rows.add(new KbRepository.ItemRow(id++, 10L, 100L, item.itemCode(), item.kbType(),
                        item.title(), item.jobFamily(), item.jobLevel(), null, item.dimensionCode(),
                        item.content(), om.writeValueAsString(item.structured()), item.weight(),
                        item.enabled(), "SYNCED", 1L));
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        }
        return rows;
    }

    @Test
    void fullSeedKnowledgePackagePassesPublishValidation() {
        List<String> errors = validator.validate(seedRows(), DefaultRuleConfigs.coachScore());
        assertEquals(List.of(), errors);
    }

    @Test
    void anchorMissingAnyLevelFailsWithClearReason() {
        List<KbRepository.ItemRow> rows = seedRows().stream().map(r -> {
            if (!"ANCHOR".equals(r.kbType())) return r;
            return new KbRepository.ItemRow(r.id(), r.packageId(), r.companyId(), r.itemCode(), r.kbType(),
                    r.title(), r.jobFamily(), r.jobLevel(), r.positionId(), r.dimensionCode(), r.content(),
                    "{\"dimensionCode\":\"COVERAGE\",\"levels\":[{\"level\":1,\"behaviorDesc\":\"一\"}]}",
                    r.weight(), r.enabled(), r.vectorStatus(), r.version());
        }).toList();
        List<String> errors = validator.validate(rows, DefaultRuleConfigs.coachScore());
        assertFalse(errors.isEmpty());
        assertTrue(errors.stream().anyMatch(e -> e.contains("levels") && e.contains("1–5")));
    }

    @Test
    void invalidStarRegexAndEmptyKeywordsAreRejected() {
        List<KbRepository.ItemRow> rows = new ArrayList<>(seedRows());
        rows.add(new KbRepository.ItemRow(999L, 10L, 100L, "STAR-BAD", "STAR_METHOD", "坏正则",
                null, null, null, null, "正文", "{\"triggerKeywords\":[\"[\"]}", null, true, "PENDING", 1L));
        List<String> errors = validator.validate(rows, DefaultRuleConfigs.coachScore());
        assertTrue(errors.stream().anyMatch(e -> e.contains("STAR-BAD") && e.contains("非法正则")));
    }

    @Test
    void competencyContentCannotBeBlank() {
        List<KbRepository.ItemRow> rows = seedRows().stream().map(r ->
                "COMPETENCY".equals(r.kbType())
                        ? new KbRepository.ItemRow(r.id(), r.packageId(), r.companyId(), r.itemCode(), r.kbType(),
                        r.title(), r.jobFamily(), r.jobLevel(), r.positionId(), r.dimensionCode(), "   ",
                        r.structuredJson(), r.weight(), r.enabled(), r.vectorStatus(), r.version())
                        : r).toList();
        assertTrue(validator.validate(rows, DefaultRuleConfigs.coachScore())
                .stream().anyMatch(e -> e.contains("正文 content 不能为空")));
    }

    @Test
    void missingCompetencyOrRequiredDimensionAnchorFails() {
        List<KbRepository.ItemRow> rows = seedRows().stream()
                .filter(r -> !"COMPETENCY".equals(r.kbType())
                        && !"STAR_PROBE".equals(r.dimensionCode())).toList();
        List<String> errors = validator.validate(rows, DefaultRuleConfigs.coachScore());
        assertTrue(errors.stream().anyMatch(e -> e.contains("COMPETENCY")));
        assertTrue(errors.stream().anyMatch(e -> e.contains("STAR_PROBE")));
    }

    @Test
    void weightSumNot100Rejected() {
        Map<String, Object> coach = DefaultRuleConfigs.coachScore();
        @SuppressWarnings("unchecked")
        Map<String, Object> weights = (Map<String, Object>) coach.get("weights");
        weights.put("COVERAGE", 10);
        assertTrue(validator.validate(seedRows(), coach).stream()
                .anyMatch(e -> e.contains("权重合计")));
    }

    @Test
    void measureInvalidActionTypeOrTargetDimensionsRejected() {
        List<KbRepository.ItemRow> rows = seedRows().stream().map(r ->
                "DEV_MEASURE".equals(r.kbType())
                        ? new KbRepository.ItemRow(r.id(), r.packageId(), r.companyId(), r.itemCode(), r.kbType(),
                        r.title(), r.jobFamily(), r.jobLevel(), r.positionId(), r.dimensionCode(), r.content(),
                        "{\"actionType\":\"MAGIC\",\"targetDimensions\":[]}",
                        r.weight(), r.enabled(), r.vectorStatus(), r.version())
                        : r).toList();
        List<String> errors = validator.validate(rows, DefaultRuleConfigs.coachScore());
        assertTrue(errors.stream().anyMatch(e -> e.contains("actionType")));
        assertTrue(errors.stream().anyMatch(e -> e.contains("targetDimensions")));
    }

    @Test
    void rejectOutOfRangeSingleWeightAndNestedFractionEvenIfTotalIsWithinTolerance() {
        var cfg = DefaultRuleConfigs.coachScore();
        cfg.put("compliance",Map.of("promiseDeductionPerHit",2.5));
        assertTrue(validator.validate(seedRows(), cfg).stream().anyMatch(x -> x.contains("promiseDeductionPerHit")));
        cfg.remove("compliance");
        cfg.put("weights",Map.of("COVERAGE",100.01,"STAR_PROBE",0,"QUESTION_QUALITY",0,
                "ANCHOR_FEEDBACK",0,"ATTRACTION_COMPLIANCE",0));
        assertTrue(validator.validate(seedRows(), cfg).stream().anyMatch(x -> x.contains("COVERAGE")));
    }
}
