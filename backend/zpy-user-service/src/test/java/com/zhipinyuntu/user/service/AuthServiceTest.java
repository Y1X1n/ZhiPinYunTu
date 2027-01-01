package com.zhipinyuntu.user.service;

import com.zhipinyuntu.common.auth.AuthUser;
import com.zhipinyuntu.common.auth.JwtService;
import com.zhipinyuntu.common.auth.PasswordHasher;
import com.zhipinyuntu.common.error.BizException;
import com.zhipinyuntu.user.domain.AdminRole;
import com.zhipinyuntu.user.domain.User;
import com.zhipinyuntu.user.dto.AuthResponse;
import com.zhipinyuntu.user.dto.LoginRequest;
import com.zhipinyuntu.user.dto.RegisterRequest;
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
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * AuthService 单测（M7_CONTRACTS §0.3 / M8 §1.3）：ADMIN 登录按 admin_role_id 关联角色写 perms claim
 * （角色缺失兜底 ["*"]）；SEEKER / HR 不写 perms；密码错误 20004；禁用 20005；
 * 注册可选验证码开关（register-require-code 默认 false 行为不变；true 时缺失/错误 20009）。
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
    @Mock
    private VerificationCodeService verificationCodeService;

    private JwtService jwtService;
    private AuthService authService;
    private AuthService authServiceRequireCode;

    @BeforeEach
    void setUp() {
        jwtService = new JwtService(SECRET, 24);
        authService = new AuthService(userRepository, passwordHasher, jwtService, adminRoleRepository,
                verificationCodeService, false);
        authServiceRequireCode = new AuthService(userRepository, passwordHasher, jwtService, adminRoleRepository,
                verificationCodeService, true);
    }

    private static User user(long id, String role, Long adminRoleId, String status) {
        return new User(id, "13800000000", "$2a$10$hash", "用户" + id, null, role, status, adminRoleId,
                null, null, T0, T0);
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
    void login_adminWithoutRole_isFailClosedWithEmptyPermissions() {
        when(userRepository.findByPhone("13800000000"))
                .thenReturn(Optional.of(user(10L, "ADMIN", null, "ACTIVE")));
        when(passwordHasher.matches("Admin@123456", "$2a$10$hash")).thenReturn(true);

        AuthResponse response = authService.login(new LoginRequest("13800000000", "Admin@123456"));

        // 角色缺失签发的 Token 不含任何权限点（fail-closed），管理端菜单与接口全部不可用
        assertThat(jwtService.parse(response.token()).permissions()).isEmpty();
        verifyNoInteractions(adminRoleRepository);
    }

    @Test
    void login_adminRoleMissing_isFailClosedWithEmptyPermissions() {
        when(userRepository.findByPhone("13800000000"))
                .thenReturn(Optional.of(user(10L, "ADMIN", 99L, "ACTIVE")));
        when(passwordHasher.matches("Admin@123456", "$2a$10$hash")).thenReturn(true);
        when(adminRoleRepository.findById(99L)).thenReturn(Optional.empty());

        AuthResponse response = authService.login(new LoginRequest("13800000000", "Admin@123456"));

        // 角色缺失签发的 Token 不含任何权限点（fail-closed），管理端菜单与接口全部不可用
        assertThat(jwtService.parse(response.token()).permissions()).isEmpty();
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

    // ------------------------------------------------------------------ register（M8 验证码开关）

    private static User newSeeker(long id, String phone, String nickname) {
        return new User(id, phone, "$2a$10$newhash", nickname, null, "SEEKER", "ACTIVE", null,
                null, null, T0, T0);
    }

    @Test
    void register_passwordOver72Utf8BytesOrInvalidLength_throws10002BeforeCodeAndHash() {
        for (String password : new String[]{"short", "p".repeat(65), "密".repeat(25)}) {
            assertThatThrownBy(() -> authServiceRequireCode.register(
                    new RegisterRequest("13900000001", password, "SEEKER", null, "123456")))
                    .as("password %s", password)
                    .isInstanceOfSatisfying(BizException.class, ex -> {
                        assertThat(ex.getCode()).isEqualTo(10002);
                        assertThat(ex.getMessage()).isEqualTo("密码长度需为 8-64 位");
                    });
        }
        verifyNoInteractions(userRepository, verificationCodeService, passwordHasher);
    }

    @Test
    void register_requireCodeOff_registersWithoutVerificationCode() {
        when(userRepository.existsByPhone("13900000001")).thenReturn(false);
        when(passwordHasher.hash("Passw0rd!")).thenReturn("$2a$10$newhash");
        when(userRepository.insert("13900000001", "$2a$10$newhash", "小明", null, "SEEKER", "ACTIVE"))
                .thenReturn(21L);
        when(userRepository.findById(21L)).thenReturn(Optional.of(newSeeker(21L, "13900000001", "小明")));

        AuthResponse response = authService.register(
                new RegisterRequest(" 13900000001 ", "Passw0rd!", "SEEKER", " 小明 ", null));

        assertThat(response.token()).isNotBlank();
        assertThat(response.user().id()).isEqualTo(21L);
        assertThat(response.user().role()).isEqualTo("SEEKER");
        AuthUser parsed = jwtService.parse(response.token());
        assertThat(parsed.uid()).isEqualTo(21L);
        verifyNoInteractions(verificationCodeService);
    }

    @Test
    void register_requireCodeOn_missingOrWrongCode_throws20009() {
        when(userRepository.existsByPhone("13900000001")).thenReturn(false);

        assertThatThrownBy(() -> authServiceRequireCode.register(
                new RegisterRequest("13900000001", "Passw0rd!", "SEEKER", null, null)))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(20009));
        assertThatThrownBy(() -> authServiceRequireCode.register(
                new RegisterRequest("13900000001", "Passw0rd!", "SEEKER", null, "   ")))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(20009));
        verifyNoInteractions(verificationCodeService, passwordHasher);

        doThrow(new BizException(20009, "验证码错误或已过期"))
                .when(verificationCodeService).verifyAndConsume("13900000001", "REGISTER", "000000");
        assertThatThrownBy(() -> authServiceRequireCode.register(
                new RegisterRequest("13900000001", "Passw0rd!", "SEEKER", null, "000000")))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(20009));
        verify(userRepository, never()).insert(anyString(), anyString(), any(), anyString(), anyString(), anyString());
    }

    @Test
    void register_requireCodeOn_validCode_consumesCodeAndRegisters() {
        when(userRepository.existsByPhone("13900000001")).thenReturn(false);
        doNothing().when(verificationCodeService).verifyAndConsume("13900000001", "REGISTER", "123456");
        when(passwordHasher.hash("Passw0rd!")).thenReturn("$2a$10$newhash");
        when(userRepository.insert("13900000001", "$2a$10$newhash", null, null, "HR", "ACTIVE"))
                .thenReturn(22L);
        when(userRepository.findById(22L)).thenReturn(Optional.of(user(22L, "HR", null, "ACTIVE")));

        AuthResponse response = authServiceRequireCode.register(
                new RegisterRequest("13900000001", "Passw0rd!", "HR", null, " 123456 "));

        assertThat(response.token()).isNotBlank();
        assertThat(response.user().id()).isEqualTo(22L);
        verify(verificationCodeService).verifyAndConsume("13900000001", "REGISTER", "123456");
    }

    @Test
    void register_invalidRoleOrDuplicatePhone_throwsExpectedCodeBeforeVerification() {
        assertThatThrownBy(() -> authServiceRequireCode.register(
                new RegisterRequest("13900000001", "Passw0rd!", "ADMIN", null, "123456")))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(10002));

        when(userRepository.existsByPhone("13900000001")).thenReturn(true);
        assertThatThrownBy(() -> authServiceRequireCode.register(
                new RegisterRequest("13900000001", "Passw0rd!", "SEEKER", null, "123456")))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(20006));
        verifyNoInteractions(verificationCodeService);
    }
}
