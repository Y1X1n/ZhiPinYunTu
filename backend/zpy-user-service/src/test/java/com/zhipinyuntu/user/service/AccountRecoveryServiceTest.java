package com.zhipinyuntu.user.service;

import com.zhipinyuntu.common.auth.PasswordHasher;
import com.zhipinyuntu.common.error.BizException;
import com.zhipinyuntu.user.client.MailClient;
import com.zhipinyuntu.user.client.SmsClient;
import com.zhipinyuntu.user.domain.User;
import com.zhipinyuntu.user.dto.ResetPasswordRequest;
import com.zhipinyuntu.user.dto.SendCodeRequest;
import com.zhipinyuntu.user.dto.SendCodeResponse;
import com.zhipinyuntu.user.repository.UserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Instant;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * AccountRecoveryService 单测（M8 ACC-02 / ACC-06）：
 * 发码（REGISTER 手机号格式 10002 / 已注册 20006 / 短信未配置 21009；RESET 账号不存在或已注销 20008 /
 * 邮箱小写归一 / 邮件未配置 21008 / 短信未配置 21009；冷却 20010；发送失败 21011）与重置密码
 * （账号 20008、新密码 10002、验证码缺失 / 无效 20009、成功更新 BCrypt 密码）。
 */
@ExtendWith(MockitoExtension.class)
class AccountRecoveryServiceTest {

    private static final Instant T0 = Instant.parse("2026-12-21T02:00:00Z");

    @Mock
    private UserRepository userRepository;
    @Mock
    private PasswordHasher passwordHasher;
    @Mock
    private VerificationCodeService verificationCodeService;
    @Mock
    private MailClient mailClient;
    @Mock
    private SmsClient smsClient;

    private AccountRecoveryService service;

    @BeforeEach
    void setUp() {
        service = new AccountRecoveryService(userRepository, passwordHasher, verificationCodeService,
                mailClient, smsClient);
    }

    private static User activeUser(long id, String phone, String email) {
        return new User(id, phone, "$2a$10$hash", "小招", null, "SEEKER", "ACTIVE", null,
                email, null, T0, T0);
    }

    private static User deactivatedUser(long id) {
        return new User(id, "del_" + id + "_1700000000000", "$2a$10$hash", "已注销用户", null, "SEEKER",
                "DISABLED", null, null, T0, T0, T0);
    }

