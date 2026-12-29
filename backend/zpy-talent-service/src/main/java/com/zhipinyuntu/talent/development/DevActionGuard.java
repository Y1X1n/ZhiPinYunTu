package com.zhipinyuntu.talent.development;

import com.zhipinyuntu.common.error.BizException;
import com.zhipinyuntu.common.error.CommonErrorCode;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;

/**
 * 发展建议措施守卫与草稿差异计算。
 *
 * <p>AI 回调二次守卫（严格白名单）：候选 measureId、allowedRefIds、actionType/stage 枚举、
 * NO_ROTATION 限制与反标签禁词过滤，剔除项计入 droppedItems。<br>
 * 人工编辑守卫（尊重管理者编辑权）：允许 isCustom=true 且 title/actionDetail 非空的 measureId=null 条目；
 * 对绝对化标签词只产生 warnings 提醒，不阻断保存。</p>
 */
@Component
public class DevActionGuard {

    private static final Set<String> LEVELS = Set.of("HIGH", "MEDIUM", "LOW");
    private static final List<Pattern> ABSOLUTE_PATTERNS = DevConstants.ABSOLUTE_LABEL_REGEX.stream()
            .map(Pattern::compile)
            .toList();

    public record GuardOutcome(
            List<Map<String, Object>> validStages,
            int totalItems,
            int droppedItems,
            List<String> warnings,
            List<Map<String, Object>> droppedDetails) {
    }

    public record ManualDraftResult(Map<String, Object> draftObj, List<String> warnings, List<Map<String,String>> issues) {
    }

    // ------------------------------------------------------------------ AI 二次守卫

