package com.zhipinyuntu.user.service;

import com.zhipinyuntu.common.error.BizException;
import com.zhipinyuntu.common.error.CommonErrorCode;

import java.nio.charset.StandardCharsets;

/**
 * 密码明文校验（统一入口，覆盖所有 BCrypt 哈希调用点）。
 *
 * <p>BCrypt 仅接受 ≤ 72 字节的 UTF-8 明文：超长时哈希库抛 {@code IllegalArgumentException} 会变成 500；
 * 因此在哈希前统一校验：长度 8–64 且 UTF-8 字节数 ≤ 72，否则 10002「密码长度需为 8-64 位」。</p>
 *
 * @author zhipinyuntu
 */
public final class PasswordPolicy {

    /** 最小字符数。 */
    public static final int MIN_LENGTH = 8;
    /** 最大字符数。 */
    public static final int MAX_LENGTH = 64;
    /** BCrypt 明文最大 UTF-8 字节数。 */
    public static final int MAX_UTF8_BYTES = 72;

    private PasswordPolicy() {
    }

    /**
     * 校验密码明文合法性：null / 长度不在 8-64 / UTF-8 字节数超过 72 时抛 10002。
     */
    public static void requireValid(String password) {
        if (password == null
                || password.length() < MIN_LENGTH
                || password.length() > MAX_LENGTH
                || password.getBytes(StandardCharsets.UTF_8).length > MAX_UTF8_BYTES) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "密码长度需为 8-64 位");
        }
    }
}
