package com.zhipinyuntu.analytics.dto;

/**
 * Offer 统计（M3_CONTRACTS §2：HR 本企业 / ADMIN 全平台同口径）。
 *
 * @param total    Offer 总数
 * @param accepted 已接受（ACCEPTED，入职结案）
 * @param declined 已拒绝（DECLINED）
 * @param expired  已过期（EXPIRED）
 * @param sent     待接受（SENT）
 * @author zhipinyuntu
 */
public record OfferStats(long total, long accepted, long declined, long expired, long sent) {
}