    public GuardOutcome guardAiStages(Object rawStagesObj,
                                      List<Map<String, Object>> candidateMeasures,
                                      List<String> allowedRefIds,
                                      List<String> forbiddenPhrases,
                                      String rotationScope,
                                      String overallEvidenceLevel,
                                      long planId,
                                      Map<String, String> refLabels) {
        List<Object> rawStages = DevJson.asList(rawStagesObj);
        if (rawStages == null && rawStagesObj instanceof Map<?, ?> sm) {
            rawStages = DevJson.asList(sm.get("stages"));
        }

        Map<String, Map<String, Object>> candidateById = new LinkedHashMap<>();
        if (candidateMeasures != null) {
            for (Map<String, Object> cm : candidateMeasures) {
                String mid = DevJson.str(cm.get("measureId"));
                if (mid != null) {
                    candidateById.putIfAbsent(mid, cm);
                }
            }
        }
        Set<String> allowedSet = new LinkedHashSet<>();
        if (allowedRefIds != null) {
            for (Object r : allowedRefIds) {
                String s = r == null ? null : String.valueOf(r).trim();
                if (s != null && !s.isEmpty()) {
                    allowedSet.add(s);
                }
            }
        }
        List<String> phrases = (forbiddenPhrases == null || forbiddenPhrases.isEmpty())
                ? DevConstants.DEFAULT_FORBIDDEN_PHRASES
                : forbiddenPhrases;

        Map<String, List<Map<String, Object>>> byStage = newStageBuckets();
        Set<String> usedActionKeys = new HashSet<>();
        List<String> warnings = new ArrayList<>();
        List<Map<String, Object>> droppedDetails = new ArrayList<>();
        int totalItems = 0;
        int droppedItems = 0;
        int seq = 1;

        if (rawStages != null) {
            for (Object so : rawStages) {
                Map<String, Object> stageMap = DevJson.asMap(so);
                if (stageMap == null) {
                    continue;
                }
                String parentStage = DevJson.str(stageMap.get("stage"));
                List<Object> actions = DevJson.asList(stageMap.get("actions"));
                if (actions == null) {
                    continue;
                }
                for (Object ao : actions) {
                    totalItems++;
                    Map<String, Object> a = DevJson.asMap(ao);
                    if (a == null) {
                        droppedItems++;
                        recordDrop(droppedDetails, warnings, null, "措施条目不是合法对象结构");
                        continue;
                    }
                    String actionKeyPreview = DevJson.str(a.get("actionKey"));

                    if (DevJson.boolOr(a.get("isCustom"), false)) {
                        droppedItems++;
                        recordDrop(droppedDetails, warnings, actionKeyPreview, "AI 返回自定义措施（isCustom=true），不在体系内候选措施库白名单");
                        continue;
                    }

                    String measureId = DevJson.str(a.get("measureId"));
                    Map<String, Object> candidate = measureId == null ? null : candidateById.get(measureId);
                    if (measureId == null || candidate == null) {
                        droppedItems++;
                        recordDrop(droppedDetails, warnings, actionKeyPreview, "measureId 不在锁定候选措施 candidateMeasures 内");
                        continue;
                    }

                    String actionType = DevJson.str(a.get("actionType"));
                    if (actionType == null || !DevConstants.ACTION_TYPES.contains(actionType)) {
                        droppedItems++;
                        recordDrop(droppedDetails, warnings, actionKeyPreview, "actionType 不属于 4 类合法发展方式枚举");
                        continue;
                    }

                    String stage = DevJson.str(a.get("stage"));
                    if (stage == null || !DevConstants.STAGE_LABELS.containsKey(stage)) {
                        stage = parentStage != null && DevConstants.STAGE_LABELS.containsKey(parentStage)
                                ? parentStage : null;
                    }
                    if (stage == null) {
                        droppedItems++;
                        recordDrop(droppedDetails, warnings, actionKeyPreview, "stage 不属于 SHORT_TERM/MID_TERM/LONG_TERM");
                        continue;
                    }

                    if ("NO_ROTATION".equals(rotationScope) && "ROTATION".equals(actionType)) {
                        droppedItems++;
                        recordDrop(droppedDetails, warnings, actionKeyPreview, "本人意愿明确选择 NO_ROTATION，剔除轮岗类建议");
                        continue;
                    }

                    String title = DevJson.str(a.get("title"));
                    if (title == null) {
                        title = DevJson.str(candidate.get("title"));
                    }
                    if (title == null) {
                        title = measureId;
                    }
                    String rationale = DevJson.strOrEmpty(a.get("rationale"));
                    String actionDetail = DevJson.str(a.get("actionDetail"));
                    if (actionDetail == null) {
                        actionDetail = DevJson.strOrEmpty(candidate.get("content"));
                    }

                    String labelHit = findMatchedLabelRule(title + "\n" + rationale + "\n" + actionDetail, phrases);
                    if (labelHit != null) {
                        droppedItems++;
                        recordDrop(droppedDetails, warnings, actionKeyPreview,
                                "命中反标签/绝对化禁词规则「" + labelHit + "」");
                        continue;
                    }

                    List<Map<String, Object>> validRefs = filterEvidenceRefs(a.get("evidenceRefs"), allowedSet, refLabels);
                    if (validRefs.isEmpty()) {
                        droppedItems++;
                        recordDrop(droppedDetails, warnings, actionKeyPreview,
                                "evidenceRefs 为空或全部不在冻结证据快照 allowedRefIds 内");
                        continue;
                    }

                    String actionKey = DevJson.str(a.get("actionKey"));
                    if (actionKey == null) {
                        actionKey = "act-" + planId + "-" + (seq++);
                    }
                    actionKey = uniqueKey(actionKey, usedActionKeys);

                    if (rationale.isBlank()) {
                        rationale = "结合已确认的正式评价证据与本人发展意愿，当前证据下建议优先尝试「" + title + "」。";
                    }
                    List<String> prerequisites = a.get("prerequisites") != null
                            ? DevJson.stringList(a.get("prerequisites"))
                            : DevJson.stringList(candidate.get("prerequisites"));
                    String durationHint = DevJson.str(a.get("durationHint"));
                    if (durationHint == null) {
                        durationHint = DevJson.str(candidate.get("suggestedDuration"));
                    }
                    if (durationHint == null) {
                        durationHint = defaultDurationForStage(stage);
                    }
                    String reviewMilestone = DevJson.str(a.get("reviewMilestone"));
                    if (reviewMilestone == null) {
                        reviewMilestone = DevJson.str(candidate.get("reviewCadence"));
                    }
                    if (reviewMilestone == null) {
                        reviewMilestone = "双周复盘";
                    }
                    String evidenceLevel = DevJson.str(a.get("evidenceLevel"));
                    if (evidenceLevel == null || !LEVELS.contains(evidenceLevel)) {
                        evidenceLevel = "PARTIAL".equals(overallEvidenceLevel) ? "MEDIUM"
                                : ("SUFFICIENT".equals(overallEvidenceLevel) ? "HIGH" : "MEDIUM");
                    }
                    if ("PARTIAL".equals(overallEvidenceLevel)) {
                        if ("HIGH".equals(evidenceLevel)) {
                            evidenceLevel = "MEDIUM";
                            warnings.add("部分证据不足，单条措施的证据强度已从高调整为中");
                        }
                        if (!rationale.contains("待核实")) rationale = "部分依据待核实。" + rationale;
                    }
                    String expectedOutcome = DevJson.str(a.get("expectedOutcome"));
                    if (expectedOutcome == null) {
                        expectedOutcome = "形成可观察、可复盘的工作产出或学习成果";
                    }
                    String riskNote = DevJson.str(a.get("riskNote"));
                    if (riskNote == null) {
                        riskNote = "AI 辅助建议草稿，须经管理者核实与本人沟通确认，不构成岗位、职级或薪酬调整决定";
                    }

                    Map<String, Object> normalized = new LinkedHashMap<>();
                    normalized.put("actionKey", actionKey);
                    normalized.put("stage", stage);
                    normalized.put("actionType", actionType);
                    normalized.put("measureId", measureId);
                    normalized.put("isCustom", false);
                    normalized.put("title", title);
                    normalized.put("rationale", rationale);
                    normalized.put("evidenceRefs", validRefs);
                    normalized.put("actionDetail", actionDetail);
                    normalized.put("expectedOutcome", expectedOutcome);
                    normalized.put("prerequisites", prerequisites);
                    normalized.put("durationHint", durationHint);
                    normalized.put("reviewMilestone", reviewMilestone);
                    normalized.put("evidenceLevel", evidenceLevel);
                    normalized.put("riskNote", riskNote);

                    byStage.get(stage).add(normalized);
                }
            }
        }

        List<Map<String, Object>> validStages = buildStageList(byStage);
        return new GuardOutcome(validStages, totalItems, droppedItems,
                distinct(warnings), droppedDetails);
    }

