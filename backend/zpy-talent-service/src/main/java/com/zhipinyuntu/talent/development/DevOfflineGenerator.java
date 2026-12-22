package com.zhipinyuntu.talent.development;

import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * TALENT_OFFLINE_RULE_MODE=true 时的本地确定性规则草稿/补充提纲生成器。
 *
 * <p>不调用外部 LLM，不编造措施库外课程编号：仅从冻结快照 candidateMeasures 中筛选，
 * 引用严格取自快照 refId，并打上 model="OFFLINE_RULE_ENGINE"。</p>
 */
@Component
public class DevOfflineGenerator {

    public Map<String, Object> generate(long planId, Map<String, Object> snapshot) {
        Map<String, Object> assessment = DevJson.asMap(snapshot.get("evidenceAssessment"));
        String level = assessment != null && DevJson.str(assessment.get("level")) != null
                ? DevJson.str(assessment.get("level")) : "INSUFFICIENT";

        List<Object> missingRaw = assessment == null ? null : DevJson.asList(assessment.get("missingItems"));
        List<Object> missingItems = missingRaw == null ? List.of() : new ArrayList<>(missingRaw);
        List<Map<String, Object>> guide = buildDiscussionGuide(missingItems);

        Map<String, Object> result = new LinkedHashMap<>();
        if ("INSUFFICIENT".equals(level)) {
            result.put("outcomeType", "NEED_MORE_EVIDENCE");
            result.put("stages", List.of());
            result.put("missingEvidence", missingItems);
            result.put("discussionGuide", guide);
            result.put("model", "OFFLINE_RULE_ENGINE");
            result.put("promptVersion", "OFFLINE-RULE:v1");
            return result;
        }

        List<Object> candidateRaw = DevJson.asList(snapshot.get("candidateMeasures"));
        Map<String, Object> wish = DevJson.asMap(snapshot.get("wish"));
        String rotationScope = wish != null ? DevJson.str(wish.get("rotationScope")) : null;

        List<Object> compRaw = DevJson.asList(snapshot.get("competencyRequirements"));
        Set<String> compDims = new LinkedHashSet<>();
        if (compRaw != null) {
            for (Object co : compRaw) {
                Map<String, Object> cm = DevJson.asMap(co);
                String dc = cm == null ? null : DevJson.str(cm.get("dimensionCode"));
                if (dc != null) {
                    compDims.add(dc);
                }
            }
        }

        Map<String, Object> targetPosition = DevJson.asMap(snapshot.get("targetPosition"));
        String targetFamily = targetPosition != null ? DevJson.str(targetPosition.get("jobFamily")) : null;

        List<Map<String, Object>> scored = new ArrayList<>();
        if (candidateRaw != null) {
            for (Object co : candidateRaw) {
                Map<String, Object> cm = DevJson.asMap(co);
                if (cm == null || DevJson.str(cm.get("measureId")) == null) {
                    continue;
                }
                String at = DevJson.str(cm.get("actionType"));
                if ("ROTATION".equals(at) && "NO_ROTATION".equals(rotationScope)) {
                    continue;
                }
                int score = 0;
                List<String> dims = DevJson.stringList(cm.get("targetDimensions"));
                for (String d : dims) {
                    if (compDims.contains(d)) {
                        score += 4;
                        break;
                    }
                }
                if (dims.isEmpty()) {
                    score += 1;
                }
                List<String> families = DevJson.stringList(cm.get("applicableJobFamilies"));
                String jobFamily = DevJson.str(cm.get("jobFamily"));
                if (families.isEmpty() || (targetFamily != null && families.contains(targetFamily))
                        || (targetFamily != null && targetFamily.equals(jobFamily))) {
                    score += 2;
                }
                Map<String, Object> copy = new LinkedHashMap<>(cm);
                copy.put("_score", score);
                scored.add(copy);
            }
        }
        scored.sort(Comparator.comparingInt((Map<String, Object> m) -> (Integer) m.get("_score")).reversed()
                .thenComparing(m -> String.valueOf(m.get("measureId"))));

        int maxPick = Math.min(scored.size(), 6);
        List<String> stagesOrder = DevConstants.STAGE_ORDER;
        List<Map<String, Object>> rawActions = new ArrayList<>();
        for (int i = 0; i < maxPick; i++) {
            Map<String, Object> cm = scored.get(i);
            String stage = stagesOrder.get(i % stagesOrder.size());
            String mid = DevJson.str(cm.get("measureId"));
            String at = DevJson.str(cm.get("actionType"));
            if (at == null || !DevConstants.ACTION_TYPES.contains(at)) {
                at = "TRAINING";
            }
            String title = DevJson.str(cm.get("title")) != null ? DevJson.str(cm.get("title")) : mid;

            List<Map<String, Object>> refs = buildRefsForMeasure(snapshot, cm, at);

            String direction = wish != null && DevJson.str(wish.get("targetDirection")) != null
                    ? DevJson.str(wish.get("targetDirection"))
                    : (targetPosition != null && DevJson.str(targetPosition.get("positionName")) != null
                            ? DevJson.str(targetPosition.get("positionName")) : "意向发展方向");

            List<Object> evals = DevJson.asList(snapshot.get("officialEvaluations"));
            String latestPeriod = "近期已审批周期";
            if (evals != null && !evals.isEmpty()) {
                Map<String, Object> e0 = DevJson.asMap(evals.get(0));
                if (e0 != null && DevJson.str(e0.get("periodLabel")) != null) {
                    latestPeriod = DevJson.str(e0.get("periodLabel"));
                }
            }

            StringBuilder rationale = new StringBuilder();
            rationale.append("结合").append(latestPeriod).append("正式评价与本人发展方向（").append(direction)
                    .append("），在当前证据下建议优先尝试「").append(title).append("」。");
            if ("PARTIAL".equals(level)) {
                rationale.append("（部分证据不足，本条建议存在待核实假设，需在面谈中确认）");
            }
            if (wish != null && DevConstants.SOURCE_MANAGER_RECORDED.equals(wish.get("sourceType"))) {
                rationale.append("（意愿为管理者代录，需与本人核实确认）");
            }

            String content = DevJson.str(cm.get("content"));
            String detail = (content != null ? content : "围绕目标岗位能力要求开展「" + title + "」实践")
                    + "；具体执行步骤、协作资源与阶段交付物由管理者与员工面谈确认。";

            Map<String, Object> action = new LinkedHashMap<>();
            action.put("actionKey", "act-" + planId + "-" + (i + 1));
            action.put("stage", stage);
            action.put("actionType", at);
            action.put("measureId", mid);
            action.put("isCustom", false);
            action.put("title", title);
            action.put("rationale", rationale.toString());
            action.put("evidenceRefs", refs);
            action.put("actionDetail", detail);
            action.put("expectedOutcome", DevJson.str(cm.get("expectedOutcome")) != null
                    ? cm.get("expectedOutcome") : "形成可观察、可复盘的阶段产出或学习成果记录");
            action.put("prerequisites", DevJson.stringList(cm.get("prerequisites")));
            action.put("durationHint", defaultStageDuration(stage));
            action.put("reviewMilestone", "按「" + (DevJson.str(cm.get("reviewCadence")) != null
                    ? DevJson.str(cm.get("reviewCadence")) : "双周复盘") + "」节奏复盘进展并调整");
            action.put("evidenceLevel", "SUFFICIENT".equals(level) ? "MEDIUM" : "LOW");
            action.put("riskNote", "规则模板草稿建议，须经管理者核实与本人沟通后定稿，不构成人事调整决定");
            rawActions.add(action);
        }

        List<Map<String, Object>> stages = new ArrayList<>();
        for (String code : stagesOrder) {
            List<Map<String, Object>> inStage = new ArrayList<>();
            for (Map<String, Object> a : rawActions) {
                if (code.equals(a.get("stage"))) {
                    inStage.add(a);
                }
            }
            Map<String, Object> st = new LinkedHashMap<>();
            st.put("stage", code);
            st.put("stageLabel", DevConstants.stageLabel(code));
            st.put("actions", inStage);
            stages.add(st);
        }

        result.put("outcomeType", "DRAFT");
        result.put("stages", stages);
        result.put("missingEvidence", missingItems);
        result.put("discussionGuide", guide.subList(0, Math.min(2, guide.size())));
        result.put("model", "OFFLINE_RULE_ENGINE");
        result.put("promptVersion", "OFFLINE-RULE:v1");
        return result;
    }