    private static void expectCode(Runnable call, int code) {
        assertThatThrownBy(call::run)
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(code));
    }

    private static VerificationCodeService.ReservedCode reserved(String code, long id) {
        return new VerificationCodeService.ReservedCode(code, id);
    }

    // ------------------------------------------------------------------ 发码：REGISTER

    @Test
    void sendCode_register_smsConfigured_reservesThenSendsCode() {
        when(userRepository.existsByPhone("13900000001")).thenReturn(false);
        when(smsClient.configured()).thenReturn(true);
        when(verificationCodeService.reserveCode("13900000001", "SMS", "REGISTER"))
                .thenReturn(reserved("123456", 71L));

        SendCodeResponse response = service.sendCode(new SendCodeRequest("REGISTER", " 13900000001 "));

        assertThat(response.channel()).isEqualTo("SMS");
        assertThat(response.expiresInSeconds()).isEqualTo(600);
        assertThat(response.cooldownSeconds()).isEqualTo(60);
        verify(verificationCodeService).reserveCode("13900000001", "SMS", "REGISTER");
        verify(smsClient).sendCode("13900000001", "123456", "REGISTER");
        verify(verificationCodeService, never()).revokeCode(71L);
        verifyNoInteractions(mailClient, passwordHasher);
    }

    @Test
    void sendCode_register_invalidPhone_throws10002() {
        for (String phone : new String[]{null, "", "12345", "23900000001"}) {
            expectCode(() -> service.sendCode(new SendCodeRequest("REGISTER", phone)), 10002);
        }
        verifyNoInteractions(userRepository, smsClient, verificationCodeService);
    }

    @Test
    void sendCode_register_phoneRegistered_throws20006() {
        when(userRepository.existsByPhone("13900000001")).thenReturn(true);

        expectCode(() -> service.sendCode(new SendCodeRequest("REGISTER", "13900000001")), 20006);
        verifyNoInteractions(smsClient, verificationCodeService);
    }

    @Test
    void sendCode_register_smsNotConfigured_throws21009() {
        when(userRepository.existsByPhone("13900000001")).thenReturn(false);
        when(smsClient.configured()).thenReturn(false);

        expectCode(() -> service.sendCode(new SendCodeRequest("REGISTER", "13900000001")), 21009);
        verifyNoInteractions(verificationCodeService);
        verify(smsClient, never()).sendCode(anyString(), anyString(), anyString());
    }

    // ------------------------------------------------------------------ 发码：RESET_PASSWORD

    @Test
    void sendCode_reset_email_lowercasedReservesThenSentViaMail() {
        when(userRepository.findByEmail("user@example.com"))
                .thenReturn(Optional.of(activeUser(11L, "13912345678", "user@example.com")));
        when(mailClient.configured()).thenReturn(true);
        when(verificationCodeService.reserveCode("user@example.com", "EMAIL", "RESET_PASSWORD"))
                .thenReturn(reserved("654321", 72L));

        SendCodeResponse response = service.sendCode(
                new SendCodeRequest("RESET_PASSWORD", "  User@Example.COM "));

        assertThat(response.channel()).isEqualTo("EMAIL");
        assertThat(response.expiresInSeconds()).isEqualTo(600);
        assertThat(response.cooldownSeconds()).isEqualTo(60);
        verify(verificationCodeService).reserveCode("user@example.com", "EMAIL", "RESET_PASSWORD");
        ArgumentCaptor<String> textCaptor = ArgumentCaptor.forClass(String.class);
        verify(mailClient).send(eq("user@example.com"), eq("智聘云图 · 重置密码验证码"), textCaptor.capture());
        assertThat(textCaptor.getValue()).contains("654321").contains("10 分钟");
        verify(verificationCodeService, never()).revokeCode(72L);
        verifyNoInteractions(smsClient, passwordHasher);
    }

    @Test
    void sendCode_reset_phone_reservesThenSentViaSms() {
        when(userRepository.findByPhone("13912345678"))
                .thenReturn(Optional.of(activeUser(11L, "13912345678", "user@example.com")));
        when(smsClient.configured()).thenReturn(true);
        when(verificationCodeService.reserveCode("13912345678", "SMS", "RESET_PASSWORD"))
                .thenReturn(reserved("111222", 73L));

        SendCodeResponse response = service.sendCode(new SendCodeRequest("RESET_PASSWORD", "13912345678"));

        assertThat(response.channel()).isEqualTo("SMS");
        verify(verificationCodeService).reserveCode("13912345678", "SMS", "RESET_PASSWORD");
        verify(smsClient).sendCode("13912345678", "111222", "RESET_PASSWORD");
        verifyNoInteractions(mailClient);
    }

    @Test
    void sendCode_reset_accountNotFoundOrDeactivated_throws20008() {
        when(userRepository.findByEmail("nobody@example.com")).thenReturn(Optional.empty());
        expectCode(() -> service.sendCode(
                new SendCodeRequest("RESET_PASSWORD", "nobody@example.com")), 20008);

        when(userRepository.findByPhone("13900009999")).thenReturn(Optional.empty());
        expectCode(() -> service.sendCode(
                new SendCodeRequest("RESET_PASSWORD", "13900009999")), 20008);

        when(userRepository.findByPhone("del_12_1700000000000"))
                .thenReturn(Optional.of(deactivatedUser(12L)));
        expectCode(() -> service.sendCode(
                new SendCodeRequest("RESET_PASSWORD", "del_12_1700000000000")), 20008);

        // 空白账号 → 20008
        expectCode(() -> service.sendCode(new SendCodeRequest("RESET_PASSWORD", "  ")), 20008);
        verifyNoInteractions(mailClient, smsClient, verificationCodeService);
    }

    @Test
    void sendCode_reset_disabledAccount_throws20008() {
        User disabled = new User(13L, "13912345678", "$2a$10$hash", "小招", null, "SEEKER", "DISABLED", null,
                "disabled@example.com", null, T0, T0);
        when(userRepository.findByEmail("disabled@example.com")).thenReturn(Optional.of(disabled));

        expectCode(() -> service.sendCode(
                new SendCodeRequest("RESET_PASSWORD", "disabled@example.com")), 20008);
        verifyNoInteractions(mailClient, smsClient, verificationCodeService);
    }

    @Test
    void sendCode_reset_mailNotConfigured_throws21008() {
        when(userRepository.findByEmail("user@example.com"))
                .thenReturn(Optional.of(activeUser(11L, "13912345678", "user@example.com")));
        when(mailClient.configured()).thenReturn(false);

        expectCode(() -> service.sendCode(
                new SendCodeRequest("RESET_PASSWORD", "user@example.com")), 21008);
        verifyNoInteractions(verificationCodeService);
        verify(mailClient, never()).send(anyString(), anyString(), anyString());
    }

    @Test
    void sendCode_reset_smsNotConfigured_throws21009() {
        when(userRepository.findByPhone("13912345678"))
                .thenReturn(Optional.of(activeUser(11L, "13912345678", null)));
        when(smsClient.configured()).thenReturn(false);

        expectCode(() -> service.sendCode(new SendCodeRequest("RESET_PASSWORD", "13912345678")), 21009);
        verifyNoInteractions(verificationCodeService);
        verify(smsClient, never()).sendCode(anyString(), anyString(), anyString());
    }

    @Test
    void sendCode_cooldown_throws20010AndDoesNotSend() {
        when(userRepository.findByPhone("13912345678"))
                .thenReturn(Optional.of(activeUser(11L, "13912345678", null)));
        when(smsClient.configured()).thenReturn(true);
        when(verificationCodeService.reserveCode("13912345678", "SMS", "RESET_PASSWORD"))
                .thenThrow(new BizException(20010, "验证码发送过于频繁，请稍后再试"));

        expectCode(() -> service.sendCode(new SendCodeRequest("RESET_PASSWORD", "13912345678")), 20010);
        verify(smsClient, never()).sendCode(anyString(), anyString(), anyString());
        verify(verificationCodeService, never()).revokeCode(anyLong());
    }

    @Test
    void sendCode_mailSendFailure_revokesReservationAndThrows21011() {
        when(userRepository.findByEmail("user@example.com"))
                .thenReturn(Optional.of(activeUser(11L, "13912345678", "user@example.com")));
        when(mailClient.configured()).thenReturn(true);
        when(verificationCodeService.reserveCode("user@example.com", "EMAIL", "RESET_PASSWORD"))
                .thenReturn(reserved("654321", 74L));
        doThrow(new RuntimeException("smtp down"))
                .when(mailClient).send(eq("user@example.com"), anyString(), anyString());

        expectCode(() -> service.sendCode(
                new SendCodeRequest("RESET_PASSWORD", "user@example.com")), 21011);
        verify(verificationCodeService).revokeCode(74L);
    }

    @Test
    void sendCode_smsSendFailure_throws21011AndRevokesReservation() {
        when(userRepository.findByPhone("13912345678"))
                .thenReturn(Optional.of(activeUser(11L, "13912345678", null)));
        when(smsClient.configured()).thenReturn(true);
        when(verificationCodeService.reserveCode("13912345678", "SMS", "RESET_PASSWORD"))
                .thenReturn(reserved("654321", 75L));
        doThrow(new SmsClient.SmsSendException("500"))
                .when(smsClient).sendCode("13912345678", "654321", "RESET_PASSWORD");

        expectCode(() -> service.sendCode(new SendCodeRequest("RESET_PASSWORD", "13912345678")), 21011);
        verify(verificationCodeService).revokeCode(75L);
    }

    @Test
    void sendCode_sendFailure_revokesAndAllowsImmediateRetry() {
        when(userRepository.findByPhone("13912345678"))
                .thenReturn(Optional.of(activeUser(11L, "13912345678", null)));
        when(smsClient.configured()).thenReturn(true);
        when(verificationCodeService.reserveCode("13912345678", "SMS", "RESET_PASSWORD"))
                .thenReturn(reserved("654321", 81L), reserved("777888", 82L));
        doThrow(new SmsClient.SmsSendException("500"))
                .doNothing()
                .when(smsClient).sendCode(eq("13912345678"), anyString(), eq("RESET_PASSWORD"));

        expectCode(() -> service.sendCode(new SendCodeRequest("RESET_PASSWORD", "13912345678")), 21011);
        verify(verificationCodeService).revokeCode(81L);

        SendCodeResponse retry = service.sendCode(new SendCodeRequest("RESET_PASSWORD", "13912345678"));

        assertThat(retry.channel()).isEqualTo("SMS");
        verify(smsClient).sendCode("13912345678", "777888", "RESET_PASSWORD");
        verify(verificationCodeService, never()).revokeCode(82L);
    }

    @Test
    void sendCode_sendFailureAndRevokeFailure_stillThrows21011() {
        when(userRepository.findByPhone("13912345678"))
                .thenReturn(Optional.of(activeUser(11L, "13912345678", null)));
        when(smsClient.configured()).thenReturn(true);
        when(verificationCodeService.reserveCode("13912345678", "SMS", "RESET_PASSWORD"))
                .thenReturn(reserved("654321", 83L));
        doThrow(new SmsClient.SmsSendException("500"))
                .when(smsClient).sendCode("13912345678", "654321", "RESET_PASSWORD");
        doThrow(new IllegalStateException("db down"))
                .when(verificationCodeService).revokeCode(83L);

        expectCode(() -> service.sendCode(new SendCodeRequest("RESET_PASSWORD", "13912345678")), 21011);
        verify(verificationCodeService).revokeCode(83L);
    }

    @Test
    void sendCode_invalidScene_throws10002() {
        for (String scene : new String[]{null, "", "LOGIN", "reset_password"}) {
            expectCode(() -> service.sendCode(new SendCodeRequest(scene, "13912345678")), 10002);
        }
        verifyNoInteractions(userRepository, mailClient, smsClient, verificationCodeService);
    }

    // ------------------------------------------------------------------ 重置密码

    @Test
    void resetPassword_success_verifiesCodeAndUpdatesBcryptHash() {
        when(userRepository.findByPhone("13912345678"))
                .thenReturn(Optional.of(activeUser(11L, "13912345678", null)));
        when(passwordHasher.hash("NewPass123")).thenReturn("$2a$10$newhash");

        service.resetPassword(new ResetPasswordRequest("13912345678", "123456", "NewPass123"));

        verify(verificationCodeService).verifyAndConsume("13912345678", "RESET_PASSWORD", "123456");
        verify(userRepository).updatePasswordHash(11L, "$2a$10$newhash");
    }

    @Test
    void resetPassword_emailAccountNormalizedLowercase() {
        when(userRepository.findByEmail("user@example.com"))
                .thenReturn(Optional.of(activeUser(11L, "13912345678", "user@example.com")));
        when(passwordHasher.hash("NewPass123")).thenReturn("$2a$10$newhash");

        service.resetPassword(new ResetPasswordRequest("  User@Example.COM ", "123456", "NewPass123"));

        verify(verificationCodeService).verifyAndConsume("user@example.com", "RESET_PASSWORD", "123456");
        verify(userRepository).updatePasswordHash(11L, "$2a$10$newhash");
    }

    @Test
    void resetPassword_accountNotFoundOrDeactivated_throws20008() {
        when(userRepository.findByEmail("nobody@example.com")).thenReturn(Optional.empty());
        expectCode(() -> service.resetPassword(
                new ResetPasswordRequest("nobody@example.com", "123456", "NewPass123")), 20008);

        expectCode(() -> service.resetPassword(
                new ResetPasswordRequest("", "123456", "NewPass123")), 20008);

        when(userRepository.findByPhone("del_12_1700000000000"))
                .thenReturn(Optional.of(deactivatedUser(12L)));
        expectCode(() -> service.resetPassword(
                new ResetPasswordRequest("del_12_1700000000000", "123456", "NewPass123")), 20008);
        verifyNoInteractions(verificationCodeService, passwordHasher);
    }

    @Test
    void resetPassword_invalidNewPassword_throws10002BeforeCodeCheck() {
        when(userRepository.findByPhone("13912345678"))
                .thenReturn(Optional.of(activeUser(11L, "13912345678", null)));
        for (String pwd : new String[]{null, "", "short", "p".repeat(65), "密".repeat(25)}) {
            expectCode(() -> service.resetPassword(
                    new ResetPasswordRequest("13912345678", "123456", pwd)), 10002);
        }
        verifyNoInteractions(verificationCodeService, passwordHasher);
    }

    @Test
    void resetPassword_missingCode_throws20009WithoutVerifying() {
        when(userRepository.findByPhone("13912345678"))
                .thenReturn(Optional.of(activeUser(11L, "13912345678", null)));

        expectCode(() -> service.resetPassword(
                new ResetPasswordRequest("13912345678", null, "NewPass123")), 20009);
        expectCode(() -> service.resetPassword(
                new ResetPasswordRequest("13912345678", "  ", "NewPass123")), 20009);
        verifyNoInteractions(verificationCodeService, passwordHasher);
        verify(userRepository, never()).updatePasswordHash(anyLong(), anyString());
    }

    @Test
    void resetPassword_invalidCode_propagates20009AndDoesNotUpdatePassword() {
        when(userRepository.findByPhone("13912345678"))
                .thenReturn(Optional.of(activeUser(11L, "13912345678", null)));
        doThrow(new BizException(20009, "验证码错误或已过期"))
                .when(verificationCodeService).verifyAndConsume("13912345678", "RESET_PASSWORD", "000000");

        expectCode(() -> service.resetPassword(
                new ResetPasswordRequest("13912345678", "000000", "NewPass123")), 20009);
        verify(userRepository, never()).updatePasswordHash(anyLong(), anyString());
        verifyNoInteractions(passwordHasher);
    }
}
