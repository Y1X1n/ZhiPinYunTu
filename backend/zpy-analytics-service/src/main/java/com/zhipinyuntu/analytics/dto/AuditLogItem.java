package com.zhipinyuntu.analytics.dto;

import java.time.OffsetDateTime;

/**
 * 管理端操作日志条目（{@code GET /api/analytics/admin/audit-logs}，M4_CONTRACTS §3.2 响应 items 元素）。
 *
 * <p>跨表只读聚合后的统一条目：{@code id} 为跨源唯一字符串（如 {@code "COMPANY_AUDIT-12"}）；
 * {@code targetType} 为 {@code COMPANY} / {@code JOB} / {@code REPORT} / {@code USER} / {@code SYSTEM}；
 * {@code createdAt} 为 ISO-8601 带时区时间。</p>
 *
 * @param id         跨源唯一 id：{@code <logType>-<rowId>}
 * @param logType    日志来源类型：COMPANY_AUDIT / JOB_REVIEW / REPORT_HANDLE / USER_STATUS / USER_WARN / ADMIN_OP
 * @param actorId    操作人用户 id（来源表未记录时为 null）
 * @param targetType 对象类型：COMPANY / JOB / REPORT / USER / SYSTEM
 * @param targetId   对象 id（企业 id / 职位 id / 举报 id / 用户 id；ADMIN_OP 无目标时为 0）
 * @param summary    中文摘要（如「企业认证审核：通过」「用户状态：禁用」）
 * @param detail     关键信息拼接（reason / risk_level / note / 状态变化等，可为 null）
 * @param createdAt  发生时间
 * @author zhipinyuntu
 */
public record AuditLogItem(
        String id,
        String logType,
        Long actorId,
        String targetType,
        long targetId,
        String summary,
        String detail,
        OffsetDateTime createdAt
) {
}
