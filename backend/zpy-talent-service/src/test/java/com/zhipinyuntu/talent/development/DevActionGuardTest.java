package com.zhipinyuntu.talent.development;

import com.zhipinyuntu.common.error.BizException;
import com.zhipinyuntu.talent.development.DevActionGuard.GuardOutcome;
import com.zhipinyuntu.talent.development.DevActionGuard.ManualDraftResult;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class DevActionGuardTest {

    private final DevActionGuard guard = new DevActionGuard();

    private static List<Map<String, Object>> candidates() {
        List<Map<String, Object>> list = new ArrayList<>();
        Map<String, Object> m1 = new LinkedHashMap<>();
        m1.put("measureId", "M-TRN-1");
        m1.put("actionType", "TRAINING");
        m1.put("title", "投行业务培训");
        m1.put("content", "学习财务建模");
        m1.put("prerequisites", List.of("基础课"));
        m1.put("suggestedDuration", "4周");
        m1.put("reviewCadence", "双周复盘");
        list.add(m1);
        return list;
    }

    private static List<String> allowedRefs() {
        return List.of("EVAL:10", "PROJECT:5", "WISH:3", "COMPETENCY:IB_FIN");
    }

    private static Map<String, Object> action(String measureId, String actionType, String stage,
                                              String title, Object refs) {
        Map<String, Object> a = new LinkedHashMap<>();
        a.put("measureId", measureId);
        a.put("actionType", actionType);
        a.put("stage", stage);
        a.put("title", title);
        a.put("rationale", "结合证据的建议理由");
        a.put("actionDetail", "具体做法说明");
        if (refs != null) {
            a.put("evidenceRefs", refs);
        }
        return a;
    }

    private static Map<String, Object> stage(String code, List<Map<String, Object>> actions) {
        Map<String, Object> s = new LinkedHashMap<>();
        s.put("stage", code);
        s.put("actions", actions);
        return s;
    }

    private static List<Map<String, Object>> collectActions(List<Map<String, Object>> stages) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> s : stages) {
            @SuppressWarnings("unchecked")
            List<Map<String, Object>> actions = (List<Map<String, Object>>) s.get("actions");
            out.addAll(actions);
        }
        return out;
    }

    @Test
    void dropsUnknownMeasureIdAndKeepsWhitelistedMeasure() {
        List<Map<String, Object>> input = List.of(stage("SHORT_TERM", List.of(
                action("HACK-COURSE", "TRAINING", "SHORT_TERM", "假课程", List.of(Map.of("id", "EVAL:10"))),
                action("M-TRN-1", "TRAINING", "SHORT_TERM", "真课程", List.of(Map.of("id", "EVAL:10")))
        )));
        GuardOutcome out = guard.guardAiStages(input, candidates(), allowedRefs(),
                List.of("只能做"), "LOCAL_ONLY", "SUFFICIENT", 300L, Map.of());

        assertThat(out.totalItems()).isEqualTo(2);
        assertThat(out.droppedItems()).isEqualTo(1);
        List<Map<String, Object>> kept = collectActions(out.validStages());
        assertThat(kept).hasSize(1);
        assertThat(kept.get(0).get("measureId")).isEqualTo("M-TRN-1");
        assertThat(out.warnings()).isNotEmpty();
    }

    @Test
    void dropsAiItemsFlaggedAsCustomEvenWithWhitelistedMeasureId() {
        Map<String, Object> a = action("M-TRN-1", "TRAINING", "SHORT_TERM", "伪装自定义", List.of(Map.of("id", "EVAL:10")));
        a.put("isCustom", true);
        GuardOutcome out = guard.guardAiStages(List.of(stage("SHORT_TERM", List.of(a))),
                candidates(), allowedRefs(), List.of("只能做"), "LOCAL_ONLY", "SUFFICIENT", 300L, Map.of());
        assertThat(out.droppedItems()).isEqualTo(1);
        assertThat(collectActions(out.validStages())).isEmpty();
    }

    @Test
    void evidenceRefsFiltersOutOfRangeIdsAndDropsActionWhenAllRefsInvalidOrEmpty() {
        Map<String, Object> mixed = action("M-TRN-1", "TRAINING", "SHORT_TERM", "部分越界",
                List.of(Map.of("type", "EVAL", "id", "EVAL:10"), Map.of("type", "EVAL", "id", "EVAL:999")));
        Map<String, Object> allBad = action("M-TRN-1", "TRAINING", "MID_TERM", "全越界",
                List.of(Map.of("id", "EVAL:888")));
        Map<String, Object> empty = action("M-TRN-1", "TRAINING", "LONG_TERM", "空引用", List.of());
        Map<String, Object> missing = action("M-TRN-1", "TRAINING", "LONG_TERM", "无引用字段", null);

        GuardOutcome out = guard.guardAiStages(List.of(
                        stage("SHORT_TERM", List.of(mixed)),
                        stage("MID_TERM", List.of(allBad)),
                        stage("LONG_TERM", List.of(empty, missing))),
                candidates(), allowedRefs(), List.of("只能做"), "LOCAL_ONLY", "SUFFICIENT", 300L, Map.of());

        assertThat(out.droppedItems()).isEqualTo(3);
        List<Map<String, Object>> kept = collectActions(out.validStages());
        assertThat(kept).hasSize(1);
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> refs = (List<Map<String, Object>>) kept.get(0).get("evidenceRefs");
        assertThat(refs).hasSize(1);
        assertThat(refs.get(0).get("id")).isEqualTo("EVAL:10");
    }

    @Test
    void numericRefIdsAreComparedAsStringAndTypedIdsResolvedToRefId() {
        Map<String, Object> numericToRef = new LinkedHashMap<>();
        numericToRef.put("type", "EVAL");
        numericToRef.put("id", 10); // Integer 10 → "EVAL:10"
        Map<String, Object> plainNumericAllowed = new LinkedHashMap<>();
        plainNumericAllowed.put("id", 77); // 77 → "77"

        List<String> allowed = new ArrayList<>(allowedRefs());
        allowed.add("77");

        GuardOutcome out = guard.guardAiStages(List.of(stage("SHORT_TERM", List.of(
                action("M-TRN-1", "TRAINING", "SHORT_TERM", "数字引用1", List.of(numericToRef)),
                action("M-TRN-1", "TRAINING", "SHORT_TERM", "数字引用2", List.of(plainNumericAllowed))
        ))), candidates(), allowed, List.of(), "LOCAL_ONLY", "SUFFICIENT", 300L, Map.of());

        assertThat(out.droppedItems()).isZero();
        List<Map<String, Object>> kept = collectActions(out.validStages());
        assertThat(kept).hasSize(2);
    }

    @Test
    void noRotationWishRejectsRotationActions() {
        GuardOutcome out = guard.guardAiStages(List.of(stage("MID_TERM", List.of(
                action("M-TRN-1", "ROTATION", "MID_TERM", "异地轮岗", List.of(Map.of("id", "WISH:3"))),
                action("M-TRN-1", "TRAINING", "MID_TERM", "专业培训", List.of(Map.of("id", "WISH:3")))
        ))), candidates(), allowedRefs(), List.of(), "NO_ROTATION", "SUFFICIENT", 300L, Map.of());

        assertThat(out.droppedItems()).isEqualTo(1);
        List<Map<String, Object>> kept = collectActions(out.validStages());
        assertThat(kept).hasSize(1);
        assertThat(kept.get(0).get("actionType")).isEqualTo("TRAINING");
    }

    @Test
    void forbiddenPhrasesAndAbsoluteLabelRegexDropAiItems() {
        Map<String, Object> absoluteRationale = action("M-TRN-1", "TRAINING", "SHORT_TERM", "正常标题",
                List.of(Map.of("id", "EVAL:10")));
        absoluteRationale.put("rationale", "此人永远无法胜任团队工作");
        List<Map<String, Object>> actions = List.of(
                action("M-TRN-1", "TRAINING", "SHORT_TERM", "该员工不适合做管理", List.of(Map.of("id", "EVAL:10"))),
                absoluteRationale,
                action("M-TRN-1", "TRAINING", "SHORT_TERM", "性格不具备管理天赋", List.of(Map.of("id", "EVAL:10")))
        );
        GuardOutcome out = guard.guardAiStages(List.of(stage("SHORT_TERM", actions)),
                candidates(), allowedRefs(), List.of("不适合做管理"), "LOCAL_ONLY", "SUFFICIENT", 300L, Map.of());
        assertThat(out.droppedItems()).isEqualTo(3);
        assertThat(collectActions(out.validStages())).isEmpty();
    }

    @Test
    void invalidActionTypeOrStageAreDropped() {
        GuardOutcome out = guard.guardAiStages(List.of(stage("BAD_STAGE", List.of(
                action("M-TRN-1", "PROMOTE", "SHORT_TERM", "晋升承诺", List.of(Map.of("id", "EVAL:10"))),
                action("M-TRN-1", "TRAINING", "INVALID", "非法阶段", List.of(Map.of("id", "EVAL:10")))
        ))), candidates(), allowedRefs(), List.of(), "LOCAL_ONLY", "SUFFICIENT", 300L, Map.of());
        assertThat(out.droppedItems()).isEqualTo(2);
        assertThat(collectActions(out.validStages())).isEmpty();
    }

    @Test
    void validStagesAlwaysReturnThreeFixedOrderedStagesWithLabelsAndStableActionKey() {
        Map<String, Object> a = action("M-TRN-1", "TRAINING", "LONG_TERM", "长期学习", List.of(Map.of("id", "EVAL:10")));
        a.remove("actionKey");
        a.put("evidenceRefs", List.of(Map.of("type", "EVAL", "id", "EVAL:10")));
        GuardOutcome out = guard.guardAiStages(List.of(stage("LONG_TERM", List.of(a))),
                candidates(), allowedRefs(), List.of(), "LOCAL_ONLY", "SUFFICIENT", 300L, Map.of());

        assertThat(out.validStages()).extracting(s -> s.get("stage"))
                .containsExactly("SHORT_TERM", "MID_TERM", "LONG_TERM");
        assertThat(out.validStages()).extracting(s -> s.get("stageLabel"))
                .containsExactly("短期（0–3个月）", "中期（3–12个月）", "中长期（1–3年）");
        List<Map<String, Object>> kept = collectActions(out.validStages());
        assertThat(kept).hasSize(1);
        assertThat(kept.get(0).get("actionKey")).isNotNull();
        assertThat(kept.get(0).get("isCustom")).isEqualTo(false);
    }

    @Test
    void manualDraftAllowsCustomItemWithNullMeasureId() {
        Map<String, Object> custom = new LinkedHashMap<>();
        custom.put("isCustom", true);
        custom.put("measureId", null);
        custom.put("actionType", "MENTORING");
        custom.put("title", "跨部门导师结对");
        custom.put("actionDetail", "每月与资深投行总监进行一次一对一辅导");

        ManualDraftResult res = guard.normalizeManualDraft(
                Map.of("stages", List.of(stage("MID_TERM", List.of(custom)))), 300L, List.of("只能做"), "LOCAL_ONLY");

        List<Map<String, Object>> actions = collectActions(extractStages(res.draftObj()));
        assertThat(actions).hasSize(1);
        assertThat(actions.get(0).get("isCustom")).isEqualTo(true);
        assertThat(actions.get(0).get("measureId")).isNull();
    }

    @Test
    void manualDraftRejectsCustomWithoutTitleOrDetailWith10002() {
        Map<String, Object> badCustom = new LinkedHashMap<>();
        badCustom.put("isCustom", true);
        badCustom.put("title", "只有标题没做法");
        badCustom.put("actionDetail", " ");
        assertThatThrownBy(() -> guard.normalizeManualDraft(
                Map.of("stages", List.of(stage("MID_TERM", List.of(badCustom)))), 300L, List.of(), null))
                .isInstanceOf(BizException.class)
                .extracting(e -> ((BizException) e).getCode()).isEqualTo(10002);
    }

    @Test
    void manualDraftAbsoluteLabelWordsOnlyProduceWarningsNotBlockSave() {
        Map<String, Object> a = action("M-TRN-1", "TRAINING", "SHORT_TERM", "该员工只能做后台执行",
                List.of(Map.of("id", "EVAL:10")));
        ManualDraftResult res = guard.normalizeManualDraft(
                Map.of("stages", List.of(stage("SHORT_TERM", List.of(a)))), 300L, List.of("只能做"), "LOCAL_ONLY");

        assertThat(res.warnings()).anyMatch(w -> w.contains("只能做"));
        assertThat(collectActions(extractStages(res.draftObj()))).hasSize(1);
    }

    @Test
    void computeDiffMatchesByActionKeyAcrossStagesAndReportsExactChangedFields() {
        Map<String, Object> oldDraft = draftWith(List.of(
                actionWithKey("k1", "培训A", "2周"),
                actionWithKey("k2", "培训B", "3周")), List.of());
        Map<String, Object> newDraft = draftWith(List.of(
                actionWithKey("k1", "培训A升级版", "2周")), List.of(
                actionWithKey("k3", "新增培训C", "4周")));

        Map<String, Object> diff = guard.computeDiff(oldDraft, newDraft);
        assertThat(diff.get("addedCount")).isEqualTo(1);
        assertThat(diff.get("removedCount")).isEqualTo(1);
        assertThat(diff.get("modifiedCount")).isEqualTo(1);

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> changes = (List<Map<String, Object>>) diff.get("changes");
        assertThat(changes).hasSize(3);
        Map<String, Object> modify = changes.stream()
                .filter(c -> "MODIFY".equals(c.get("action"))).findFirst().orElseThrow();
        assertThat(modify.get("actionKey")).isEqualTo("k1");
        assertThat(modify.get("fields")).isEqualTo(List.of("title"));
    }

    @Test
    void computeDiffReturnsZeroCountsForUnchangedDraft() {
        Map<String, Object> draft = draftWith(List.of(actionWithKey("k1", "培训A", "2周")), List.of());
        Map<String, Object> diff = guard.computeDiff(draft, draft);
        assertThat(diff.get("addedCount")).isEqualTo(0);
        assertThat(diff.get("removedCount")).isEqualTo(0);
        assertThat(diff.get("modifiedCount")).isEqualTo(0);
    }

    @Test
    @SuppressWarnings("unchecked")
    void aiDraftRoundTripThroughManualNormalizationWithoutEditsProducesZeroDiff() {
        List<Map<String, Object>> aiInput = List.of(stage("SHORT_TERM", List.of(
                action("M-TRN-1", "TRAINING", "SHORT_TERM", "财务建模训练", List.of(Map.of("type", "EVAL", "id", "EVAL:10")))
        )));
        GuardOutcome aiOut = guard.guardAiStages(aiInput, candidates(), allowedRefs(),
                List.of("只能做"), "LOCAL_ONLY", "SUFFICIENT", 300L, Map.of());
        Map<String, Object> aiDraftObj = new LinkedHashMap<>();
        aiDraftObj.put("outcomeType", "DRAFT");
        aiDraftObj.put("stages", aiOut.validStages());

        // 模拟落库 JSONB 后再读取反序列化
        Map<String, Object> fromDb = DevJson.mapFromJson(DevJson.toJson(aiDraftObj));
        ManualDraftResult manual = guard.normalizeManualDraft(fromDb, 300L, List.of("只能做"), "LOCAL_ONLY");
        Map<String, Object> diff = guard.computeDiff(fromDb, manual.draftObj());

        assertThat(diff.get("addedCount")).isEqualTo(0);
        assertThat(diff.get("removedCount")).isEqualTo(0);
        assertThat(diff.get("modifiedCount")).isEqualTo(0);
        assertThat((List<?>) diff.get("changes")).isEmpty();
    }

    private static Map<String, Object> actionWithKey(String key, String title, String duration) {
        Map<String, Object> a = new LinkedHashMap<>();
        a.put("actionKey", key);
        a.put("stage", "SHORT_TERM");
        a.put("actionType", "TRAINING");
        a.put("measureId", "M1");
        a.put("isCustom", false);
        a.put("title", title);
        a.put("durationHint", duration);
        a.put("evidenceRefs", List.of(Map.of("id", "EVAL:10")));
        return a;
    }

    private static Map<String, Object> draftWith(List<Map<String, Object>> shortActions,
                                                 List<Map<String, Object>> midActions) {
        Map<String, Object> d = new LinkedHashMap<>();
        d.put("outcomeType", "DRAFT");
        d.put("stages", List.of(stage("SHORT_TERM", shortActions), stage("MID_TERM", midActions)));
        return d;
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> extractStages(Map<String, Object> draft) {
        return (List<Map<String, Object>>) draft.get("stages");
    }

    @Test
    void partialDraftCapsAiAndHumanEvidenceButPreservesLow() {
        var high = action("M-TRN-1", "TRAINING", "SHORT_TERM", "模拟课程", List.of(Map.of("id", "EVAL:10")));
        high.put("evidenceLevel", "HIGH");
        var low = new LinkedHashMap<>(high);
        low.put("evidenceLevel", "LOW");
        var stages = List.of(stage("SHORT_TERM", List.of(high, low)));
        var ai = guard.guardAiStages(stages, candidates(), allowedRefs(), List.of(),
                "NO_ROTATION", "PARTIAL", 1L, Map.of());
        assertThat(collectActions(ai.validStages())).extracting(a -> a.get("evidenceLevel"))
                .containsExactly("MEDIUM", "LOW");
        assertThat(collectActions(ai.validStages())).allMatch(a -> a.get("rationale").toString().contains("待核实"));
        var manual = guard.normalizeManualDraft(Map.of("stages", stages), 1L, List.of(), "NO_ROTATION", "PARTIAL");
        assertThat(manual.warnings()).anyMatch(w -> w.contains("证据强度"));
        assertThat(DevJson.toJson(manual.draftObj())).contains("MEDIUM", "LOW").doesNotContain("HIGH");
        assertThat(high.get("evidenceLevel")).isEqualTo("HIGH");
    }
}