    private static void recordDrop(List<Map<String, Object>> droppedDetails, List<String> warnings,
                                   String actionKey, String reason) {
        Map<String, Object> d = new LinkedHashMap<>();
        d.put("actionKey", actionKey);
        d.put("reason", reason);
        droppedDetails.add(d);
        warnings.add("Java 二次守卫剔除措施" + (actionKey == null ? "" : "(" + actionKey + ")") + "：" + reason);
    }

    private static String uniqueKey(String candidate, Set<String> used) {
        String base = candidate;
        int suffix = 2;
        while (!used.add(candidate)) {
            candidate = base + "-" + (suffix++);
        }
        return candidate;
    }

    private static List<Map<String, Object>> filterEvidenceRefs(Object refsObj,
                                                                 Set<String> allowedSet,
                                                                 Map<String, String> refLabels) {
        List<Object> rawRefs = DevJson.asList(refsObj);
        List<Map<String, Object>> out = new ArrayList<>();
        if (rawRefs == null || rawRefs.isEmpty()) {
            return out;
        }
        Set<String> seenIds = new HashSet<>();
        for (Object ro : rawRefs) {
            String rawId = null;
            String typeHint = null;
            String label = null;
            if (ro instanceof String s) {
                rawId = s.trim();
            } else {
                Map<String, Object> rm = DevJson.asMap(ro);
                if (rm == null) {
                    continue;
                }
                Object idObj = rm.get("id") != null ? rm.get("id") : rm.get("refId");
                rawId = idObj == null ? null : String.valueOf(idObj).trim();
                typeHint = DevJson.str(rm.get("type"));
                label = DevJson.str(rm.get("label"));
            }
            if (rawId == null || rawId.isEmpty()) {
                continue;
            }
            String canonical = null;
            if (allowedSet.contains(rawId)) {
                canonical = rawId;
            } else if (!rawId.contains(":") && typeHint != null) {
                String typed = typeHint.toUpperCase() + ":" + rawId;
                if (allowedSet.contains(typed)) {
                    canonical = typed;
                }
            }
            if (canonical == null || !seenIds.add(canonical)) {
                continue;
            }
            String type = canonical.contains(":") ? canonical.substring(0, canonical.indexOf(':'))
                    : (typeHint != null ? typeHint.toUpperCase() : "REF");
            if (label == null && refLabels != null) {
                label = refLabels.get(canonical);
            }
            if (label == null) {
                label = canonical;
            }
            Map<String, Object> ref = new LinkedHashMap<>();
            ref.put("type", type);
            ref.put("id", canonical);
            ref.put("label", label);
            out.add(ref);
        }
        return out;
    }

