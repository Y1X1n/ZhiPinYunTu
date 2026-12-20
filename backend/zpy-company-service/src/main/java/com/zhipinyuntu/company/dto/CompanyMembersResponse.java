package com.zhipinyuntu.company.dto;

import java.util.List;

/**
 * 企业成员列表响应（GET /api/company/members，M5_CONTRACTS §1.2）：
 * {@code {companyId, ownerUserId, myRole, members:[{userId, phone(脱敏), nickname, joinedAt}]}}，不含 owner 本人。
 *
 * @param companyId   企业 id
 * @param ownerUserId 企业 owner 用户 id
 * @param myRole      当前用户角色：OWNER / MEMBER
 * @param members     成员列表（不含 owner）
 */
public record CompanyMembersResponse(
        long companyId,
        long ownerUserId,
        String myRole,
        List<MemberItem> members) {
}
