package com.zhipinyuntu.talent.development.model;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;

/**
 * DEVELOPMENT 子域内部行模型（repository → service 传递，不直接作为 HTTP 响应序列化）。
 */
public final class DevModels {

    private DevModels() {
    }

    public record EmployeeInfo(
            long id,
            long companyId,
            String employeeNo,
            String displayName,
            long orgId,
            String orgName,
            long positionId,
            String positionName,
            String jobFamily,
            String jobLevel,
            Long boundUserId) {
    }

    public record PositionInfo(
            long id,
            String positionCode,
            String positionName,
            String jobFamily,
            Long orgId) {
    }

    public record EvalInfo(
            long id,
            Long batchId,
            Integer batchRevision,
            String periodLabel,
            String performanceRating,
            String potentialLevel,
            String successorReadiness,
            OffsetDateTime approvedAt) {
    }

    public record ProjectInfo(
            long id,
            long employeeId,
            String projectCode,
            String projectName,
            String projectType,
            String roleInProject,
            LocalDate startDate,
            LocalDate endDate,
            String outcomeSummary,
            String verificationStatus,
            String sourceType) {
    }

    public record WishInfo(
            long id,
            long companyId,
            long employeeId,
            int versionNo,
            String status,
            Long targetPositionId,
            String targetDirection,
            String rotationScope,
            List<String> preferredActions,
            String careerInterestText,
            String concernsText,
            LocalDate validUntil,
            String sourceType,
            long recordedBy,
            OffsetDateTime createdAt) {
    }

    public record CompetencyInfo(
            long id,
            String itemCode,
            String title,
            String dimensionCode,
            String content,
            String jobFamily,
            Long positionId) {
    }

    public record MeasureInfo(
            String itemCode,
            String title,
            String content,
            String jobFamily,
            String dimensionCode,
            String structuredJson) {
    }

    public record KbPackageInfo(
            long id,
            int versionNo,
            String name,
            String status,
            boolean isDefault) {
    }

    public record RuleConfigInfo(
            Long id,
            Integer versionNo,
            String configJson) {
    }

    public record PlanInfo(
            long id,
            long companyId,
            long employeeId,
            Long employeeOrgId,
            String employeeNo,
            String displayName,
            String currentPositionName,
            String currentJobFamily,
            String currentJobLevel,
            String planNo,
            int versionNo,
            Long targetPositionId,
            String targetPositionName,
            long kbPackageId,
            long ruleConfigId,
            Long wishId,
            String status,
            String generationStatus,
            String activeTaskToken,
            String evidenceLevel,
            String evidenceSnapshotJson,
            String missingEvidenceJson,
            String aiDraftJson,
            String currentDraftJson,
            String discussionGuideJson,
            String guardReportJson,
            String managerSummary,
            Long confirmedBy,
            OffsetDateTime confirmedAt,
            boolean sharedWithEmployee,
            long createdBy,
            long version,
            OffsetDateTime createdAt,
            OffsetDateTime updatedAt) {
    }

    public record RevisionInfo(
            long id,
            long planId,
            int revision,
            Long editorId,
            String editNote,
            String draftSnapshotJson,
            String diffSummaryJson,
            OffsetDateTime createdAt) {
    }

    public record FollowUp(String actionKey, int confirmedRevision, String clientEventId, Long previousManagerEventId,
                           String actionStatus, String ownerRole, String reviewResult) {}

    public record CommInfo(
            long id,
            long planId,
            long employeeId,
            String feedbackSource,
            long authorUserId,
            String managerSummary,
            String employeeFeedback,
            LocalDate nextReviewDate,
            OffsetDateTime createdAt,
            FollowUp followUp) {
        public CommInfo(long id, long planId, long employeeId, String feedbackSource, long authorUserId,
                        String managerSummary, String employeeFeedback, LocalDate nextReviewDate, OffsetDateTime createdAt) {
            this(id,planId,employeeId,feedbackSource,authorUserId,managerSummary,employeeFeedback,nextReviewDate,createdAt,null);
        }
    }
}
