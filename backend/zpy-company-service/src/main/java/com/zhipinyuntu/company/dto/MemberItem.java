package com.zhipinyuntu.company.dto;

import java.time.OffsetDateTime;

/**
 * 企业成员条目（M5_CONTRACTS §1.2）：{@code phone} 为脱敏手机号（如 139****1234）。
 *
 * @param userId   成员用户 id
 * @param phone    脱敏手机号
 * @param nickname 昵称快照
 * @param joinedAt 加入时间
 */
public record MemberItem(
        long userId,
        String phone,
        String nickname,
        OffsetDateTime joinedAt) {
}
