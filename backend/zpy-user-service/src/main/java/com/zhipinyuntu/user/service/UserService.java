package com.zhipinyuntu.user.service;

import com.zhipinyuntu.common.auth.PasswordHasher;
import com.zhipinyuntu.common.error.BizException;
import com.zhipinyuntu.common.error.CommonErrorCode;
import com.zhipinyuntu.common.storage.S3StorageClient;
import com.zhipinyuntu.user.domain.User;
import com.zhipinyuntu.user.domain.UserStatus;
import com.zhipinyuntu.user.dto.ChangePasswordRequest;
import com.zhipinyuntu.user.dto.DeactivateRequest;
import com.zhipinyuntu.user.dto.InternalUserContactResponse;
import com.zhipinyuntu.user.dto.InternalUserResponse;
import com.zhipinyuntu.user.dto.UpdatePhoneRequest;
import com.zhipinyuntu.user.dto.UpdateProfileRequest;
import com.zhipinyuntu.user.dto.UserResponse;
import com.zhipinyuntu.user.error.UserErrorCode;
import com.zhipinyuntu.user.repository.UserRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Locale;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * 个人中心业务（ACC-04 / M8 ACC-04 / ACC-05）：查看资料、修改昵称/头像/邮箱、更换手机号、修改密码、账号注销；
 * 以及内部按手机号查询用户（M5_CONTRACTS §1.1）与内部联系方式查询（M8）。
 *
 * @author zhipinyuntu
 */
@Service
public class UserService {

    private static final Logger log = LoggerFactory.getLogger(UserService.class);

    private static final Pattern PHONE_PATTERN = Pattern.compile("^1[3-9]\\d{9}$");
    private static final Pattern EMAIL_PATTERN =
            Pattern.compile("^[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}$");
    private static final int EMAIL_MAX_LENGTH = 100;

    private final UserRepository userRepository;
    private final PasswordHasher passwordHasher;
    private final S3StorageClient s3StorageClient;

