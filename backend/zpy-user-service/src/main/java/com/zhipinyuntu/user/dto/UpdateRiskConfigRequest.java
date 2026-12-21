package com.zhipinyuntu.user.dto;

/**
 * 更新风控规则配置请求（PUT /api/user/admin/system/risk-config，M7_CONTRACTS §2.4）：两字段均必填。
 *
 * @param sensitiveEnabled 是否启用本地敏感词检测
 * @param blockOnHigh      命中高风险敏感词是否禁止提交
 * @author zhipinyuntu
 */
public record UpdateRiskConfigRequest(Boolean sensitiveEnabled, Boolean blockOnHigh) {
}
