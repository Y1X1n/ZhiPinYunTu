package com.zhipinyuntu.user.service;

import com.zhipinyuntu.common.auth.IssuedToken;
import com.zhipinyuntu.common.auth.JwtService;
import com.zhipinyuntu.common.auth.PasswordHasher;
import com.zhipinyuntu.common.error.BizException;
import com.zhipinyuntu.common.error.CommonErrorCode;
import com.zhipinyuntu.user.domain.User;
import com.zhipinyuntu.user.domain.UserRole;
import com.zhipinyuntu.user.domain.UserStatus;
import com.zhipinyuntu.user.dto.AuthResponse;
import com.zhipinyuntu.user.dto.LoginRequest;
import com.zhipinyuntu.user.dto.RegisterRequest;
import com.zhipinyuntu.user.dto.UserResponse;
import com.zhipinyuntu.user.repository.UserRepository;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.OffsetDateTime;
import java.time.ZoneId;

/**
 * 认证业务（ACC-01 注册 / ACC-02 登录）：手机号 + 密码，BCrypt 存库，HS256 JWT 会话。
 *
 * @author zhipinyuntu
 */
@Service
public class AuthService {

    private final UserRepository userRepository;
    private final PasswordHasher passwordHasher;
    private final JwtService jwtService;

    public AuthService(UserRepository userRepository, PasswordHasher passwordHasher, JwtService jwtService) {
        this.userRepository = userRepository;
        this.passwordHasher = passwordHasher;
        this.jwtService = jwtService;
    }

    /**
     * 注册（ACC-01）：仅允许注册 SEEKER / HR（禁止 ADMIN）；手机号重复返回 20006；成功后自动登录返回 Token。
     */
    @Transactional
    public AuthResponse register(RegisterRequest request) {
        String role = request.role();
        if (!UserRole.SEEKER.name().equals(role) && !UserRole.HR.name().equals(role)) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "角色仅支持 SEEKER 或 HR");
        }
        String phone = request.phone().trim();
        if (userRepository.existsByPhone(phone)) {
            throw new BizException(CommonErrorCode.PHONE_ALREADY_REGISTERED);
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
        IssuedToken issued = jwtService.createToken(user.id(), user.role());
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
