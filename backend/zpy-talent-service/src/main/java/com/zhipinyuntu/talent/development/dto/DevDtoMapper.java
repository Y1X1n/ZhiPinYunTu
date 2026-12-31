package com.zhipinyuntu.talent.development.dto;

import com.zhipinyuntu.talent.development.DevConstants;
import com.zhipinyuntu.talent.development.DevJson;
import com.zhipinyuntu.talent.development.model.DevModels.CommInfo;
import com.zhipinyuntu.talent.development.model.DevModels.CompetencyInfo;
import com.zhipinyuntu.talent.development.model.DevModels.EmployeeInfo;
import com.zhipinyuntu.talent.development.model.DevModels.EvalInfo;
import com.zhipinyuntu.talent.development.model.DevModels.PlanInfo;
import com.zhipinyuntu.talent.development.model.DevModels.PositionInfo;
import com.zhipinyuntu.talent.development.model.DevModels.ProjectInfo;
import com.zhipinyuntu.talent.development.FrozenEvidence;
import com.zhipinyuntu.talent.development.model.DevModels.RevisionInfo;
import com.zhipinyuntu.talent.development.model.DevModels.WishInfo;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * DEVELOPMENT 响应 DTO / Map 组装器（严格对齐契约 §2.4 字段名；日期时间统一 ISO 字符串）。
 */
public final class DevDtoMapper {

    private DevDtoMapper() {
    }

