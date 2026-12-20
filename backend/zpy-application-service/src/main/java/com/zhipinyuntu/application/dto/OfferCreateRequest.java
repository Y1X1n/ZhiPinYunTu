package com.zhipinyuntu.application.dto;

import java.time.LocalDate;
import java.time.OffsetDateTime;

/**
 * 发放 Offer 请求（M2_CONTRACTS §1.4 POST /api/application/applications/{id}/offer）：
 * body {@code {position*, salaryDetail*, onboardDate?, workLocation?, validUntil*, remark?}}。
 *
 * @param position     发放岗位（必填）
 * @param salaryDetail 薪资说明（必填）
 * @param onboardDate  入职日期（YYYY-MM-DD，可空）
 * @param workLocation 工作地点（可空）
 * @param validUntil   有效期截止时间（必填且须晚于当前时间）
 * @param remark       备注（可空）
 * @author zhipinyuntu
 */
public record OfferCreateRequest(
        String position,
        String salaryDetail,
        LocalDate onboardDate,
        String workLocation,
        OffsetDateTime validUntil,
        String remark) {
}
