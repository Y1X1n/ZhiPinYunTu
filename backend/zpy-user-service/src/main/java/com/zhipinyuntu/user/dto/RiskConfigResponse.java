package com.zhipinyuntu.user.dto;

import java.time.OffsetDateTime;

/**
 * 风控规则配置响应（GET / PUT /api/user/admin/system/risk-config，M7_CONTRACTS §2.4）。
 *
 * @param sensitiveEnabled 是否启用本地敏感词检测
 * @param blockOnHigh      命中高风险敏感词是否禁止提交
 * @param updatedAt        更新时间（取两键最大更新时间，ISO-8601 带时区）
 * @author zhipinyuntu
 */
public record RiskConfigResponse(
        boolean sensitiveEnabled,
        boolean blockOnHigh,
        OffsetDateTime updatedAt
) {
}
