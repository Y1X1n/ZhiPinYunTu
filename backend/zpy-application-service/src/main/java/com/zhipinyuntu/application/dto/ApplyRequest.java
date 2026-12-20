package com.zhipinyuntu.application.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;

/**
 * 投递请求（M1_CONTRACTS §6 POST /api/application/applications，body {@code {jobId*, resumeId*}}）。
 *
 * @param jobId    职位 id（必填）
 * @param resumeId 简历 id（resume-service MongoDB _id，UUID 字符串，必填）
 * @author zhipinyuntu
 */
public record ApplyRequest(
        @NotNull(message = "jobId 不能为空")
        @Positive(message = "jobId 必须为正数")
        Long jobId,

        @NotBlank(message = "resumeId 不能为空")
        String resumeId) {
}