    // ------------------------------------------------------------------ 人工编辑规范化

    public ManualDraftResult normalizeManualDraft(Map<String, Object> currentDraft, long planId,
                                                  List<String> forbiddenPhrases,
                                                  String rotationScope) {
        return normalizeManualDraft(currentDraft, planId, forbiddenPhrases, rotationScope, null);
    }

    public ManualDraftResult normalizeManualDraft(Map<String, Object> currentDraft, long planId,
                                                  List<String> forbiddenPhrases, String rotationScope,
                                                  String overallLevel) {
        return normalizeManualDraft(currentDraft, planId, forbiddenPhrases, rotationScope, overallLevel, null, false);
    }

    public ManualDraftResult normalizeManualDraft(Map<String, Object> currentDraft, long planId,
                                                  List<String> forbiddenPhrases, String rotationScope,
                                                  String overallLevel, FrozenEvidence index, boolean confirm) {
        List<Map<String,String>> issues = new ArrayList<>();
        Map<String, List<Map<String, Object>>> byStage = newStageBuckets();
        Set<String> usedKeys = new HashSet<>();
        Set<String> warnings = new LinkedHashSet<>();
        int seq = 1;

        List<Map<String, Object>> rawActions = new ArrayList<>();
        if (currentDraft != null) {
            List<Object> stages = DevJson.asList(currentDraft.get("stages"));
            if (stages != null) {
                for (Object so : stages) {
                    Map<String, Object> sm = DevJson.asMap(so);
                    if (sm == null) {
                        continue;
                    }
                    String parentStage = DevJson.str(sm.get("stage"));
                    List<Object> actions = DevJson.asList(sm.get("actions"));
                    if (actions == null) {
                        continue;
                    }
                    for (Object ao : actions) {
                        Map<String, Object> a = DevJson.asMap(ao);
                        if (a != null) {
                            rawActions.add(withParentStage(a, parentStage));
                        }
                    }
                }
            }
            List<Object> flatActions = DevJson.asList(currentDraft.get("actions"));
            if (flatActions != null && rawActions.isEmpty()) {
                for (Object ao : flatActions) {
                    Map<String, Object> a = DevJson.asMap(ao);
                    if (a != null) {
                        rawActions.add(withParentStage(a, DevJson.str(a.get("stage"))));
                    }
                }
            }
        }

        for (Map<String, Object> a : rawActions) {
            boolean isCustom = DevJson.boolOr(a.get("isCustom"), false);
            String title = DevJson.str(a.get("title"));
            if (title == null) {
                throw new BizException(CommonErrorCode.PARAM_INVALID, "措施标题 title 不能为空");
            }
            String actionDetail = DevJson.strOrEmpty(a.get("actionDetail"));
            if (isCustom && actionDetail.isBlank()) {
                throw new BizException(CommonErrorCode.PARAM_INVALID, "自定义措施须填写具体做法 actionDetail");
            }
            String measureId = DevJson.str(a.get("measureId"));
            if (!isCustom && measureId == null && (index == null || confirm)) {
                throw new BizException(CommonErrorCode.PARAM_INVALID,
                        "非自定义措施须关联措施库 measureId；临时自定义措施请设置 isCustom=true 并填写标题与做法");
            }

            String actionType = DevJson.str(a.get("actionType"));
            if (actionType == null || !DevConstants.ACTION_TYPES.contains(actionType)) {
                actionType = "TRAINING";
            }
            String stage = DevJson.str(a.get("stage"));
            if (stage == null || !DevConstants.STAGE_LABELS.containsKey(stage)) {
                String ps = DevJson.str(a.get("_parentStage"));
                stage = ps != null && DevConstants.STAGE_LABELS.containsKey(ps) ? ps : "SHORT_TERM";
            }

            List<Map<String, Object>> evidenceRefs = normalizeManualRefs(a.get("evidenceRefs"));
            List<String> prerequisites = DevJson.stringList(a.get("prerequisites"));
            String actionKey = DevJson.str(a.get("actionKey"));
            if (actionKey == null) {
                actionKey = "act-" + planId + "-" + (seq++);
            }
            actionKey = uniqueKey(actionKey, usedKeys);

            String rationale = DevJson.strOrEmpty(a.get("rationale"));
            String expectedOutcome = DevJson.str(a.get("expectedOutcome"));
            String durationHint = DevJson.str(a.get("durationHint"));
            if (durationHint == null) {
                durationHint = defaultDurationForStage(stage);
            }
            String reviewMilestone = DevJson.str(a.get("reviewMilestone"));
            if (reviewMilestone == null) {
                reviewMilestone = "";
            }
            String evidenceLevel = DevJson.str(a.get("evidenceLevel"));
            if (evidenceLevel == null || !LEVELS.contains(evidenceLevel)) {
                evidenceLevel = "MEDIUM";
            }
            if ("PARTIAL".equals(overallLevel) && "HIGH".equals(evidenceLevel)) {
                evidenceLevel = "MEDIUM";
                warnings.add("部分证据不足，单条措施的证据强度已从高调整为中");
            }
            String riskNote = DevJson.str(a.get("riskNote"));

            String labelHit = findMatchedLabelRule(title + "\n" + rationale + "\n" + actionDetail, forbiddenPhrases);
            if (labelHit != null) {
                warnings.add("措施「" + title + "」检测到绝对化标签表述（命中「" + labelHit
                        + "」），建议改为具体行为描述（仅提醒，不阻断保存）");
            }
            if ("NO_ROTATION".equals(rotationScope) && "ROTATION".equals(actionType)) {
                warnings.add("本人意愿当前选择 NO_ROTATION，措施「" + title + "」涉及轮岗，建议先与本人沟通确认");
            }
            if (evidenceRefs.isEmpty()) {
                warnings.add("措施「" + title + "」未填写 evidenceRefs 依据引用，建议补充证据来源（不阻断保存）");
            }

            Map<String, Object> normalized = new LinkedHashMap<>();
            normalized.put("actionKey", actionKey);
            normalized.put("stage", stage);
            normalized.put("actionType", actionType);
            normalized.put("measureId", measureId);
            normalized.put("isCustom", isCustom);
            normalized.put("title", title);
            normalized.put("rationale", rationale);
            if (index != null) {
                List<Map<String,Object>> canonical = new ArrayList<>();
                List<Object> rawRefs = DevJson.asList(a.get("evidenceRefs"));
                if (a.get("evidenceRefs") != null && (rawRefs == null || rawRefs.size() != evidenceRefs.size())) {
                    throw new BizException(CommonErrorCode.PARAM_INVALID, "依据引用格式无效，请重新选择");
                }
                if (!isCustom && index.measure(measureId) == null) {
                    issues.add(Map.of("actionKey", actionKey, "field","measureId","reason","措施不在本次措施库"));
                } else if (!isCustom) {
                    normalized.put("measureTitle",index.measure(measureId));
                }
                for (var ref : evidenceRefs) {
                    var locked = index.resolve(ref);
                    if (locked == null) {
                        issues.add(Map.of("actionKey",actionKey,"field","evidenceRefs","reason","引用超出本次证据，请重新选择"));
                        canonical.add(Map.of("id",ref.get("id"),"type",ref.get("type"),"label","来源待核"));
                    } else canonical.add(locked);
                }
                if (evidenceRefs.isEmpty()) {
                    if (isCustom && !rationale.isBlank()) normalized.put("manualUncited", true);
                    else issues.add(Map.of("actionKey",actionKey,"field","evidenceRefs","reason",
                            isCustom ? "人工补充须填写理由" : "措施须引用本次冻结证据"));
                }
                evidenceRefs = canonical;
            }
            normalized.put("evidenceRefs", evidenceRefs);
            normalized.put("actionDetail", actionDetail);
            normalized.put("expectedOutcome", expectedOutcome == null ? "" : expectedOutcome);
            normalized.put("prerequisites", prerequisites);
            normalized.put("durationHint", durationHint);
            normalized.put("reviewMilestone", reviewMilestone);
            normalized.put("evidenceLevel", evidenceLevel);
            normalized.put("riskNote", riskNote);

            byStage.get(stage).add(normalized);
        }

        Map<String, Object> draftObj = new LinkedHashMap<>();
        String outcomeType = currentDraft == null ? null : DevJson.str(currentDraft.get("outcomeType"));
        draftObj.put("outcomeType", outcomeType == null ? "DRAFT" : outcomeType);
        draftObj.put("stages", buildStageList(byStage));
        for (var issue : issues) {
            String message = issue.get("actionKey") + " " + issue.get("field") + " " + issue.get("reason");
            if (confirm) throw new BizException(CommonErrorCode.PARAM_INVALID, message);
            warnings.add(message);
        }
        return new ManualDraftResult(draftObj, new ArrayList<>(warnings), issues);
    }

