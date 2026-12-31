package com.zhipinyuntu.talent.development.dto;

import com.fasterxml.jackson.annotation.JsonInclude;

import java.util.List;

/**
 * 员工本人可见的已共享发展建议视图（契约 §2.4 独立 DTO）。
 *
 * <p>严禁包含内部 {@code aiDraft}、{@code evidenceSnapshot}、{@code revisions}/{@code diffSummary}
 * 或非公开管理者备注；{@code guardReport} 固定为 {@code null}。</p>
 */
@JsonInclude(JsonInclude.Include.ALWAYS)
public record EmployeeSharedPlanView(
        Long id,
        Long employeeId,
        Integer versionNo,
        String status,
        Object currentDraft,
        Boolean sharedWithEmployee,
        String confirmedAt,
        List<CommunicationView> communications,
        Object guardReport,
        String managerSummary) {

    @JsonInclude(JsonInclude.Include.ALWAYS)
    public record CommunicationView(
            Long id,
            String feedbackSource,
            String managerSummary,
            String employeeFeedback,
            String nextReviewDate,
            String createdAt,
            String actionKey,
            String actionStatus,
            String ownerRole,
            String reviewResult) {
    }
}