    public static List<Map<String, Object>> buildDiscussionGuide(List<Object> missingItems) {
        List<Map<String, Object>> guide = new ArrayList<>();
        Set<String> seenCodes = new LinkedHashSet<>();
        if (missingItems != null) {
            for (Object mo : missingItems) {
                Map<String, Object> m = DevJson.asMap(mo);
                String code = m == null ? null : DevJson.str(m.get("code"));
                String codeKey = code == null ? "OTHER" : code;
                if (!seenCodes.add(codeKey)) {
                    continue;
                }
                if ("MISSING_OFFICIAL_EVAL".equals(code)) {
                    guide.add(guideItem(
                            "在正式评价尚未完成盘点审批前，您如何回顾近半年在核心职责上的关键产出与能力变化？",
                            "先了解员工自评与工作事实，同时提示管理者推进盘点审批以补齐正式评价快照"));
                } else if ("MISSING_PROJECT_EXP".equals(code)) {
                    guide.add(guideItem(
                            "过去一年您最有挑战或最有成就感的 1–2 个项目/关键任务是什么？您本人承担了什么角色、交付了什么成果？",
                            "通过 STAR 追问补充可核实的项目经历，后续由管理者在系统补录并标记核实"));
                } else if ("WISH_EXPIRED".equals(code) || "MISSING_WISH".equals(code)) {
                    guide.add(guideItem(
                            "未来 1–3 年您希望向哪个岗位方向或专业领域发展？哪些工作内容最能激发您的投入感？",
                            "当面确认员工真实发展意愿（当前意愿缺失、已撤回或已过期），再由本人在线提交"));
                } else if ("MISSING_COMPETENCY_STANDARD".equals(code)) {
                    guide.add(guideItem(
                            "您理解的目标岗位最重要的 3 项核心能力与行为要求是什么？您认为团队当前最看重哪些表现？",
                            "在知识库胜任标准完善前先对齐岗位期望，并提示 KB 管理员补充 COMPETENCY 条目"));
                }
            }
        }
        guide.add(guideItem(
                "在平衡日常工作的同时，您希望发展行动采用怎样的节奏？目前有哪些时间、资源或生活上的限制需要团队理解？",
                "识别现实约束条件（不追问婚育/健康等敏感隐私），确保建议节奏可执行"));
        guide.add(guideItem(
                "未来 3 个月您最愿意先尝试哪一项具体改变？希望用什么可观察的结果来检验进展？",
                "将讨论收敛到近期可落地的小步行动与双方认可的复盘标准"));
        return guide;
    }

