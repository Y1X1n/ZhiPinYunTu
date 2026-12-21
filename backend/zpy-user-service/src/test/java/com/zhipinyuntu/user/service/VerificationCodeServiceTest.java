package com.zhipinyuntu.user.service;

import com.zhipinyuntu.common.error.BizException;
import com.zhipinyuntu.user.domain.VerificationCode;
import com.zhipinyuntu.user.error.UserErrorCode;
import com.zhipinyuntu.user.repository.VerificationCodeRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * VerificationCodeService 单测（M8 ACC-02 / ACC-06）：
 * 6 位数字、SHA-256 存储格式、冷却 60s（20010）、10 分钟有效期语义、错误 attempts+1（≥5 失效，20009）、
 * 成功后标记 used 并作废同 target+scene 其它未用码。
 */
@ExtendWith(MockitoExtension.class)
class VerificationCodeServiceTest {

    private static final String TARGET = "user@example.com";
    private static final String SCENE = "RESET_PASSWORD";
    private static final String CODE = "123456";

    @Mock
    private VerificationCodeRepository repository;

    private VerificationCodeService service;

    @BeforeEach
    void setUp() {
        service = new VerificationCodeService(repository);
    }

    private static VerificationCode record(long id, String codeHash, Instant expiresAt, boolean used, int attempts,
                                           Instant createdAt) {
        return new VerificationCode(id, TARGET, "EMAIL", SCENE, codeHash, expiresAt, used, attempts, createdAt);
    }

    // ------------------------------------------------------------------ 生成 / 哈希

    @Test
    void generateCode_isSixDigits() {
        for (int i = 0; i < 200; i++) {
            assertThat(service.generateCode()).matches("\\d{6}");
        }
    }

    @Test
    void hashCode_isLowercaseHexSha256OfCodeTargetScene() throws Exception {
        String expected = hex(sha256(CODE + ":" + TARGET + ":" + SCENE));

        String actual = VerificationCodeService.hashCode(CODE, TARGET, SCENE);

        assertThat(actual).isEqualTo(expected);
        assertThat(actual).hasSize(64).matches("[0-9a-f]{64}");
        assertThat(VerificationCodeService.hashCode("000000", TARGET, SCENE)).isNotEqualTo(actual);
        assertThat(VerificationCodeService.hashCode(CODE, "other@example.com", SCENE)).isNotEqualTo(actual);
        assertThat(VerificationCodeService.hashCode(CODE, TARGET, "REGISTER")).isNotEqualTo(actual);
    }

    @Test
    void saveCode_insertsHashWithTenMinuteExpiry() {
        Instant before = Instant.now();

        service.saveCode(TARGET, "EMAIL", SCENE, CODE);

        ArgumentCaptor<String> hashCaptor = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<Instant> expiresCaptor = ArgumentCaptor.forClass(Instant.class);
        verify(repository).insert(eq(TARGET), eq("EMAIL"), eq(SCENE), hashCaptor.capture(),
                expiresCaptor.capture());
        assertThat(hashCaptor.getValue()).isEqualTo(VerificationCodeService.hashCode(CODE, TARGET, SCENE));
        assertThat(hashCaptor.getValue()).doesNotContain(CODE);
        Instant exp = expiresCaptor.getValue();
        assertThat(exp).isAfterOrEqualTo(before.plusSeconds(599));
        assertThat(exp).isBeforeOrEqualTo(Instant.now().plusSeconds(601));
    }

    // ------------------------------------------------------------------ 冷却

    @Test
    void checkCooldown_within60s_throws20010() {
        Instant now = Instant.now();
        when(repository.findLatest(TARGET, SCENE)).thenReturn(Optional.of(
                record(1L, "hash", now.plusSeconds(600), false, 0, now.minusSeconds(30))));

        assertThatThrownBy(() -> service.checkCooldown(TARGET, SCENE))
                .isInstanceOfSatisfying(BizException.class, ex -> {
                    assertThat(ex.getCode()).isEqualTo(20010);
                    assertThat(ex.getMessage()).isEqualTo(UserErrorCode.CODE_SEND_TOO_FREQUENT.message());
                });
    }

