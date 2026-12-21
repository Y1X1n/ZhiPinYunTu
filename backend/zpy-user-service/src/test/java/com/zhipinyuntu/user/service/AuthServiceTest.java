package com.zhipinyuntu.user.service;

import com.zhipinyuntu.common.auth.AuthUser;
import com.zhipinyuntu.common.auth.JwtService;
import com.zhipinyuntu.common.auth.PasswordHasher;
import com.zhipinyuntu.common.error.BizException;
import com.zhipinyuntu.user.domain.AdminRole;
import com.zhipinyuntu.user.domain.User;
import com.zhipinyuntu.user.dto.AuthResponse;
import com.zhipinyuntu.user.dto.LoginRequest;
import com.zhipinyuntu.user.repository.AdminRoleRepository;
import com.zhipinyuntu.user.repository.UserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * AuthService 单测（M7_CONTRACTS §0.3）：ADMIN 登录按 admin_role_id 关联角色写 perms claim
 * （角色缺失兜底 ["*"]）；SEEKER / HR 不写 perms；密码错误 20004；禁用 20005。
 */
@ExtendWith(MockitoExtension.class)
class AuthServiceTest {

    private static final String SECRET = "zpy-test-jwt-secret-0123456789-0123456789";
    private static final Instant T0 = Instant.parse("2026-12-21T02:00:00Z");

    @Mock
    private UserRepository userRepository;
    @Mock
    private PasswordHasher passwordHasher;
    @Mock
    private AdminRoleRepository adminRoleRepository;

    private JwtService jwtService;
    private AuthService authService;

    @BeforeEach
    void setUp() {
        jwtService = new JwtService(SECRET, 24);
        authService = new AuthService(userRepository, passwordHasher, jwtService, adminRoleRepository);
    }

    private static User user(long id, String role, Long adminRoleId, String status) {
        return new User(id, "13800000000", "$2a$10$hash", "用户" + id, null, role, status, adminRoleId, T0, T0);
    }

    private static AdminRole role(long id, String code, List<String> permissions) {
        return new AdminRole(id, code, "角色", null, permissions, true, T0, T0);
    }

    @Test
    void login_adminWithRole_writesRolePermissionsToToken() {
        when(userRepository.findByPhone("13800000000"))
                .thenReturn(Optional.of(user(10L, "ADMIN", 2L, "ACTIVE")));
        when(passwordHasher.matches("Admin@123456", "$2a$10$hash")).thenReturn(true);
        when(adminRoleRepository.findById(2L))
                .thenReturn(Optional.of(role(2L, "AUDITOR", List.of("dashboard:view", "audit:company"))));

        AuthResponse response = authService.login(new LoginRequest(" 13800000000 ", "Admin@123456"));

        AuthUser parsed = jwtService.parse(response.token());
        assertThat(parsed.uid()).isEqualTo(10L);
        assertThat(parsed.role()).isEqualTo("ADMIN");
        assertThat(parsed.permissions()).containsExactly("dashboard:view", "audit:company");
        assertThat(parsed.hasPermission("dashboard:view")).isTrue();
        assertThat(parsed.hasPermission("system:manage")).isFalse();
    }

    @Test
    void login_superAdminRole_wildcardPermissionInToken() {
        when(userRepository.findByPhone("13800000000"))
                .thenReturn(Optional.of(user(1L, "ADMIN", 1L, "ACTIVE")));
        when(passwordHasher.matches("Admin@123456", "$2a$10$hash")).thenReturn(true);
        when(adminRoleRepository.findById(1L)).thenReturn(Optional.of(role(1L, "SUPER_ADMIN", List.of("*"))));

        AuthResponse response = authService.login(new LoginRequest("13800000000", "Admin@123456"));

        AuthUser parsed = jwtService.parse(response.token());
        assertThat(parsed.permissions()).containsExactly("*");
        assertThat(parsed.hasPermission("anything:at:all")).isTrue();
    }

    @Test
    void login_adminWithoutRole_boundWildcardPermissions() {
        when(userRepository.findByPhone("13800000000"))
                .thenReturn(Optional.of(user(10L, "ADMIN", null, "ACTIVE")));
        when(passwordHasher.matches("Admin@123456", "$2a$10$hash")).thenReturn(true);

        AuthResponse response = authService.login(new LoginRequest("13800000000", "Admin@123456"));

        assertThat(jwtService.parse(response.token()).permissions()).containsExactly("*");
        verifyNoInteractions(adminRoleRepository);
    }

    @Test
    void login_adminRoleMissing_fallsBackToWildcard() {
        when(userRepository.findByPhone("13800000000"))
                .thenReturn(Optional.of(user(10L, "ADMIN", 99L, "ACTIVE")));
        when(passwordHasher.matches("Admin@123456", "$2a$10$hash")).thenReturn(true);
        when(adminRoleRepository.findById(99L)).thenReturn(Optional.empty());

        AuthResponse response = authService.login(new LoginRequest("13800000000", "Admin@123456"));

        assertThat(jwtService.parse(response.token()).permissions()).containsExactly("*");
    }

    @Test
    void login_seekerOrHr_tokenHasNoPermsClaim() {
        when(userRepository.findByPhone("13900000001"))
                .thenReturn(Optional.of(user(11L, "SEEKER", null, "ACTIVE")));
        when(passwordHasher.matches("Passw0rd!", "$2a$10$hash")).thenReturn(true);

        AuthResponse response = authService.login(new LoginRequest("13900000001", "Passw0rd!"));

        AuthUser parsed = jwtService.parse(response.token());
        assertThat(parsed.uid()).isEqualTo(11L);
        assertThat(parsed.role()).isEqualTo("SEEKER");
        assertThat(parsed.permissions()).isNull();
        verifyNoInteractions(adminRoleRepository);

        when(userRepository.findByPhone("13900000002"))
                .thenReturn(Optional.of(user(12L, "HR", null, "ACTIVE")));
        AuthResponse hrResponse = authService.login(new LoginRequest("13900000002", "Passw0rd!"));
        assertThat(jwtService.parse(hrResponse.token()).permissions()).isNull();
    }

    @Test
    void login_wrongPassword_throws20004() {
        when(userRepository.findByPhone("13800000000"))
                .thenReturn(Optional.of(user(10L, "ADMIN", 1L, "ACTIVE")));
        when(passwordHasher.matches("wrong", "$2a$10$hash")).thenReturn(false);

        assertThatThrownBy(() -> authService.login(new LoginRequest("13800000000", "wrong")))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(20004));
        verifyNoInteractions(adminRoleRepository);
    }

    @Test
    void login_phoneNotFound_throws20004() {
        when(userRepository.findByPhone(anyString())).thenReturn(Optional.empty());

        assertThatThrownBy(() -> authService.login(new LoginRequest("13800000000", "Passw0rd!")))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(20004));
    }

    @Test
    void login_disabledAdmin_throws20005() {
        when(userRepository.findByPhone("13800000000"))
                .thenReturn(Optional.of(user(10L, "ADMIN", 1L, "DISABLED")));
        when(passwordHasher.matches("Admin@123456", "$2a$10$hash")).thenReturn(true);

        assertThatThrownBy(() -> authService.login(new LoginRequest("13800000000", "Admin@123456")))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(20005));
    }
}
