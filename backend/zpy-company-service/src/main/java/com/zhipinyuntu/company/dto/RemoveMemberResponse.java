package com.zhipinyuntu.company.dto;

/**
 * 移除企业成员响应（DELETE /api/company/members/{userId}，M5_CONTRACTS §1.2）：
 * {@code {removed: true, userId}}。
 *
 * @param removed 是否已移除（固定 true）
 * @param userId  被移除的用户 id
 */
public record RemoveMemberResponse(
        boolean removed,
        long userId) {
}
