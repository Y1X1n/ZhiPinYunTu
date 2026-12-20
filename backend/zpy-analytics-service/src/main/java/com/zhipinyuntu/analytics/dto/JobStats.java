package com.zhipinyuntu.analytics.dto;

/**
 * 职位统计（M3_CONTRACTS §2：HR 本企业 / ADMIN 全平台同口径）。
 *
 * @param total     职位总数
 * @param published 招聘中（PUBLISHED）
 * @param reviewing 审核中（REVIEWING）
 * @param paused    已暂停（PAUSED）
 * @param offline   已下线（OFFLINE）
 * @author zhipinyuntu
 */
public record JobStats(long total, long published, long reviewing, long paused, long offline) {
}
