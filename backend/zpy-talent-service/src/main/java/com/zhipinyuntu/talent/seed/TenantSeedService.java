package com.zhipinyuntu.talent.seed;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

@Service
public class TenantSeedService {

    private final List<TenantSeedContributor> contributors;
    private final JdbcClient jdbcClient;

    public TenantSeedService(List<TenantSeedContributor> contributors, JdbcClient jdbcClient) {
        this.contributors = contributors.stream().sorted(Comparator.comparingInt(TenantSeedContributor::order)).toList();
        this.jdbcClient = jdbcClient;
    }

    /**
     * 在事务内按顺序执行各子域种子（调用方需保证该租户尚未初始化或已做好幂等判断）。
     */
    @Transactional
    public Map<String, Long> seedTenant(long companyId, long operatorUserId) {
        jdbcClient.sql("SELECT pg_advisory_xact_lock(hashtext(:lockKey))")
                .param("lockKey", "talent-seed:" + companyId)
                .query((rs, rowNum) -> 0)
                .single();
        Map<String, Long> ids = new HashMap<>();
        for (TenantSeedContributor contributor : contributors) {
            contributor.seed(new TenantSeedContext(companyId, operatorUserId, jdbcClient, ids));
        }
        return ids;
    }
}
