package com.zhipinyuntu.common.auth;

import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;

/**
 * 密码哈希工具（BCrypt 加盐，DEV_STANDARDS §8 安全红线）。
 *
 * <p>仅封装 {@code spring-security-crypto} 的 BCrypt 能力，不引入 Spring Security 全家桶。</p>
 *
 * @author zhipinyuntu
 */
public class PasswordHasher {

    private final BCryptPasswordEncoder encoder;

    public PasswordHasher() {
        this(new BCryptPasswordEncoder());
    }

    PasswordHasher(BCryptPasswordEncoder encoder) {
        this.encoder = encoder;
    }

    /**
     * 生成 BCrypt 哈希（每次调用随机盐，结果长度 60）。
     */
    public String hash(String rawPassword) {
        if (rawPassword == null) {
            throw new IllegalArgumentException("rawPassword 不能为空");
        }
        return encoder.encode(rawPassword);
    }

    /**
     * 校验明文密码与存储的 BCrypt 哈希是否匹配；哈希格式非法时返回 {@code false}。
     */
    public boolean matches(String rawPassword, String encodedPassword) {
        if (rawPassword == null || encodedPassword == null || encodedPassword.isBlank()) {
            return false;
        }
        try {
            return encoder.matches(rawPassword, encodedPassword);
        } catch (IllegalArgumentException ex) {
            return false;
        }
    }
}