    public UserService(UserRepository userRepository, PasswordHasher passwordHasher,
                       S3StorageClient s3StorageClient) {
        this.userRepository = userRepository;
        this.passwordHasher = passwordHasher;
        this.s3StorageClient = s3StorageClient;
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

    /**
     * 内部按用户 id 查询联系方式（M8 {@code GET /api/user/internal/users/{id}/contact}）：
     * 返回 {@code {id, phone, email, nickname, status}}；不存在 → 21001。
     */
    @Transactional(readOnly = true)
    public InternalUserContactResponse getContact(long id) {
        User user = userRepository.findById(id)
                .orElseThrow(() -> new BizException(UserErrorCode.USER_NOT_FOUND));
        return InternalUserContactResponse.from(user);
    }

    public UserResponse getMe(long uid) {
        return UserResponse.from(requireActiveUser(uid));
    }

    /**
     * 修改昵称 / 头像 / 邮箱（M8 扩展）：null 表示不修改；昵称/头像传空串表示清空（置为 null）；
     * 邮箱去空白小写，空串表示清空，格式非法（10002）或被其他用户占用（21010）则拒绝。
     */
    @Transactional
    public UserResponse updateProfile(long uid, UpdateProfileRequest request) {
        User user = requireActiveUser(uid);
        String nickname = request.nickname() != null ? trimToNull(request.nickname()) : user.nickname();
        String avatarUrl = request.avatarUrl() != null ? trimToNull(request.avatarUrl()) : user.avatarUrl();
        String email = user.email();
        if (request.email() != null) {
            String trimmed = request.email().trim();
            if (trimmed.isEmpty()) {
                email = null;
            } else {
                String normalized = trimmed.toLowerCase(Locale.ROOT);
                if (normalized.length() > EMAIL_MAX_LENGTH || !EMAIL_PATTERN.matcher(normalized).matches()) {
                    throw new BizException(CommonErrorCode.PARAM_INVALID, "邮箱格式不正确");
                }
                if (userRepository.existsByEmailExcludingId(normalized, uid)) {
                    throw new BizException(UserErrorCode.EMAIL_ALREADY_USED);
                }
                email = normalized;
            }
        }
        try {
            userRepository.updateProfile(uid, nickname, avatarUrl, email);
        } catch (DuplicateKeyException ex) {
            // 并发绑定同一邮箱：唯一索引 uk_users_email_lower 兜底
            throw new BizException(UserErrorCode.EMAIL_ALREADY_USED);
        }
        return userRepository.findById(uid)
                .map(UserResponse::from)
                .orElseThrow(() -> new BizException(CommonErrorCode.UNAUTHENTICATED));
    }

    /**
     * 更换手机号（M8）：手机号格式不合法 10002；密码错误 → 20004「密码错误」；
     * 与当前手机号相同 10002；已被占用 20006；成功返回最新用户信息。
     */
    @Transactional
    public UserResponse changePhone(long uid, UpdatePhoneRequest request) {
        User user = requireActiveUser(uid);
        String newPhone = request.newPhone() == null ? "" : request.newPhone().trim();
        if (!PHONE_PATTERN.matcher(newPhone).matches()) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "手机号格式不正确");
        }
        if (request.password() == null || !passwordHasher.matches(request.password(), user.passwordHash())) {
            throw new BizException(CommonErrorCode.INVALID_CREDENTIALS, "密码错误");
        }
        if (newPhone.equals(user.phone())) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "新手机号不能与当前手机号相同");
        }
        if (userRepository.existsByPhone(newPhone)) {
            throw new BizException(CommonErrorCode.PHONE_ALREADY_REGISTERED);
        }
        try {
            userRepository.updatePhone(uid, newPhone);
        } catch (DuplicateKeyException ex) {
            throw new BizException(CommonErrorCode.PHONE_ALREADY_REGISTERED);
        }
        return userRepository.findById(uid)
                .map(UserResponse::from)
                .orElseThrow(() -> new BizException(CommonErrorCode.UNAUTHENTICATED));
    }

    /**
     * 账号注销（M8）：密码错误 → 20004；置 DISABLED、记录 deactivated_at、手机号匿名化为
     * {@code del_{id}_{epochMillis}}、昵称置「已注销用户」、清空头像与邮箱、写入随机密码哈希。
     */
    @Transactional
    public void deactivate(long uid, DeactivateRequest request) {
        User user = requireActiveUser(uid);
        if (request.password() == null || !passwordHasher.matches(request.password(), user.passwordHash())) {
            throw new BizException(CommonErrorCode.INVALID_CREDENTIALS);
        }
        String anonymizedPhone = "del_" + uid + "_" + System.currentTimeMillis();
        // BCrypt 仅接受 ≤72 字节的明文：随机 UUID（36 字符）保证旧密码不可再匹配
        String randomSecret = UUID.randomUUID().toString();
        userRepository.deactivate(uid, anonymizedPhone, passwordHasher.hash(randomSecret));
        // 注销后清理头像 S3 对象（best-effort，失败仅记日志不影响注销结果）
        deleteAvatarQuietly(uid, user.avatarUrl());
    }

    /**
     * 修改密码：旧密码不匹配返回 20004；新密码按 {@link PasswordPolicy} 校验（10002）；BCrypt 存储。
     */
    @Transactional
    public void changePassword(long uid, ChangePasswordRequest request) {
        User user = requireActiveUser(uid);
        if (!passwordHasher.matches(request.oldPassword(), user.passwordHash())) {
            throw new BizException(CommonErrorCode.INVALID_CREDENTIALS);
        }
        PasswordPolicy.requireValid(request.newPassword());
        userRepository.updatePasswordHash(uid, passwordHasher.hash(request.newPassword()));
    }

    /**
     * 注销时删除头像对象：仅处理本站公开头像 URL，失败只记日志。
     */
    private void deleteAvatarQuietly(long uid, String avatarUrl) {
        String key = UserAvatarService.keyFromAvatarUrl(avatarUrl);
        if (key == null) {
            return;
        }
        try {
            s3StorageClient.delete(key);
        } catch (RuntimeException ex) {
            log.warn("注销账号清理头像对象失败: uid={}, key={}, error={}", uid, key, ex.getClass().getSimpleName());
        }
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
