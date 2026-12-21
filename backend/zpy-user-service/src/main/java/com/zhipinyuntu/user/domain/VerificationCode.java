package com.zhipinyuntu.user.domain;

import java.time.Instant;

/**
 * 验证码记录，对应表 {@code user_svc.verification_codes}（M8 ACC-02 / ACC-06）。
 *
 * @param id        记录 id
 * @param target    接收目标（email 小写 或 phone）
 * @param channel   渠道 EMAIL / SMS
 * @param scene     场景 REGISTER / RESET_PASSWORD
 * @param codeHash  sha256(code + ":" + target + ":" + scene) 十六进制
 * @param expiresAt 过期时间
 * @param used      是否已使用 / 作废
 * @param attempts  已错误尝试次数
 * @param createdAt 创建时间
 * @author zhipinyuntu
 */
public record VerificationCode(
        long id,
        String target,
        String channel,
        String scene,
        String codeHash,
        Instant expiresAt,
        boolean used,
        int attempts,
        Instant createdAt
) {
}
