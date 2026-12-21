package com.zhipinyuntu.user.service;

import com.zhipinyuntu.common.error.BizException;
import com.zhipinyuntu.user.domain.VerificationCode;
import com.zhipinyuntu.user.error.UserErrorCode;
import com.zhipinyuntu.user.repository.VerificationCodeRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Instant;

/**
 * 验证码生命周期（M8 ACC-02 / ACC-06）：
 *
 * <ul>
 *   <li>6 位数字（{@link SecureRandom}）；</li>
 *   <li>同一 {@code target + scene} 发送冷却 60s（20010）；有效期 10 分钟（600s）；</li>
 *   <li>仅存 {@code sha256(code + ":" + target + ":" + scene)}（十六进制），不落明文；</li>
 *   <li>校验取最新未用未过期记录：错误 {@code attempts + 1}（≥ 5 次即失效），
 *       成功后标记 used 并作废同 target + scene 其它未用码；</li>
 *   <li>日志不打印验证码明文。</li>
 * </ul>
 *
 * @author zhipinyuntu
 */
@Service
public class VerificationCodeService {

    private static final Logger log = LoggerFactory.getLogger(VerificationCodeService.class);

    /** 场景：注册。 */
    public static final String SCENE_REGISTER = "REGISTER";
    /** 场景：找回密码。 */
    public static final String SCENE_RESET_PASSWORD = "RESET_PASSWORD";
    /** 渠道：邮件。 */
    public static final String CHANNEL_EMAIL = "EMAIL";
    /** 渠道：短信。 */
    public static final String CHANNEL_SMS = "SMS";

    /** 验证码位数。 */
    public static final int CODE_LENGTH = 6;
    /** 重发冷却（秒）。 */
    public static final long COOLDOWN_SECONDS = 60;
    /** 有效期（秒）：10 分钟。 */
    public static final long EXPIRE_SECONDS = 600;
    /** 最大错误尝试次数（达到即失效）。 */
    public static final int MAX_ATTEMPTS = 5;

    private static final int CODE_BOUND = 1_000_000;
    private static final char[] HEX = "0123456789abcdef".toCharArray();

    private final VerificationCodeRepository repository;
    private final SecureRandom secureRandom = new SecureRandom();

    public VerificationCodeService(VerificationCodeRepository repository) {
        this.repository = repository;
    }

    /**
     * 生成 6 位数字验证码（前导零补齐）。
     */
    public String generateCode() {
        int value = secureRandom.nextInt(CODE_BOUND);
        return String.format("%06d", value);
    }

    /**
     * 发送冷却校验：同一 target + scene 最近一条记录在 60s 内 → 20010。
     */
    public void checkCooldown(String target, String scene) {
        repository.findLatest(target, scene).ifPresent(latest -> {
            if (latest.createdAt().plusSeconds(COOLDOWN_SECONDS).isAfter(Instant.now())) {
                throw new BizException(UserErrorCode.CODE_SEND_TOO_FREQUENT);
            }
        });
    }

    /**
     * 保存验证码（仅存哈希；有效期 10 分钟）。
     */
    public void saveCode(String target, String channel, String scene, String code) {
        String codeHash = hashCode(code, target, scene);
        Instant expiresAt = Instant.now().plusSeconds(EXPIRE_SECONDS);
        repository.insert(target, channel, scene, codeHash, expiresAt);
    }

    /**
     * 校验并消费验证码：
     * <ul>
     *   <li>缺失 / 无可用记录（不存在、已用、已过期、尝试 ≥ 5 次）→ 20009；</li>
     *   <li>不匹配：attempts + 1 后 20009；</li>
     *   <li>成功：当前记录标记 used，并作废同一 target + scene 其它未用验证码。</li>
     * </ul>
     */
    public void verifyAndConsume(String target, String scene, String code) {
        String provided = code == null ? "" : code.trim();
        if (provided.isEmpty()) {
            throw new BizException(UserErrorCode.VERIFICATION_CODE_INVALID);
        }
        VerificationCode latest = repository.findLatestUnusedUnexpired(target, scene)
                .orElseThrow(() -> new BizException(UserErrorCode.VERIFICATION_CODE_INVALID));
        if (latest.attempts() >= MAX_ATTEMPTS) {
            throw new BizException(UserErrorCode.VERIFICATION_CODE_INVALID);
        }
        String expected = hashCode(provided, target, scene);
        if (!MessageDigest.isEqual(expected.getBytes(StandardCharsets.UTF_8),
                latest.codeHash().getBytes(StandardCharsets.UTF_8))) {
            repository.incrementAttempts(latest.id());
            log.info("验证码校验失败 scene={} target={} attempts={}", scene, maskTarget(target),
                    latest.attempts() + 1);
            throw new BizException(UserErrorCode.VERIFICATION_CODE_INVALID);
        }
        repository.markUsed(latest.id());
        repository.markAllUsed(target, scene);
    }

    /**
     * 验证码哈希：{@code sha256(code + ":" + target + ":" + scene)} 小写十六进制（64 字符）。
     */
    public static String hashCode(String code, String target, String scene) {
        String raw = code + ":" + target + ":" + scene;
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] bytes = digest.digest(raw.getBytes(StandardCharsets.UTF_8));
            char[] out = new char[bytes.length * 2];
            for (int i = 0; i < bytes.length; i++) {
                int v = bytes[i] & 0xFF;
                out[i * 2] = HEX[v >>> 4];
                out[i * 2 + 1] = HEX[v & 0x0F];
            }
            return new String(out);
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 不可用", ex);
        }
    }

    /**
     * 日志脱敏：不打印完整邮箱 / 手机号。
     */
    public static String maskTarget(String target) {
        if (target == null) {
            return "****";
        }
        int at = target.indexOf('@');
        if (at >= 0) {
            String name = target.substring(0, at);
            String domain = target.substring(at);
            if (name.length() <= 1) {
                return "*" + domain;
            }
            return name.charAt(0) + "***" + domain;
        }
        if (target.length() < 7) {
            return "****";
        }
        return target.substring(0, 3) + "****" + target.substring(target.length() - 4);
    }
}