    private static Map<String, Object> withParentStage(Map<String, Object> a, String parentStage) {
        Map<String, Object> copy = new LinkedHashMap<>(a);
        copy.put("_parentStage", parentStage);
        return copy;
    }

    private static List<Map<String, Object>> normalizeManualRefs(Object refsObj) {
        List<Object> raw = DevJson.asList(refsObj);
        List<Map<String, Object>> out = new ArrayList<>();
        if (raw == null) {
            return out;
        }
        for (Object ro : raw) {
            Map<String, Object> ref = new LinkedHashMap<>();
            if (ro instanceof String s && !s.isBlank()) {
                String id = s.trim();
                ref.put("type", id.contains(":") ? id.substring(0, id.indexOf(':')) : "REF");
                ref.put("id", id);
                ref.put("label", id);
                out.add(ref);
            } else {
                Map<String, Object> rm = DevJson.asMap(ro);
                if (rm == null) {
                    continue;
                }
                Object idObj = rm.get("id") != null ? rm.get("id") : rm.get("refId");
                String id = idObj == null ? null : String.valueOf(idObj);
                if (id == null || id.isBlank()) {
                    continue;
                }
                String type = DevJson.str(rm.get("type"));
                if (type == null) {
                    type = id.contains(":") ? id.substring(0, id.indexOf(':')) : "REF";
                }
                ref.put("type", type);
                ref.put("id", id);
                ref.put("label", DevJson.str(rm.get("label")) != null ? DevJson.str(rm.get("label")) : id);
                out.add(ref);
            }
        }
        return out;
    }

