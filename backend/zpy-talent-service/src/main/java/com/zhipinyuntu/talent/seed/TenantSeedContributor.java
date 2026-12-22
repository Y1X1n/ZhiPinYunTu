package com.zhipinyuntu.talent.seed;

/**
 * 租户初始化种子贡献者（各子域实现类放在各自独占子包中，由 TenantSeedService 按 order 顺序调用）。
 */
public interface TenantSeedContributor {

    /** 执行顺序：KbOrgSeedContributor = 10（须写入 kbPackageId / 各 ruleConfigId 到 ids），CoachSeedContributor = 20。 */
    int order();

    void seed(TenantSeedContext context);
}
