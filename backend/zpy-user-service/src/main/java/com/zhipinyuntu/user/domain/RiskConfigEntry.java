package com.zhipinyuntu.user.domain;

import java.time.Instant;

/**
 * 风控规则配置条目，对应表 {@code user_svc.sys_risk_config}（M7 ADM-SYS-04）。
 *
 * @param key       配置键（sensitive_enabled / block_on_high）
 * @param value     配置值（"true" / "false"）
 * @param updatedAt 最后更新时间
 * @author zhipinyuntu
 */
public record RiskConfigEntry(String key, String value, Instant updatedAt) {

    /** 配置键：启用本地敏感词检测。 */
    public static final String KEY_SENSITIVE_ENABLED = "sensitive_enabled";
    /** 配置键：命中高风险敏感词禁止提交。 */
    public static final String KEY_BLOCK_ON_HIGH = "block_on_high";
}