    private static Map<String, Object> guideItem(String question, String purpose) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("question", question);
        m.put("purpose", purpose);
        return m;
    }

    private static List<Map<String, Object>> buildRefsForMeasure(Map<String, Object> snapshot,
                                                                  Map<String, Object> measure,
                                                                  String actionType) {
        Map<String, String> labelByRef = new HashMap<>();
        List<String> compRefIdsByDim = new ArrayList<>();
        Set<String> measureDims = new LinkedHashSet<>(DevJson.stringList(measure.get("targetDimensions")));

        List<Object> comps = DevJson.asList(snapshot.get("competencyRequirements"));
        List<String> allCompRefs = new ArrayList<>();
        if (comps != null) {
            for (Object co : comps) {
                Map<String, Object> cm = DevJson.asMap(co);
                if (cm == null) {
                    continue;
                }
                String itemCode = DevJson.str(cm.get("itemCode"));
                String refId = DevJson.str(cm.get("refId")) != null ? DevJson.str(cm.get("refId"))
                        : (itemCode != null ? "COMPETENCY:" + itemCode : null);
                if (refId == null) {
                    continue;
                }
                String title = DevJson.str(cm.get("title"));
                labelByRef.put(refId, title != null ? title : refId);
                allCompRefs.add(refId);
                String dim = DevJson.str(cm.get("dimensionCode"));
                if (dim != null && measureDims.contains(dim)) {
                    compRefIdsByDim.add(refId);
                }
            }
        }

        List<String> orderedIds = new ArrayList<>();
        for (String r : compRefIdsByDim) {
            orderedIds.add(r);
            if (orderedIds.size() >= 2) {
                break;
            }
        }
        if (orderedIds.isEmpty() && !allCompRefs.isEmpty()) {
            orderedIds.add(allCompRefs.get(0));
        }

        Map<String, Object> wish = DevJson.asMap(snapshot.get("wish"));
        if (wish != null) {
            String refId = DevJson.str(wish.get("refId")) != null ? DevJson.str(wish.get("refId"))
                    : (wish.get("wishId") != null ? "WISH:" + wish.get("wishId") : null);
            if (refId != null) {
                labelByRef.put(refId, "本人发展意愿");
                orderedIds.add(refId);
            }
        }

        List<Object> evals = DevJson.asList(snapshot.get("officialEvaluations"));
        if (evals != null && !evals.isEmpty()) {
            Map<String, Object> e0 = DevJson.asMap(evals.get(0));
            if (e0 != null) {
                String refId = DevJson.str(e0.get("refId")) != null ? DevJson.str(e0.get("refId"))
                        : (e0.get("evalId") != null ? "EVAL:" + e0.get("evalId") : null);
                if (refId != null) {
                    labelByRef.put(refId, (DevJson.str(e0.get("periodLabel")) != null
                            ? DevJson.str(e0.get("periodLabel")) : "") + " 正式评价");
                    orderedIds.add(refId);
                }
            }
        }

        if ("PROJECT_STRETCH".equals(actionType) || "ROTATION".equals(actionType)) {
            List<Object> projects = DevJson.asList(snapshot.get("projects"));
            if (projects != null && !projects.isEmpty()) {
                Map<String, Object> p0 = DevJson.asMap(projects.get(0));
                if (p0 != null) {
                    String refId = DevJson.str(p0.get("refId")) != null ? DevJson.str(p0.get("refId"))
                            : (p0.get("projectId") != null ? "PROJECT:" + p0.get("projectId") : null);
                    if (refId != null) {
                        labelByRef.put(refId, DevJson.str(p0.get("projectName")) != null
                                ? DevJson.str(p0.get("projectName")) : "已核实项目经历");
                        orderedIds.add(refId);
                    }
                }
            }
        }

        // 兜底：保证引用非空且全部来自 allowedRefIds
        List<String> allowed = DevJson.stringList(snapshot.get("allowedRefIds"));
        for (String a : allowed) {
            if (orderedIds.isEmpty()) {
                orderedIds.add(a);
            }
            labelByRef.putIfAbsent(a, a);
        }

        List<Map<String, Object>> refs = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        for (String id : orderedIds) {
            if (!seen.add(id) || refs.size() >= 4) {
                continue;
            }
            Map<String, Object> r = new LinkedHashMap<>();
            r.put("type", id.contains(":") ? id.substring(0, id.indexOf(':')) : "REF");
            r.put("id", id);
            r.put("label", labelByRef.getOrDefault(id, id));
            refs.add(r);
        }
        return refs;
    }

    private static String defaultStageDuration(String stage) {
        return switch (stage) {
            case "SHORT_TERM" -> "0–3 个月";
            case "MID_TERM" -> "3–12 个月";
            default -> "1–3 年";
        };
    }
}
