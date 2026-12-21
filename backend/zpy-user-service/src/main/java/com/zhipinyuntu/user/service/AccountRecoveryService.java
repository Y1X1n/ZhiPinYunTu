package com.zhipinyuntu.user.service;

import com.zhipinyuntu.common.auth.PasswordHasher;
import com.zhipinyuntu.common.error.BizException;
import com.zhipinyuntu.common.error.CommonErrorCode;
import com.zhipinyuntu.user.client.MailClient;
import com.zhipinyuntu.user.client.SmsClient;
import com.zhipinyuntu.user.domain.User;
import com.zhipinyuntu.user.domain.UserStatus;
import com.zhipinyuntu.user.dto.ResetPasswordRequest;
import com.zhipinyuntu.user.dto.SendCodeRequest;
import com.zhipinyuntu.user.dto.SendCodeResponse;
import com.zhipinyuntu.user.error.UserErrorCode;
import com.zhipinyuntu.user.repository.UserRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Locale;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * 验证码发送与找回密码业务（M8 ACC-02 / ACC-06）。
 *
 * <ul>
 *   <li>{@code POST /api/user/auth/code}：REGISTER 发短信（手机号格式 10002 / 已注册 20006）；
 *       RESET_PASSWORD 查账号（不存在或已注销 20008），含 {@code @} 走邮件（未配置 21008），否则走短信（未配置 21009）；</li>
 *   <li>冷却 60s（20010）、上游发送失败（21011）；</li>
 *   <li>{@code POST /api/user/auth/password/reset}：账号归一、新密码 8-64（10002）、验证码校验（20009）、
 *       成功后更新 BCrypt 密码。</li>
 *   <li>日志不打印验证码 / 密码明文，账号脱敏。</li>
 * </ul>
 *
 * @author zhipinyuntu
 */
@Service
public class AccountRecoveryService {

    private static final Logger log = LoggerFactory.getLogger(AccountRecoveryService.class);

    private static final Pattern PHONE_PATTERN = Pattern.compile("^1[3-9]\\d{9}$");
    private static final String MAIL_SUBJECT_RESET = "智聘云图 · 重置密码验证码";
    private static final String MAIL_SUBJECT_REGISTER = "智聘云图 · 注册验证码";

    private final UserRepository userRepository;
    private final PasswordHasher passwordHasher;
    private final VerificationCodeService verificationCodeService;
    private final MailClient mailClient;
    private final SmsClient smsClient;

    public AccountRecoveryService(UserRepository userRepository, PasswordHasher passwordHasher,
                                  VerificationCodeService verificationCodeService,
                                  MailClient mailClient, SmsClient smsClient) {
        this.userRepository = userRepository;
        this.passwordHasher = passwordHasher;
        this.verificationCodeService = verificationCodeService;
        this.mailClient = mailClient;
        this.smsClient = smsClient;
    }

    /**
     * 发送验证码（M8 {@code POST /api/user/auth/code}）。
     *
     * <p>不加事务：上游通道发送（SMTP / HTTP，最长数秒）期间不占用数据库连接。</p>
     */
    public SendCodeResponse sendCode(SendCodeRequest request) {
        String scene = normalizeScene(request == null ? null : request.scene());
        String account = request == null || request.account() == null ? "" : request.account().trim();
        if (VerificationCodeService.SCENE_REGISTER.equals(scene)) {
            if (!PHONE_PATTERN.matcher(account).matches()) {
                throw new BizException(CommonErrorCode.PARAM_INVALID, "手机号格式不正确");
            }
            if (userRepository.existsByPhone(account)) {
                throw new BizException(CommonErrorCode.PHONE_ALREADY_REGISTERED);
            }
            return sendSmsCode(scene, account, account);
        }
        // RESET_PASSWORD
        String target = normalizeResetTarget(account);
        if (target.isEmpty()) {
            throw new BizException(UserErrorCode.ACCOUNT_NOT_FOUND);
        }
        boolean emailAccount = target.contains("@");
        User user = findResetAccount(target, emailAccount)
                .orElseThrow(() -> new BizException(UserErrorCode.ACCOUNT_NOT_FOUND));
        if (isAccountUnavailable(user)) {
            throw new BizException(UserErrorCode.ACCOUNT_NOT_FOUND);
        }
        if (emailAccount) {
            return sendEmailCode(scene, user, target);
        }
        return sendSmsCode(scene, user.phone(), target);
    }

    /**
     * 重置密码（M8 {@code POST /api/user/auth/password/reset}）。
     */
    @Transactional
    public void resetPassword(ResetPasswordRequest request) {
        String account = request == null || request.account() == null ? "" : request.account().trim();
        String target = normalizeResetTarget(account);
        if (target.isEmpty()) {
            throw new BizException(UserErrorCode.ACCOUNT_NOT_FOUND);
        }
        boolean emailAccount = target.contains("@");
        User user = findResetAccount(target, emailAccount)
                .orElseThrow(() -> new BizException(UserErrorCode.ACCOUNT_NOT_FOUND));
        if (isAccountUnavailable(user)) {
            throw new BizException(UserErrorCode.ACCOUNT_NOT_FOUND);
        }
        String newPassword = request.newPassword();
        PasswordPolicy.requireValid(newPassword);
        String code = request.code() == null ? "" : request.code().trim();
        if (code.isEmpty()) {
            throw new BizException(UserErrorCode.VERIFICATION_CODE_INVALID);
        }
        verificationCodeService.verifyAndConsume(target, VerificationCodeService.SCENE_RESET_PASSWORD, code);
        userRepository.updatePasswordHash(user.id(), passwordHasher.hash(newPassword));
        log.info("用户重置密码成功: uid={}", user.id());
    }

