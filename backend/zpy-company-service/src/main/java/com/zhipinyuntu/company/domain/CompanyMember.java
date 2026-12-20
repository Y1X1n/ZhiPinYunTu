package com.zhipinyuntu.company.domain;

import java.time.OffsetDateTime;

/**
 * 企业成员（对应 {@code company_svc.company_members}，M5_CONTRACTS §1.2）。
 *
 * <p>{@code phone} / {@code nickname} 为邀请时从 user-service 取得的快照。</p>
 *
 * @author zhipinyuntu
 */
public record CompanyMember(
        long id,
        long companyId,
        long userId,
        String phone,
        String nickname,
        OffsetDateTime createdAt) {
}
