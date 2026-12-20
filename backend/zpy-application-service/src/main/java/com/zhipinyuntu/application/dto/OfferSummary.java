package com.zhipinyuntu.application.dto;

import java.time.OffsetDateTime;

/**
 * 投递详情内嵌的 Offer 摘要（M2_CONTRACTS §1.5：{@code GET /api/application/applications/{id}} →
 * {@code offer}：{@code {id, position, status, validUntil}}）。
 *
 * @author zhipinyuntu
 */
public record OfferSummary(long id, String position, String status, OffsetDateTime validUntil) {
}
