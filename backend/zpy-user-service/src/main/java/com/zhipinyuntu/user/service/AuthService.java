package com.zhipinyuntu.user.service;

import com.zhipinyuntu.common.auth.IssuedToken;
import com.zhipinyuntu.common.auth.JwtService;
import com.zhipinyuntu.common.auth.PasswordHasher;
import com.zhipinyuntu.common.error.BizException;
import com.zhipinyuntu.common.error.CommonErrorCode;
import com.zhipinyuntu.user.domain.AdminRole;
import com.zhipinyuntu.user.domain.User;
import com.zhipinyuntu.user.domain.UserRole;
import com.zhipinyuntu.user.domain.UserStatus;
import com.zhipinyuntu.user.dto.AuthResponse;
import com.zhipinyuntu.user.dto.LoginRequest;
import com.zhipinyuntu.user.dto.RegisterRequest;
import com.zhipinyuntu.user.dto.UserResponse;
import com.zhipinyuntu.user.error.UserErrorCode;
import com.zhipinyuntu.user.repository.AdminRoleRepository;
import com.zhipinyuntu.user.repository.UserRepository;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.List;

/**
 * 认证业务（ACC-01 注册 / ACC-02 登录）：手机号 + 密码，BCrypt 存库，HS256 JWT 会话。
 *
 * <p>M7_CONTRACTS §0.3：ADMIN 登录时按 {@code admin_role_id} 关联角色权限写入 Token {@code perms} claim
 * （角色缺失兜底 {@code ["*"]}）；SEEKER / HR 不写 {@code perms}。</p>
 *
 * <p>M8：当 {@code zpy.auth.register-require-code=true} 时，注册必须提供并校验 REGISTER 场景短信验证码
 * （对手机号校验，缺失 / 错误 → 20009）；默认 false 行为与现状完全一致。</p>
 *
 * @author zhipinyuntu
 */
@Service
public class AuthService {

    private final UserRepository userRepository;
    private final PasswordHasher passwordHasher;
    private final JwtService jwtService;
    private final AdminRoleRepository adminRoleRepository;
    private final VerificationCodeService verificationCodeService;
    private final boolean registerRequireCode;

    public AuthService(UserRepository userRepository, PasswordHasher passwordHasher, JwtService jwtService,
                       AdminRoleRepository adminRoleRepository,
                       VerificationCodeService verificationCodeService,
                       @Value("${zpy.auth.register-require-code:false}") boolean registerRequireCode) {
        this.userRepository = userRepository;
        this.passwordHasher = passwordHasher;
        this.jwtService = jwtService;
        this.adminRoleRepository = adminRoleRepository;
        this.verificationCodeService = verificationCodeService;
        this.registerRequireCode = registerRequireCode;
    }

    /**
     * 注册（ACC-01）：仅允许注册 SEEKER / HR（禁止 ADMIN）；手机号重复返回 20006；成功后自动登录返回 Token。
     * M8：开启 {@code register-require-code} 时校验 REGISTER 场景短信验证码（缺失 / 错误 → 20009）。
     */
    @Transactional
    public AuthResponse register(RegisterRequest request) {
        String role = request.role();
        if (!UserRole.SEEKER.name().equals(role) && !UserRole.HR.name().equals(role)) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "角色仅支持 SEEKER 或 HR");
        }
        PasswordPolicy.requireValid(request.password());
        String phone = request.phone().trim();
        if (userRepository.existsByPhone(phone)) {
            throw new BizException(CommonErrorCode.PHONE_ALREADY_REGISTERED);
        }
        if (registerRequireCode) {
            String code = request.code() == null ? "" : request.code().trim();
            if (code.isEmpty()) {
                throw new BizException(UserErrorCode.VERIFICATION_CODE_INVALID);
            }
            verificationCodeService.verifyAndConsume(phone, VerificationCodeService.SCENE_REGISTER, code);
        }
        String passwordHash = passwordHasher.hash(request.password());
        long uid;
        try {
            uid = userRepository.insert(phone, passwordHash, trimToNull(request.nickname()), null,
                    role, UserStatus.ACTIVE.name());
        } catch (DuplicateKeyException ex) {
            // 并发注册同一手机号：唯一约束 uk_users_phone 兜底
            throw new BizException(CommonErrorCode.PHONE_ALREADY_REGISTERED);
        }
        User user = userRepository.findById(uid)
                .orElseThrow(() -> new BizException(CommonErrorCode.INTERNAL_ERROR));
        return issueToken(user);
    }

    /**
     * 登录（ACC-02）：手机号不存在或密码错误返回 20004；账号非 ACTIVE 返回 20005。
     */
    public AuthResponse login(LoginRequest request) {
        User user = userRepository.findByPhone(request.phone().trim())
                .orElseThrow(() -> new BizException(CommonErrorCode.INVALID_CREDENTIALS));
        if (!passwordHasher.matches(request.password(), user.passwordHash())) {
            throw new BizException(CommonErrorCode.INVALID_CREDENTIALS);
        }
        if (!UserStatus.ACTIVE.name().equals(user.status())) {
            throw new BizException(CommonErrorCode.ACCOUNT_DISABLED);
        }
        return issueToken(user);
    }

    private AuthResponse issueToken(User user) {
        IssuedToken issued;
        if (UserRole.ADMIN.name().equals(user.role())) {
            // ADMIN：按绑定角色取权限点写入 Token；角色缺失（未绑定 / 已删除）时 fail-closed 给空权限，
            // 绝不能兜底成全部权限（否则误删角色即变相提权为超级管理员）
            List<String> permissions = user.adminRoleId() == null
                    ? List.of()
                    : adminRoleRepository.findById(user.adminRoleId())
                            .map(AdminRole::permissions)
                            .orElse(List.of());
            issued = jwtService.createToken(user.id(), user.role(), permissions);
        } else {
            issued = jwtService.createToken(user.id(), user.role());
        }
        OffsetDateTime expiresAt = OffsetDateTime.ofInstant(issued.expiresAt(), ZoneId.systemDefault());
        return new AuthResponse(issued.token(), expiresAt, UserResponse.from(user));
    }

    private static String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }
}