    @Test
    void checkCooldown_after60sOrNoRecord_allows() {
        Instant now = Instant.now();
        when(repository.findLatest(TARGET, SCENE)).thenReturn(Optional.of(
                record(1L, "hash", now.minusSeconds(500), true, 0, now.minusSeconds(61))));

        service.checkCooldown(TARGET, SCENE);

        when(repository.findLatest(TARGET, SCENE)).thenReturn(Optional.empty());
        service.checkCooldown(TARGET, SCENE);
    }

    // ------------------------------------------------------------------ 校验

    @Test
    void verifyAndConsume_blankCode_throws20009WithoutQuerying() {
        for (String code : new String[]{null, "", "   "}) {
            assertThatThrownBy(() -> service.verifyAndConsume(TARGET, SCENE, code))
                    .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(20009));
        }
        verifyNoInteractions(repository);
    }

    @Test
    void verifyAndConsume_noRecord_expiredOrUsed_throws20009() {
        when(repository.findLatestUnusedUnexpired(TARGET, SCENE)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.verifyAndConsume(TARGET, SCENE, CODE))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(20009));
        verify(repository, never()).markUsed(anyLong());
    }

    @Test
    void verifyAndConsume_attemptsReachedMax_throws20009WithoutIncrement() {
        Instant now = Instant.now();
        when(repository.findLatestUnusedUnexpired(TARGET, SCENE)).thenReturn(Optional.of(
                record(7L, VerificationCodeService.hashCode(CODE, TARGET, SCENE), now.plusSeconds(300),
                        false, 5, now.minusSeconds(10))));

        assertThatThrownBy(() -> service.verifyAndConsume(TARGET, SCENE, CODE))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(20009));
        verify(repository, never()).incrementAttempts(anyLong());
        verify(repository, never()).markUsed(anyLong());
    }

    @Test
    void verifyAndConsume_wrongCode_incrementsAttemptsAndThrows20009() {
        Instant now = Instant.now();
        when(repository.findLatestUnusedUnexpired(TARGET, SCENE)).thenReturn(Optional.of(
                record(7L, VerificationCodeService.hashCode(CODE, TARGET, SCENE), now.plusSeconds(300),
                        false, 4, now.minusSeconds(10))));

        assertThatThrownBy(() -> service.verifyAndConsume(TARGET, SCENE, "000000"))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(20009));
        verify(repository).incrementAttempts(7L);
        verify(repository, never()).markUsed(anyLong());
        verify(repository, never()).markAllUsed(anyString(), anyString());
    }

    @Test
    void verifyAndConsume_success_marksUsedAndInvalidatesOtherCodes() {
        Instant now = Instant.now();
        when(repository.findLatestUnusedUnexpired(TARGET, SCENE)).thenReturn(Optional.of(
                record(7L, VerificationCodeService.hashCode(CODE, TARGET, SCENE), now.plusSeconds(300),
                        false, 2, now.minusSeconds(10))));

        service.verifyAndConsume(TARGET, SCENE, " " + CODE + " ");

        verify(repository).markUsed(7L);
        verify(repository).markAllUsed(TARGET, SCENE);
        verify(repository, never()).incrementAttempts(anyLong());
    }

    @Test
    void maskTarget_masksEmailAndPhone() {
        assertThat(VerificationCodeService.maskTarget("user@example.com")).isEqualTo("u***@example.com");
        assertThat(VerificationCodeService.maskTarget("13912345678")).isEqualTo("139****5678");
        assertThat(VerificationCodeService.maskTarget(null)).isEqualTo("****");
        assertThat(VerificationCodeService.maskTarget("a@b.com")).isEqualTo("*@b.com");
    }

    private static byte[] sha256(String raw) throws Exception {
        return MessageDigest.getInstance("SHA-256").digest(raw.getBytes(StandardCharsets.UTF_8));
    }

    private static String hex(byte[] bytes) {
        StringBuilder sb = new StringBuilder();
        for (byte b : bytes) {
            sb.append(String.format("%02x", b));
        }
        return sb.toString();
    }
}
