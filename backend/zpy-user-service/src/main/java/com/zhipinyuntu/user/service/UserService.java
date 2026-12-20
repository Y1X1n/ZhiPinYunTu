package com.zhipinyuntu.user.service;

import com.zhipinyuntu.common.auth.PasswordHasher;
import com.zhipinyuntu.common.error.BizException;
import com.zhipinyuntu.common.error.CommonErrorCode;
import com.zhipinyuntu.user.domain.User;
import com.zhipinyuntu.user.domain.UserStatus;
import com.zhipinyuntu.user.dto.ChangePasswordRequest;
import com.zhipinyuntu.user.dto.InternalUserResponse;
import com.zhipinyuntu.user.dto.UpdateProfileRequest;
import com.zhipinyuntu.user.dto.UserResponse;
import com.zhipinyuntu.user.error.UserErrorCode;
import com.zhipinyuntu.user.repository.UserRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.regex.Pattern;

/**
 * 个人中心业务（ACC-04）：查看资料、修改昵称/头像、修改密码；
 * 以及内部按手机号查询用户（M5_CONTRACTS §1.1）。
 *
 * @author zhipinyuntu
 */
@Service
public class UserService {

    private static final Pattern PHONE_PATTERN = Pattern.compile("^1[3-9]\\d{9}$");

    private final UserRepository userRepository;
    private final PasswordHasher passwordHasher;

    public UserService(UserRepository userRepository, PasswordHasher passwordHasher) {
        this.userRepository = userRepository;
        this.passwordHasher = passwordHasher;
    }

    /**
     * 按手机号查询用户（内部接口 M5_CONTRACTS §1.1）：手机号非 11 位合法格式 → 10002；不存在 → 21001。
     */
    @Transactional(readOnly = true)
    public InternalUserResponse getByPhone(String phone) {
        String trimmed = phone == null ? "" : phone.trim();
        if (!PHONE_PATTERN.matcher(trimmed).matches()) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "手机号格式不正确");
        }
        User user = userRepository.findByPhone(trimmed)
                .orElseThrow(() -> new BizException(UserErrorCode.USER_NOT_FOUND));
        return InternalUserResponse.from(user);
    }

    public UserResponse getMe(long uid) {
        return UserResponse.from(requireActiveUser(uid));
    }

    /**
     * 修改昵称 / 头像：null 表示不修改；传空串表示清空（置为 null）。
     */
    @Transactional
    public UserResponse updateProfile(long uid, UpdateProfileRequest request) {
        User user = requireActiveUser(uid);
        String nickname = request.nickname() != null ? trimToNull(request.nickname()) : user.nickname();
        String avatarUrl = request.avatarUrl() != null ? trimToNull(request.avatarUrl()) : user.avatarUrl();
        userRepository.updateProfile(uid, nickname, avatarUrl);
        return userRepository.findById(uid)
                .map(UserResponse::from)
                .orElseThrow(() -> new BizException(CommonErrorCode.UNAUTHENTICATED));
    }

    /**
     * 修改密码：旧密码不匹配返回 20004；新密码 BCrypt 存储。
     */
    @Transactional
    public void changePassword(long uid, ChangePasswordRequest request) {
        User user = requireActiveUser(uid);
        if (!passwordHasher.matches(request.oldPassword(), user.passwordHash())) {
            throw new BizException(CommonErrorCode.INVALID_CREDENTIALS);
        }
        userRepository.updatePasswordHash(uid, passwordHasher.hash(request.newPassword()));
    }

    private User requireActiveUser(long uid) {
        User user = userRepository.findById(uid)
                .orElseThrow(() -> new BizException(CommonErrorCode.UNAUTHENTICATED));
        if (!UserStatus.ACTIVE.name().equals(user.status())) {
            throw new BizException(CommonErrorCode.ACCOUNT_DISABLED);
        }
        return user;
    }

    private static String trimToNull(String value) {
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }
}