    // ------------------------------------------------------------------ diffSummary

    public Map<String, Object> computeDiff(Map<String, Object> oldDraft, Map<String, Object> newDraft) {
        Map<String, Map<String, Object>> oldFlat = flattenByActionKey(oldDraft);
        Map<String, Map<String, Object>> newFlat = flattenByActionKey(newDraft);

        List<Map<String, Object>> changes = new ArrayList<>();
        int added = 0;
        int removed = 0;
        int modified = 0;

        for (Map.Entry<String, Map<String, Object>> e : newFlat.entrySet()) {
            if (!oldFlat.containsKey(e.getKey())) {
                added++;
                changes.add(changeItem(e.getKey(), "ADD", fieldNamesOf(e.getValue())));
            }
        }
        for (Map.Entry<String, Map<String, Object>> e : oldFlat.entrySet()) {
            if (!newFlat.containsKey(e.getKey())) {
                removed++;
                changes.add(changeItem(e.getKey(), "REMOVE", fieldNamesOf(e.getValue())));
            }
        }
        for (Map.Entry<String, Map<String, Object>> e : oldFlat.entrySet()) {
            Map<String, Object> oldA = e.getValue();
            Map<String, Object> newA = newFlat.get(e.getKey());
            if (newA == null) {
                continue;
            }
            Set<String> allFields = new TreeSet<>();
            allFields.addAll(oldA.keySet());
            allFields.addAll(newA.keySet());
            List<String> changedFields = new ArrayList<>();
            for (String f : allFields) {
                if ("actionKey".equals(f)) {
                    continue;
                }
                if (!deepEquals(oldA.get(f), newA.get(f))) {
                    changedFields.add(f);
                }
            }
            if (!changedFields.isEmpty()) {
                modified++;
                changes.add(changeItem(e.getKey(), "MODIFY", changedFields));
            }
        }

        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("addedCount", added);
        summary.put("removedCount", removed);
        summary.put("modifiedCount", modified);
        summary.put("changes", changes);
        return summary;
    }

    public static Map<String, Object> emptyDiffSummary() {
        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("addedCount", 0);
        summary.put("removedCount", 0);
        summary.put("modifiedCount", 0);
        summary.put("changes", List.of());
        return summary;
    }

