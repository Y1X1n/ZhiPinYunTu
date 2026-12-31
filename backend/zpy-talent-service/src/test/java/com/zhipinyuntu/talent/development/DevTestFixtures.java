package com.zhipinyuntu.talent.development;

import com.zhipinyuntu.talent.auth.TalentContext;
import com.zhipinyuntu.talent.development.model.DevModels.CommInfo;
import com.zhipinyuntu.talent.development.model.DevModels.CompetencyInfo;
import com.zhipinyuntu.talent.development.model.DevModels.EmployeeInfo;
import com.zhipinyuntu.talent.development.model.DevModels.EvalInfo;
import com.zhipinyuntu.talent.development.model.DevModels.KbPackageInfo;
import com.zhipinyuntu.talent.development.model.DevModels.MeasureInfo;
import com.zhipinyuntu.talent.development.model.DevModels.PlanInfo;
import com.zhipinyuntu.talent.development.model.DevModels.PositionInfo;
import com.zhipinyuntu.talent.development.model.DevModels.ProjectInfo;
import com.zhipinyuntu.talent.development.model.DevModels.RevisionInfo;
import com.zhipinyuntu.talent.development.model.DevModels.RuleConfigInfo;
import com.zhipinyuntu.talent.development.model.DevModels.WishInfo;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Set;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Mockito 单测共享夹具（无 Spring 容器、无真实 DB/Kafka）。
 */
final class DevTestFixtures {

    static final long COMPANY_ID = 100L;

    private DevTestFixtures() {
    }

    static PlatformTransactionManager txManager() {
        PlatformTransactionManager tm = mock(PlatformTransactionManager.class);
        lenient().when(tm.getTransaction(any())).thenAnswer(inv -> new SimpleTransactionStatus());
        return tm;
    }

    static TalentContext context(long userId, boolean allCompanyScope, List<Long> orgIds,
                                 Long employeeId, String... permissions) {
        return new TalentContext(userId, COMPANY_ID, Set.of("TEST_ROLE"), Set.of(permissions),
                allCompanyScope, orgIds, employeeId);
    }

    static EmployeeInfo employee(long id, long orgId, long positionId) {
        return new EmployeeInfo(id, COMPANY_ID, "GJ" + String.format("%04d", id), "模拟员工" + id,
                orgId, "部门" + orgId, positionId, "投行承做岗", "投行", "VP", 9000L + id);
    }

    static PositionInfo position(long id, String name, String family) {
        return new PositionInfo(id, "POS-" + id, name, family, 10L);
    }

    static EvalInfo evalRow(long id, String period, String rating, String potential) {
        return new EvalInfo(id, 700L + id, 1, period, rating, potential, "READY_1Y", OffsetDateTime.now());
    }

    static ProjectInfo project(long id) {
        return new ProjectInfo(id, 3L, "PRJ-" + id, "并购承揽项目" + id, "PROJECT", "核心成员",
                LocalDate.now().minusMonths(6), LocalDate.now().minusMonths(1),
                "完成尽调报告并落地 2 单项目", "VERIFIED", "IMPORT");
    }

    static WishInfo wish(long id, long employeeId, int versionNo, String status, String sourceType,
                         LocalDate validUntil) {
        return new WishInfo(id, COMPANY_ID, employeeId, versionNo, status,
                60L, "投行项目负责人方向", "LOCAL_ONLY", List.of("TRAINING", "PROJECT_STRETCH"),
                "希望提升承做与团队协同能力", "出差节奏需平衡", validUntil, sourceType,
                employeeId + 9000L, OffsetDateTime.now());
    }

    static CompetencyInfo competency(long id, String itemCode, Long positionId, String family, String dim) {
        return new CompetencyInfo(id, itemCode, "胜任力" + itemCode, dim, "要求内容" + itemCode, family, positionId);
    }

    static MeasureInfo measure(String itemCode, String title, String actionType, String dim) {
        String structured = "{\"actionType\":\"" + actionType + "\",\"targetDimensions\":[\"" + dim
                + "\"],\"applicableJobFamilies\":[\"投行\"],\"prerequisites\":[\"基础培训\"],"
                + "\"suggestedDuration\":\"4周\",\"reviewCadence\":\"双周复盘\"}";
        return new MeasureInfo(itemCode, title, "围绕" + title + "开展系统训练与实践", "投行", dim, structured);
    }

    static KbPackageInfo kbPackage() {
        return new KbPackageInfo(500L, 2, "默认知识包v2", "PUBLISHED", true);
    }

    static RuleConfigInfo ruleConfig() {
        return new RuleConfigInfo(900L, 3,
                "{\"minOfficialEvals\":1,\"minProjects\":1,"
                        + "\"forbiddenLabelPhrases\":[\"不适合做管理\",\"只能做\",\"必然晋升\",\"直接淘汰\",\"永远无法\",\"定型为\"]}");
    }

