package com.zhipinyuntu.user.service;

import com.zhipinyuntu.common.error.BizException;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * PasswordPolicy 单测：长度 8-64 且 UTF-8 字节数 ≤ 72（BCrypt 限制），否则 10002「密码长度需为 8-64 位」。
 */
class PasswordPolicyTest {

    @Test
    void requireValid_acceptsLength8To64Within72Bytes() {
        assertThatCode(() -> PasswordPolicy.requireValid("Passw0rd!")).doesNotThrowAnyException();
        assertThatCode(() -> PasswordPolicy.requireValid("p".repeat(64))).doesNotThrowAnyException();
        // 24 个汉字 = 72 字节，恰好允许
        String boundary = "密".repeat(24);
        assertThat(boundary.getBytes(StandardCharsets.UTF_8)).hasSize(72);
        assertThatCode(() -> PasswordPolicy.requireValid(boundary)).doesNotThrowAnyException();
    }

    @Test
    void requireValid_rejectsNullShortLongAndOver72Utf8BytesWith10002() {
        String twentyFiveChinese = "密".repeat(25);
        assertThat(twentyFiveChinese).hasSize(25);
        assertThat(twentyFiveChinese.getBytes(StandardCharsets.UTF_8).length).isEqualTo(75);

        for (String password : new String[]{null, "", "short", "1234567", "p".repeat(65), twentyFiveChinese}) {
            assertThatThrownBy(() -> PasswordPolicy.requireValid(password))
                    .as("password %s", password)
                    .isInstanceOfSatisfying(BizException.class, ex -> {
                        assertThat(ex.getCode()).isEqualTo(10002);
                        assertThat(ex.getMessage()).isEqualTo("密码长度需为 8-64 位");
                    });
        }
    }
}