    private static Map<String, Object> changeItem(String actionKey, String action, List<String> fields) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("actionKey", actionKey);
        m.put("action", action);
        m.put("fields", fields);
        return m;
    }

    private static List<String> fieldNamesOf(Map<String, Object> action) {
        List<String> fields = new ArrayList<>();
        for (String k : new TreeSet<>(action.keySet())) {
            if (!"actionKey".equals(k)) {
                fields.add(k);
            }
        }
        return fields;
    }

    private static Map<String, Map<String, Object>> flattenByActionKey(Map<String, Object> draft) {
        Map<String, Map<String, Object>> flat = new LinkedHashMap<>();
        if (draft == null) {
            return flat;
        }
        List<Object> stages = DevJson.asList(draft.get("stages"));
        if (stages != null) {
            for (Object so : stages) {
                Map<String, Object> sm = DevJson.asMap(so);
                if (sm == null) {
                    continue;
                }
                List<Object> actions = DevJson.asList(sm.get("actions"));
                if (actions == null) {
                    continue;
                }
                for (Object ao : actions) {
                    Map<String, Object> a = DevJson.asMap(ao);
                    if (a == null) {
                        continue;
                    }
                    String key = DevJson.str(a.get("actionKey"));
                    if (key != null) {
                        flat.putIfAbsent(key, a);
                    }
                }
            }
        }
        if (flat.isEmpty()) {
            List<Object> flatActions = DevJson.asList(draft.get("actions"));
            if (flatActions != null) {
                int idx = 0;
                for (Object ao : flatActions) {
                    Map<String, Object> a = DevJson.asMap(ao);
                    if (a != null) {
                        String key = DevJson.str(a.get("actionKey"));
                        flat.putIfAbsent(key != null ? key : "legacy-" + idx, a);
                    }
                    idx++;
                }
            }
        }
        return flat;
    }

    private static boolean deepEquals(Object a, Object b) {
        if (a == b) {
            return true;
        }
        if (a == null || b == null) {
            return false;
        }
        if (a instanceof Number na && b instanceof Number nb) {
            try {
                return new BigDecimal(na.toString()).compareTo(new BigDecimal(nb.toString())) == 0;
            } catch (NumberFormatException ex) {
                return Objects.equals(a, b);
            }
        }
        if (a instanceof Map<?, ?> ma && b instanceof Map<?, ?> mb) {
            if (ma.size() != mb.size()) {
                return false;
            }
            for (Map.Entry<?, ?> e : ma.entrySet()) {
                if (!mb.containsKey(e.getKey()) || !deepEquals(e.getValue(), mb.get(e.getKey()))) {
                    return false;
                }
            }
            return true;
        }
        if (a instanceof List<?> la && b instanceof List<?> lb) {
            if (la.size() != lb.size()) {
                return false;
            }
            for (int i = 0; i < la.size(); i++) {
                if (!deepEquals(la.get(i), lb.get(i))) {
                    return false;
                }
            }
            return true;
        }
        return Objects.equals(a, b);
    }

    // ------------------------------------------------------------------ 反标签匹配

    /**
     * 检查文本是否命中禁词子串或绝对化断语正则，命中返回命中的词/规则，未命中返回 null。
     */
    public String findMatchedLabelRule(String text, List<String> phrases) {
        if (text == null || text.isBlank()) {
            return null;
        }
        if (phrases != null) {
            for (String p : phrases) {
                if (p != null && !p.isBlank() && text.contains(p)) {
                    return p;
                }
            }
        }
        for (Pattern p : ABSOLUTE_PATTERNS) {
            var matcher = p.matcher(text);
            if (matcher.find()) {
                return matcher.group();
            }
        }
        return null;
    }

    private static Map<String, List<Map<String, Object>>> newStageBuckets() {
        Map<String, List<Map<String, Object>>> m = new LinkedHashMap<>();
        for (String s : DevConstants.STAGE_ORDER) {
            m.put(s, new ArrayList<>());
        }
        return m;
    }

    private static List<Map<String, Object>> buildStageList(Map<String, List<Map<String, Object>>> byStage) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (String code : DevConstants.STAGE_ORDER) {
            Map<String, Object> stage = new LinkedHashMap<>();
            stage.put("stage", code);
            stage.put("stageLabel", DevConstants.stageLabel(code));
            stage.put("actions", byStage.getOrDefault(code, List.of()));
            out.add(stage);
        }
        return out;
    }

    private static String defaultDurationForStage(String stage) {
        return switch (stage) {
            case "SHORT_TERM" -> "0–3 个月";
            case "MID_TERM" -> "3–12 个月";
            default -> "1–3 年";
        };
    }

    private static List<String> distinct(List<String> list) {
        return new ArrayList<>(new LinkedHashSet<>(list));
    }
}
