package com.zhipinyuntu.user.service;

import com.zhipinyuntu.common.auth.PasswordHasher;
import com.zhipinyuntu.common.error.BizException;
import com.zhipinyuntu.user.domain.User;
import com.zhipinyuntu.user.dto.InternalUserResponse;
import com.zhipinyuntu.user.repository.UserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Instant;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * UserService 单测：内部按手机号查询用户（M5_CONTRACTS §1.1）——格式校验 10002、不存在 21001、成功返回脱敏前字段（不含密码哈希）。
 */
@ExtendWith(MockitoExtension.class)
class UserServiceTest {

    @Mock
    private UserRepository userRepository;

    @Mock
    private PasswordHasher passwordHasher;

    private UserService service;

    @BeforeEach
    void setUp() {
        service = new UserService(userRepository, passwordHasher);
    }

    private static User user() {
        Instant now = Instant.parse("2026-12-20T02:00:00Z");
        return new User(11L, "13912345678", "$2a$10$hash", "小招", null, "HR", "ACTIVE", null, now, now);
    }

    @Test
    void getByPhone_invalidPhone_throws10002WithoutQuerying() {
        for (String phone : new String[]{null, "", "   ", "1391234567", "139123456789", "23912345678", "abcdefghijk"}) {
            assertThatThrownBy(() -> service.getByPhone(phone))
                    .as("phone %s", phone)
                    .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(10002));
        }
        verify(userRepository, never()).findByPhone(anyString());
    }

    @Test
    void getByPhone_notFound_throws21001() {
        when(userRepository.findByPhone("13900000000")).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.getByPhone("13900000000"))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(21001));
    }

    @Test
    void getByPhone_found_returnsIdNicknamePhoneRoleStatus() {
        when(userRepository.findByPhone("13912345678")).thenReturn(Optional.of(user()));

        InternalUserResponse response = service.getByPhone(" 13912345678 ");

        assertThat(response.id()).isEqualTo(11L);
        assertThat(response.nickname()).isEqualTo("小招");
        assertThat(response.phone()).isEqualTo("13912345678");
        assertThat(response.role()).isEqualTo("HR");
        assertThat(response.status()).isEqualTo("ACTIVE");
    }
}