    // ------------------------------------------------------------------ helpers

    private SendCodeResponse sendEmailCode(String scene, User user, String target) {
        if (!mailClient.configured()) {
            throw new BizException(UserErrorCode.MAIL_NOT_CONFIGURED);
        }
        // 先占位（独立短事务：咨询锁 + 冷却校验 + 插入哈希）并提交，再执行外部 SMTP 发送
        VerificationCodeService.ReservedCode reserved = verificationCodeService.reserveCode(
                target, VerificationCodeService.CHANNEL_EMAIL, scene);
        String subject = VerificationCodeService.SCENE_REGISTER.equals(scene)
                ? MAIL_SUBJECT_REGISTER : MAIL_SUBJECT_RESET;
        String text = buildMailText(reserved.code(), scene);
        try {
            mailClient.send(target, subject, text);
        } catch (RuntimeException ex) {
            revokeQuietly(reserved.id(), scene, target);
            log.warn("验证码邮件发送失败 scene={} target={} error={}", scene,
                    VerificationCodeService.maskTarget(target), ex.getClass().getSimpleName());
            throw new BizException(UserErrorCode.CODE_SEND_FAILED);
        }
        log.info("验证码已发送 scene={} channel={} target={} uid={}", scene,
                VerificationCodeService.CHANNEL_EMAIL, VerificationCodeService.maskTarget(target), user.id());
        return new SendCodeResponse(VerificationCodeService.CHANNEL_EMAIL,
                (int) VerificationCodeService.EXPIRE_SECONDS, (int) VerificationCodeService.COOLDOWN_SECONDS);
    }

    private SendCodeResponse sendSmsCode(String scene, String phone, String target) {
        if (!smsClient.configured()) {
            throw new BizException(UserErrorCode.SMS_NOT_CONFIGURED);
        }
        // 先占位（独立短事务：咨询锁 + 冷却校验 + 插入哈希）并提交，再执行外部短信发送
        VerificationCodeService.ReservedCode reserved = verificationCodeService.reserveCode(
                target, VerificationCodeService.CHANNEL_SMS, scene);
        try {
            smsClient.sendCode(phone, reserved.code(), scene);
        } catch (RuntimeException ex) {
            revokeQuietly(reserved.id(), scene, target);
            log.warn("验证码短信发送失败 scene={} phone={} error={}", scene,
                    VerificationCodeService.maskTarget(target), ex.getClass().getSimpleName());
            throw new BizException(UserErrorCode.CODE_SEND_FAILED);
        }
        log.info("验证码已发送 scene={} channel={} target={}", scene,
                VerificationCodeService.CHANNEL_SMS, VerificationCodeService.maskTarget(target));
        return new SendCodeResponse(VerificationCodeService.CHANNEL_SMS,
                (int) VerificationCodeService.EXPIRE_SECONDS, (int) VerificationCodeService.COOLDOWN_SECONDS);
    }

    /**
     * 发送失败后撤销占位（best-effort）：撤销失败仅记日志，仍按 21011 返回。
     */
    private void revokeQuietly(long reservationId, String scene, String target) {
        try {
            verificationCodeService.revokeCode(reservationId);
        } catch (RuntimeException ex) {
            log.warn("撤销验证码占位失败 scene={} target={} error={}", scene,
                    VerificationCodeService.maskTarget(target), ex.getClass().getSimpleName());
        }
    }

    private Optional<User> findResetAccount(String target, boolean emailAccount) {
        return emailAccount ? userRepository.findByEmail(target) : userRepository.findByPhone(target);
    }

    private static boolean isAccountUnavailable(User user) {
        return user.deactivatedAt() != null || !UserStatus.ACTIVE.name().equals(user.status());
    }

    private static String normalizeScene(String scene) {
        String value = scene == null ? "" : scene.trim();
        if (!VerificationCodeService.SCENE_REGISTER.equals(value)
                && !VerificationCodeService.SCENE_RESET_PASSWORD.equals(value)) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "scene 仅支持 REGISTER 或 RESET_PASSWORD");
        }
        return value;
    }

    /**
     * RESET 场景账号归一：去空白；含 {@code @} 视为邮箱并转小写。
     */
    private static String normalizeResetTarget(String account) {
        String trimmed = account == null ? "" : account.trim();
        if (trimmed.contains("@")) {
            return trimmed.toLowerCase(Locale.ROOT);
        }
        return trimmed;
    }

    private static String buildMailText(String code, String scene) {
        String action = VerificationCodeService.SCENE_REGISTER.equals(scene) ? "注册账号" : "重置密码";
        return "您好：\n\n"
                + "您正在进行" + action + "操作，验证码为：" + code + "，10 分钟内有效。\n"
                + "如非本人操作，请忽略本邮件，切勿将验证码告知他人。\n\n"
                + "——智聘云图（本邮件由系统自动发送，请勿直接回复）";
    }
}
