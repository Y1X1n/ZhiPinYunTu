package com.zhipinyuntu.fair.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.time.OffsetDateTime;

/**
 * 更新招聘会请求（PUT /api/fair/admin/fairs/{id}，M3-CONTRACTS §1）。
 *
 * <p>仅 DRAFT / PUBLISHED 可改（OFFLINE → 42002）；整体覆盖可选字段（未传置空）；
 * {@code endAt} 须晚于 {@code startAt}（否则 10002）。</p>
 *
 * @param title       标题（必填）
 * @param type        类型（必填：CAMPUS / SOCIAL）
 * @param startAt     开始时间（必填）
 * @param endAt       结束时间（必填）
 * @param location    线下地点（可空）
 * @param onlineUrl   线上链接（可空）
 * @param description 简介（可空）
 * @param coverUrl    封面地址（可空）
 * @author zhipinyuntu
 */
public record UpdateFairRequest(
        @NotBlank(message = "招聘会标题不能为空")
        @Size(max = 200, message = "招聘会标题过长")
        String title,

        @NotBlank(message = "招聘会类型不能为空")
        String type,

        @NotNull(message = "开始时间不能为空")
        OffsetDateTime startAt,

        @NotNull(message = "结束时间不能为空")
        OffsetDateTime endAt,

        @Size(max = 200, message = "招聘会地点过长")
        String location,

        @Size(max = 500, message = "线上链接过长")
        String onlineUrl,

        String description,

        @Size(max = 500, message = "封面地址过长")
        String coverUrl) {
}