    static PlanInfo plan(long id, long employeeId, String status, String generationStatus,
                         String token, String evidenceLevel, String snapshotJson,
                         String currentDraftJson, long version, boolean shared) {
        return new PlanInfo(
                id, COMPANY_ID, employeeId, 10L, "GJ0003", "模拟员工3", "投行承做岗", "投行", "VP",
                "DP-GJ0003-V1", 1, 60L, "投行项目负责人岗", 500L, 900L, 3L,
                status, generationStatus, token, evidenceLevel, snapshotJson,
                "[]", currentDraftJson, currentDraftJson, null,
                "{\"droppedItems\":0,\"warnings\":[]}", "默认沟通纪要", 1L,
                OffsetDateTime.now(), shared, 1L, version,
                OffsetDateTime.now().minusMinutes(5), OffsetDateTime.now());
    }

    static PlanInfo withManagerSummary(PlanInfo p, String summary) {
        return new PlanInfo(p.id(), p.companyId(), p.employeeId(), p.employeeOrgId(), p.employeeNo(),
                p.displayName(), p.currentPositionName(), p.currentJobFamily(), p.currentJobLevel(),
                p.planNo(), p.versionNo(), p.targetPositionId(), p.targetPositionName(), p.kbPackageId(),
                p.ruleConfigId(), p.wishId(), p.status(), p.generationStatus(), p.activeTaskToken(),
                p.evidenceLevel(), p.evidenceSnapshotJson(), p.missingEvidenceJson(), p.aiDraftJson(),
                p.currentDraftJson(), p.discussionGuideJson(), p.guardReportJson(), summary, p.confirmedBy(),
                p.confirmedAt(), p.sharedWithEmployee(), p.createdBy(), p.version(), p.createdAt(), p.updatedAt());
    }

    static PlanInfo withDraft(PlanInfo p, String draftJson) {
        return new PlanInfo(p.id(), p.companyId(), p.employeeId(), p.employeeOrgId(), p.employeeNo(),
                p.displayName(), p.currentPositionName(), p.currentJobFamily(), p.currentJobLevel(),
                p.planNo(), p.versionNo(), p.targetPositionId(), p.targetPositionName(), p.kbPackageId(),
                p.ruleConfigId(), p.wishId(), p.status(), p.generationStatus(), p.activeTaskToken(),
                p.evidenceLevel(), p.evidenceSnapshotJson(), p.missingEvidenceJson(), p.aiDraftJson(),
                draftJson, p.discussionGuideJson(), p.guardReportJson(), p.managerSummary(), p.confirmedBy(),
                p.confirmedAt(), p.sharedWithEmployee(), p.createdBy(), p.version(), p.createdAt(), p.updatedAt());
    }

    static PlanInfo withStatusAndShared(PlanInfo p, String status, boolean shared) {
        return new PlanInfo(p.id(), p.companyId(), p.employeeId(), p.employeeOrgId(), p.employeeNo(),
                p.displayName(), p.currentPositionName(), p.currentJobFamily(), p.currentJobLevel(),
                p.planNo(), p.versionNo(), p.targetPositionId(), p.targetPositionName(), p.kbPackageId(),
                p.ruleConfigId(), p.wishId(), status, p.generationStatus(), p.activeTaskToken(),
                p.evidenceLevel(), p.evidenceSnapshotJson(), p.missingEvidenceJson(), p.aiDraftJson(),
                p.currentDraftJson(), p.discussionGuideJson(), p.guardReportJson(), p.managerSummary(), p.confirmedBy(),
                p.confirmedAt(), shared, p.createdBy(), p.version(), p.createdAt(), p.updatedAt());
    }

    static PlanInfo withOrg(PlanInfo p, long orgId) {
        return new PlanInfo(p.id(), p.companyId(), p.employeeId(), orgId, p.employeeNo(),
                p.displayName(), p.currentPositionName(), p.currentJobFamily(), p.currentJobLevel(),
                p.planNo(), p.versionNo(), p.targetPositionId(), p.targetPositionName(), p.kbPackageId(),
                p.ruleConfigId(), p.wishId(), p.status(), p.generationStatus(), p.activeTaskToken(),
                p.evidenceLevel(), p.evidenceSnapshotJson(), p.missingEvidenceJson(), p.aiDraftJson(),
                p.currentDraftJson(), p.discussionGuideJson(), p.guardReportJson(), p.managerSummary(), p.confirmedBy(),
                p.confirmedAt(), p.sharedWithEmployee(), p.createdBy(), p.version(), p.createdAt(), p.updatedAt());
    }

    static RevisionInfo revision(long planId, int revision, String editNote, String snapshotJson, String diffJson) {
        return new RevisionInfo(1L, planId, revision, 1L, editNote, snapshotJson,
                diffJson == null ? "{\"addedCount\":0,\"removedCount\":0,\"modifiedCount\":0,\"changes\":[]}" : diffJson,
                OffsetDateTime.now());
    }

    static CommInfo comm(long id, long planId, long employeeId, String source,
                         String managerSummary, String employeeFeedback) {
        return new CommInfo(id, planId, employeeId, source, 1L, managerSummary, employeeFeedback,
                LocalDate.now().plusDays(30), OffsetDateTime.now());
    }
}
