package com.zhipinyuntu.talent.seed;

import org.springframework.jdbc.core.simple.JdbcClient;

import java.util.Map;

public record TenantSeedContext(
        long companyId,
        long operatorUserId,
        JdbcClient jdbcClient,
        Map<String, Long> ids) {
}