    public static Map<String, Object> employeeBrief(EmployeeInfo e) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("employeeId", e.id());
        m.put("employeeNo", e.employeeNo());
        m.put("displayName", e.displayName());
        m.put("orgId", e.orgId());
        m.put("orgName", e.orgName());
        m.put("positionId", e.positionId());
        m.put("positionName", e.positionName());
        m.put("jobFamily", e.jobFamily());
        m.put("jobLevel", e.jobLevel());
        return m;
    }

    public static Map<String, Object> wishMap(WishInfo w) {
        return wishMap(w, LocalDate.now());
    }

    public static Map<String, Object> wishMap(WishInfo w, LocalDate today) {
        if (w == null) {
            return null;
        }
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", w.id());
        m.put("employeeId", w.employeeId());
        m.put("versionNo", w.versionNo());
        m.put("status", w.status());
        m.put("targetPositionId", w.targetPositionId());
        m.put("targetDirection", w.targetDirection());
        m.put("rotationScope", w.rotationScope());
        m.put("preferredActions", w.preferredActions() == null ? List.of() : w.preferredActions());
        m.put("careerInterestText", w.careerInterestText());
        m.put("concernsText", w.concernsText());
        m.put("validUntil", DevJson.iso(w.validUntil()));
        m.put("sourceType", w.sourceType());
        m.put("createdAt", DevJson.iso(w.createdAt()));
        m.put("recordedBy", w.recordedBy());
        m.put("expired", "SUBMITTED".equals(w.status())
                && w.validUntil() != null && w.validUntil().isBefore(today));
        return m;
    }

    public static Map<String, Object> evalMap(EvalInfo e) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", e.id());
        m.put("evalId", e.id());
        m.put("periodLabel", e.periodLabel());
        m.put("performanceRating", e.performanceRating());
        m.put("potentialLevel", e.potentialLevel());
        m.put("successorReadiness", e.successorReadiness());
        m.put("approvedAt", DevJson.iso(e.approvedAt()));
        m.put("batchId", e.batchId());
        m.put("batchRevision", e.batchRevision());
        return m;
    }

    public static Map<String, Object> projectMap(ProjectInfo p) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", p.id());
        m.put("projectId", p.id());
        m.put("projectCode", p.projectCode());
        m.put("projectName", p.projectName());
        m.put("projectType", p.projectType());
        m.put("roleInProject", p.roleInProject());
        m.put("startDate", DevJson.iso(p.startDate()));
        m.put("endDate", DevJson.iso(p.endDate()));
        m.put("outcomeSummary", p.outcomeSummary());
        m.put("verificationStatus", p.verificationStatus());
        m.put("sourceType", p.sourceType());
        return m;
    }

    public static Map<String, Object> competencyMap(CompetencyInfo c) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("itemCode", c.itemCode());
        m.put("title", c.title());
        m.put("dimensionCode", c.dimensionCode());
        m.put("content", c.content());
        m.put("jobFamily", c.jobFamily());
        m.put("positionId", c.positionId());
        return m;
    }

    public static Map<String, Object> positionMap(PositionInfo p) {
        if (p == null) {
            return null;
        }
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("positionId", p.id());
        m.put("positionName", p.positionName());
        m.put("jobFamily", p.jobFamily());
        return m;
    }

    public static Map<String, Object> commMap(CommInfo c) {
        if (c == null) {
            return null;
        }
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", c.id());
        m.put("planId", c.planId());
        m.put("employeeId", c.employeeId());
        m.put("feedbackSource", c.feedbackSource());
        m.put("authorUserId", c.authorUserId());
        m.put("managerSummary", c.managerSummary());
        m.put("employeeFeedback", c.employeeFeedback());
        m.put("nextReviewDate", DevJson.iso(c.nextReviewDate()));
        if (c.followUp()!=null) {
            var f = c.followUp();
            m.put("actionKey",f.actionKey());
            m.put("confirmedRevision",f.confirmedRevision());
            m.put("actionStatus",f.actionStatus());
            m.put("ownerRole",f.ownerRole());
            m.put("reviewResult",f.reviewResult());
        }
        m.put("createdAt", DevJson.iso(c.createdAt()));
        return m;
    }

    public static List<Map<String, Object>> commMaps(List<CommInfo> list) {
        List<Map<String, Object>> out = new ArrayList<>();
        if (list != null) {
            for (CommInfo c : list) {
                out.add(commMap(c));
            }
        }
        return out;
    }

    public static Map<String, Object> revisionBrief(RevisionInfo r) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("revision", r.revision());
        m.put("editorId", r.editorId());
        m.put("editNote", r.editNote());
        Map<String, Object> diff = DevJson.mapFromJson(r.diffSummaryJson());
        m.put("diffSummary", diff == null ? DevActionGuardFacade.emptyDiff() : diff);
        m.put("createdAt", DevJson.iso(r.createdAt()));
        return m;
    }

    private static final class DevActionGuardFacade {
        static Map<String, Object> emptyDiff() {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("addedCount", 0);
            m.put("removedCount", 0);
            m.put("modifiedCount", 0);
            m.put("changes", List.of());
            return m;
        }
    }

    public static Map<String, Object> planSummary(PlanInfo p) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", p.id());
        m.put("planId", p.id());
        m.put("planNo", p.planNo());
        m.put("employeeId", p.employeeId());
        m.put("employeeNo", p.employeeNo());
        m.put("displayName", p.displayName());
        m.put("versionNo", p.versionNo());
        m.put("targetPositionId", p.targetPositionId());
        m.put("targetPositionName", p.targetPositionName());
        m.put("status", p.status());
        m.put("generationStatus", p.generationStatus());
        m.put("evidenceLevel", p.evidenceLevel());
        m.put("sharedWithEmployee", p.sharedWithEmployee());
        m.put("version", p.version());
        m.put("createdAt", DevJson.iso(p.createdAt()));
        return m;
    }

    public static Map<String, Object> managerPlanDetail(PlanInfo p, List<RevisionInfo> revisions,
                                                       List<CommInfo> communications) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", p.id());
        m.put("employeeId", p.employeeId());
        m.put("employeeNo", p.employeeNo());
        m.put("displayName", p.displayName());
        m.put("planNo", p.planNo());
        m.put("versionNo", p.versionNo());
        m.put("targetPositionId", p.targetPositionId());
        m.put("targetPositionName", p.targetPositionName());
        m.put("kbPackageId", p.kbPackageId());
        m.put("wishId", p.wishId());
        m.put("status", p.status());
        m.put("generationStatus", p.generationStatus());
        m.put("evidenceLevel", p.evidenceLevel());

        List<Object> missing = DevJson.listFromJson(p.missingEvidenceJson());
        m.put("missingEvidence", missing == null ? List.of() : missing);

        Object aiDraft = parseJsonObject(p.aiDraftJson());
        Object currentDraft = parseJsonObject(p.currentDraftJson());
        m.put("aiDraft", aiDraft);
        m.put("currentDraft", currentDraft);
        m.put("discussionGuide", parseJsonArrayOrNull(p.discussionGuideJson()));
        m.put("guardReport", parseJsonObject(p.guardReportJson()));
        m.put("managerSummary", p.managerSummary());
        m.put("confirmedBy", p.confirmedBy());
        m.put("confirmedAt", DevJson.iso(p.confirmedAt()));
        m.put("sharedWithEmployee", p.sharedWithEmployee());
        m.put("version", p.version());
        Map<String, Object> snapshot = DevJson.mapFromJson(p.evidenceSnapshotJson());
        m.put("evidenceSnapshot", snapshot == null ? new LinkedHashMap<>() : snapshot);

        List<Map<String, Object>> revList = new ArrayList<>();
        if (revisions != null) {
            for (RevisionInfo r : revisions) {
                revList.add(revisionBrief(r));
            }
        }
        m.put("revisions", revList);
        m.put("communications", commMaps(communications));

        // 辅助只读字段（契约允许额外只读字段）
        m.put("ruleConfigId", p.ruleConfigId());
        m.put("createdBy", p.createdBy());
        m.put("createdAt", DevJson.iso(p.createdAt()));
        m.put("updatedAt", DevJson.iso(p.updatedAt()));
        return m;
    }

    public static EmployeeSharedPlanView toSharedPlanView(PlanInfo p, List<CommInfo> communications) {
        Map<String, Object> draft = DevJson.mapFromJson(p.currentDraftJson());
        if (draft == null) {
            draft = DevJson.mapFromJson(p.aiDraftJson());
        }
        if (draft == null) {
            draft = new LinkedHashMap<>();
            draft.put("stages", List.of());
        }
        // 仅保留建议正文结构（outcomeType / stages），不夹带任何内部字段
        FrozenEvidence index = FrozenEvidence.of(p);
        Map<String, Object> cleanDraft = new LinkedHashMap<>();
        if (draft.get("outcomeType") != null) {
            cleanDraft.put("outcomeType", draft.get("outcomeType"));
        }
        Object stagesObj = draft.get("stages");
        List<Object> stages = DevJson.asList(stagesObj);
        List<Map<String, Object>> cleanStages = new ArrayList<>();
        if (stages != null) {
            for (Object so : stages) {
                Map<String, Object> sm = DevJson.asMap(so);
                if (sm == null) {
                    continue;
                }
                String code = DevJson.str(sm.get("stage"));
                Map<String, Object> st = new LinkedHashMap<>();
                st.put("stage", code);
                st.put("stageLabel", DevJson.str(sm.get("stageLabel")) != null
                        ? sm.get("stageLabel") : DevConstants.stageLabel(code));
                List<Object> actions = DevJson.asList(sm.get("actions"));
                List<Map<String, Object>> cleanActions = new ArrayList<>();
                if (actions != null) {
                    for (Object ao : actions) {
                        Map<String, Object> a = DevJson.asMap(ao);
                        if (a != null) {
                            var content = copyActionContent(a);
                            content.put("evidenceRefs", index.project(a.get("evidenceRefs"), false));
                            cleanActions.add(content);
                        }
                    }
                }
                st.put("actions", cleanActions);
                cleanStages.add(st);
            }
        }
        cleanDraft.put("stages", cleanStages);

        List<EmployeeSharedPlanView.CommunicationView> commViews = new ArrayList<>();
        if (communications != null) {
            for (CommInfo c : communications) {
                commViews.add(new EmployeeSharedPlanView.CommunicationView(
                        c.id(), c.feedbackSource(), c.managerSummary(), c.employeeFeedback(),
                        DevJson.iso(c.nextReviewDate()), DevJson.iso(c.createdAt()),
                        c.followUp()==null ? null : c.followUp().actionKey(),
                        c.followUp()==null ? null : c.followUp().actionStatus(),
                        c.followUp()==null ? null : c.followUp().ownerRole(),
                        c.followUp()==null ? null : c.followUp().reviewResult()));
            }
        }

        return new EmployeeSharedPlanView(
                p.id(),
                p.employeeId(),
                p.versionNo(),
                p.status(),
                cleanDraft,
                p.sharedWithEmployee(),
                DevJson.iso(p.confirmedAt()),
                commViews,
                null,
                p.managerSummary());
    }

    private static Map<String, Object> copyActionContent(Map<String, Object> a) {
        Map<String, Object> out = new LinkedHashMap<>();
        String[] allowedKeys = {
                "actionKey", "stage", "actionType", "measureId", "isCustom", "title", "rationale",
                "manualUncited", "actionDetail", "expectedOutcome", "prerequisites",
                "durationHint", "reviewMilestone", "evidenceLevel", "riskNote"
        };
        for (String k : allowedKeys) {
            if (a.containsKey(k)) {
                out.put(k, a.get(k));
            }
        }
        return out;
    }

    private static Object parseJsonObject(String json) {
        Map<String, Object> m = DevJson.mapFromJson(json);
        return m;
    }

    private static Object parseJsonArrayOrNull(String json) {
        if (json == null || json.isBlank() || "null".equals(json.trim())) {
            return null;
        }
        return DevJson.listFromJson(json);
    }
}
