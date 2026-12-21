package com.zhipinyuntu.user.service;

import com.zhipinyuntu.common.auth.PasswordHasher;
import com.zhipinyuntu.common.error.BizException;
import com.zhipinyuntu.common.storage.S3StorageClient;
import com.zhipinyuntu.common.storage.StorageException;
import com.zhipinyuntu.user.domain.User;
import com.zhipinyuntu.user.dto.ChangePasswordRequest;
import com.zhipinyuntu.user.dto.DeactivateRequest;
import com.zhipinyuntu.user.dto.InternalUserContactResponse;
import com.zhipinyuntu.user.dto.InternalUserResponse;
import com.zhipinyuntu.user.dto.UpdatePhoneRequest;
import com.zhipinyuntu.user.dto.UpdateProfileRequest;
import com.zhipinyuntu.user.dto.UserResponse;
import com.zhipinyuntu.user.repository.UserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DuplicateKeyException;

import java.time.Instant;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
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
 * UserService 单测：内部按手机号查询用户（M5_CONTRACTS §1.1）、内部联系方式（M8）、
 * 个人中心资料（M8 邮箱：小写归一 / 空串清空 / 非法 10002 / 占用 21010）、更换手机号（10002 / 20004 / 20006）、
 * 账号注销（20004 / 匿名化手机号与随机密码哈希）。
 */
@ExtendWith(MockitoExtension.class)
class UserServiceTest {

    private static final Instant T0 = Instant.parse("2026-12-20T02:00:00Z");

    @Mock
    private UserRepository userRepository;

    @Mock
    private PasswordHasher passwordHasher;

    @Mock
    private S3StorageClient s3StorageClient;

    private UserService service;

    @BeforeEach
    void setUp() {
        service = new UserService(userRepository, passwordHasher, s3StorageClient);
    }

    private static User user() {
        return new User(11L, "13912345678", "$2a$10$hash", "小招", "https://cdn/a.png", "HR", "ACTIVE", null,
                null, null, T0, T0);
    }

    private static User user(long id, String phone, String email, String avatarUrl, String role, String status) {
        return new User(id, phone, "$2a$10$hash", "小招", avatarUrl, role, status, null, email, null, T0, T0);
    }

    // ------------------------------------------------------------------ 内部查询

    @Test
    void getByPhone_invalidPhone_throws10002WithoutQuerying() {
        for (String phone : new String[]{null, "", "   ", "1391234567", "139123456789", "23912345678", "abcdefghijk"}) {
            assertThatThrownBy(() -> service.getByPhone(phone))
                    .as("phone %s", phone)
                    .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(10002));
        }
        verify(userRepository, never()).findByPhone(anyString());
    }

    @Test
    void getByPhone_notFound_throws21001() {
        when(userRepository.findByPhone("13900000000")).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.getByPhone("13900000000"))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(21001));
    }

    @Test
    void getByPhone_found_returnsIdNicknamePhoneRoleStatus() {
        when(userRepository.findByPhone("13912345678")).thenReturn(Optional.of(user()));

        InternalUserResponse response = service.getByPhone(" 13912345678 ");

        assertThat(response.id()).isEqualTo(11L);
        assertThat(response.nickname()).isEqualTo("小招");
        assertThat(response.phone()).isEqualTo("13912345678");
        assertThat(response.role()).isEqualTo("HR");
        assertThat(response.status()).isEqualTo("ACTIVE");
    }

    @Test
    void getContact_found_returnsIdPhoneEmailNicknameStatus() {
        when(userRepository.findById(11L)).thenReturn(Optional.of(
                user(11L, "13912345678", "user@example.com", null, "SEEKER", "ACTIVE")));

        InternalUserContactResponse response = service.getContact(11L);

        assertThat(response.id()).isEqualTo(11L);
        assertThat(response.phone()).isEqualTo("13912345678");
        assertThat(response.email()).isEqualTo("user@example.com");
        assertThat(response.nickname()).isEqualTo("小招");
        assertThat(response.status()).isEqualTo("ACTIVE");
    }

    @Test
    void getContact_notFound_throws21001() {
        when(userRepository.findById(999L)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.getContact(999L))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(21001));
    }

    @Test
    void getContact_deactivatedUser_returnsNullPhoneAndEmail() {
        User deactivated = new User(11L, "del_11_1700000000000", "$2a$10$hash", "已注销用户", null, "SEEKER",
                "DISABLED", null, null, T0, T0, T0);
        when(userRepository.findById(11L)).thenReturn(Optional.of(deactivated));

        InternalUserContactResponse response = service.getContact(11L);

        assertThat(response.id()).isEqualTo(11L);
        assertThat(response.phone()).isNull();
        assertThat(response.email()).isNull();
        assertThat(response.nickname()).isEqualTo("已注销用户");
        assertThat(response.status()).isEqualTo("DISABLED");
    }

    @Test
    void getContact_delPrefixedPhoneWithoutDeactivatedAt_returnsNullPhoneOnly() {
        User anonymized = new User(12L, "del_12_1700000000000", "$2a$10$hash", "小招", null, "HR", "ACTIVE",
                null, "keep@example.com", null, T0, T0);
        when(userRepository.findById(12L)).thenReturn(Optional.of(anonymized));

        InternalUserContactResponse response = service.getContact(12L);

        assertThat(response.phone()).isNull();
        assertThat(response.email()).isEqualTo("keep@example.com");
        assertThat(response.nickname()).isEqualTo("小招");
    }

    // ------------------------------------------------------------------ 个人资料 / 邮箱（M8）

    @Test
    void updateProfile_emailLowercasedTrimmedAndReturned() {
        User before = user(11L, "13912345678", null, null, "HR", "ACTIVE");
        User after = user(11L, "13912345678", "user@example.com", null, "HR", "ACTIVE");
        when(userRepository.findById(11L)).thenReturn(Optional.of(before), Optional.of(after));
        when(userRepository.existsByEmailExcludingId("user@example.com", 11L)).thenReturn(false);

        UserResponse response = service.updateProfile(11L,
                new UpdateProfileRequest(" 新昵称 ", null, "  User@Example.COM "));

        verify(userRepository).updateProfile(11L, "新昵称", null, "user@example.com");
        assertThat(response.email()).isEqualTo("user@example.com");
    }

    @Test
    void updateProfile_blankEmail_clearsToNull() {
        User before = user(11L, "13912345678", "old@example.com", null, "HR", "ACTIVE");
        User after = user(11L, "13912345678", null, null, "HR", "ACTIVE");
        when(userRepository.findById(11L)).thenReturn(Optional.of(before), Optional.of(after));

        UserResponse response = service.updateProfile(11L, new UpdateProfileRequest(null, null, "   "));

        verify(userRepository).updateProfile(11L, "小招", null, null);
        assertThat(response.email()).isNull();
    }

    @Test
    void updateProfile_nullEmail_keepsExistingValue() {
        User before = user(11L, "13912345678", "keep@example.com", "https://cdn/a.png", "HR", "ACTIVE");
        when(userRepository.findById(11L)).thenReturn(Optional.of(before));

        UserResponse response = service.updateProfile(11L, new UpdateProfileRequest("小招2", null, null));

        verify(userRepository).updateProfile(11L, "小招2", "https://cdn/a.png", "keep@example.com");
        assertThat(response.email()).isEqualTo("keep@example.com");
    }

    @Test
    void updateProfile_invalidEmail_throws10002() {
        User before = user(11L, "13912345678", null, null, "HR", "ACTIVE");
        when(userRepository.findById(11L)).thenReturn(Optional.of(before));
        String tooLong = "a".repeat(95) + "@x.com";
        for (String email : new String[]{"not-an-email", "a@b", "a@b.c", "a b@c.com", "a@@b.com", tooLong}) {
            assertThatThrownBy(() -> service.updateProfile(11L, new UpdateProfileRequest(null, null, email)))
                    .as("email %s", email)
                    .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(10002));
        }
        verify(userRepository, never()).updateProfile(anyLong(), anyString(), anyString(), anyString());
    }

    @Test
    void updateProfile_emailUsedByAnother_throws21010() {
        User before = user(11L, "13912345678", null, null, "HR", "ACTIVE");
        when(userRepository.findById(11L)).thenReturn(Optional.of(before));
        when(userRepository.existsByEmailExcludingId("taken@example.com", 11L)).thenReturn(true);

        assertThatThrownBy(() -> service.updateProfile(11L,
                new UpdateProfileRequest(null, null, "taken@example.com")))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(21010));
        verify(userRepository, never()).updateProfile(anyLong(), anyString(), anyString(), anyString());
    }

    @Test
    void updateProfile_duplicateKeyRace_throws21010() {
        User before = user(11L, "13912345678", null, null, "HR", "ACTIVE");
        when(userRepository.findById(11L)).thenReturn(Optional.of(before));
        when(userRepository.existsByEmailExcludingId("race@example.com", 11L)).thenReturn(false);
        when(userRepository.updateProfile(11L, "小招", null, "race@example.com"))
                .thenThrow(new DuplicateKeyException("uk_users_email_lower"));

        assertThatThrownBy(() -> service.updateProfile(11L,
                new UpdateProfileRequest(null, null, "race@example.com")))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(21010));
    }

    @Test
    void updateProfile_disabledUser_throws20005() {
        when(userRepository.findById(11L)).thenReturn(Optional.of(
                user(11L, "13912345678", null, null, "HR", "DISABLED")));

        assertThatThrownBy(() -> service.updateProfile(11L, new UpdateProfileRequest("新昵称", null, null)))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(20005));
    }

    // ------------------------------------------------------------------ 更换手机号（M8）

    @Test
    void changePhone_invalidPhone_throws10002BeforePasswordCheck() {
        when(userRepository.findById(11L)).thenReturn(Optional.of(user()));
        for (String phone : new String[]{null, "", "12345", "23912345678", "139123456789"}) {
            assertThatThrownBy(() -> service.changePhone(11L, new UpdatePhoneRequest(phone, "Passw0rd!")))
                    .as("phone %s", phone)
                    .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(10002));
        }
        verifyNoInteractions(passwordHasher);
    }

    @Test
    void changePhone_wrongPassword_throws20004WithMessage() {
        when(userRepository.findById(11L)).thenReturn(Optional.of(user()));
        when(passwordHasher.matches("wrong", "$2a$10$hash")).thenReturn(false);

        assertThatThrownBy(() -> service.changePhone(11L, new UpdatePhoneRequest("13900002222", "wrong")))
                .isInstanceOfSatisfying(BizException.class, ex -> {
                    assertThat(ex.getCode()).isEqualTo(20004);
                    assertThat(ex.getMessage()).isEqualTo("密码错误");
                });
        verify(userRepository, never()).updatePhone(anyLong(), anyString());
    }

    @Test
    void changePhone_sameAsCurrent_throws10002() {
        when(userRepository.findById(11L)).thenReturn(Optional.of(user()));
        when(passwordHasher.matches("Passw0rd!", "$2a$10$hash")).thenReturn(true);

        assertThatThrownBy(() -> service.changePhone(11L, new UpdatePhoneRequest("13912345678", "Passw0rd!")))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(10002));
        verify(userRepository, never()).updatePhone(anyLong(), anyString());
    }

    @Test
    void changePhone_taken_throws20006() {
        when(userRepository.findById(11L)).thenReturn(Optional.of(user()));
        when(passwordHasher.matches("Passw0rd!", "$2a$10$hash")).thenReturn(true);
        when(userRepository.existsByPhone("13900002222")).thenReturn(true);

        assertThatThrownBy(() -> service.changePhone(11L, new UpdatePhoneRequest("13900002222", "Passw0rd!")))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(20006));
        verify(userRepository, never()).updatePhone(anyLong(), anyString());
    }

    @Test
    void changePhone_success_updatesAndReturnsLatestUser() {
        User before = user();
        User after = new User(11L, "13900002222", "$2a$10$hash", "小招", "https://cdn/a.png", "HR", "ACTIVE", null,
                null, null, T0, T0);
        when(userRepository.findById(11L)).thenReturn(Optional.of(before), Optional.of(after));
        when(passwordHasher.matches("Passw0rd!", "$2a$10$hash")).thenReturn(true);
        when(userRepository.existsByPhone(" 13900002222 ".trim())).thenReturn(false);

        UserResponse response = service.changePhone(11L, new UpdatePhoneRequest(" 13900002222 ", "Passw0rd!"));

        verify(userRepository).updatePhone(11L, "13900002222");
        assertThat(response.phone()).isEqualTo("13900002222");
    }

    @Test
    void changePhone_duplicateKeyRace_throws20006() {
        when(userRepository.findById(11L)).thenReturn(Optional.of(user()));
        when(passwordHasher.matches("Passw0rd!", "$2a$10$hash")).thenReturn(true);
        when(userRepository.existsByPhone("13900002222")).thenReturn(false);
        when(userRepository.updatePhone(11L, "13900002222")).thenThrow(new DuplicateKeyException("uk_users_phone"));

        assertThatThrownBy(() -> service.changePhone(11L, new UpdatePhoneRequest("13900002222", "Passw0rd!")))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(20006));
    }

    // ------------------------------------------------------------------ 账号注销（M8）

    @Test
    void deactivate_wrongPassword_throws20004WithoutChanging() {
        when(userRepository.findById(11L)).thenReturn(Optional.of(user()));
        when(passwordHasher.matches("wrong", "$2a$10$hash")).thenReturn(false);

        assertThatThrownBy(() -> service.deactivate(11L, new DeactivateRequest("wrong")))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(20004));
        verify(userRepository, never()).deactivate(anyLong(), anyString(), anyString());
    }

    @Test
    void deactivate_success_anonymizesPhoneAndWritesRandomPasswordHash() {
        when(userRepository.findById(11L)).thenReturn(Optional.of(user()));
        when(passwordHasher.matches("Passw0rd!", "$2a$10$hash")).thenReturn(true);
        when(passwordHasher.hash(anyString())).thenReturn("$2a$10$randomhash");

        service.deactivate(11L, new DeactivateRequest("Passw0rd!"));

        ArgumentCaptor<String> phoneCaptor = ArgumentCaptor.forClass(String.class);
        verify(userRepository).deactivate(eq(11L), phoneCaptor.capture(), eq("$2a$10$randomhash"));
        assertThat(phoneCaptor.getValue()).matches("del_11_\\d{13,}");
        // 外部头像 URL 不是本站对象存储 key：不触发删除
        verify(s3StorageClient, never()).delete(anyString());
    }

    @Test
    void deactivate_success_deletesCurrentAvatarObjectBestEffort() {
        User withAvatar = user(11L, "13912345678", null,
                "/api/user/files/public/user/avatar/11/a.png", "HR", "ACTIVE");
        when(userRepository.findById(11L)).thenReturn(Optional.of(withAvatar));
        when(passwordHasher.matches("Passw0rd!", "$2a$10$hash")).thenReturn(true);
        when(passwordHasher.hash(anyString())).thenReturn("$2a$10$randomhash");

        service.deactivate(11L, new DeactivateRequest("Passw0rd!"));

        verify(userRepository).deactivate(eq(11L), anyString(), eq("$2a$10$randomhash"));
        verify(s3StorageClient).delete("user/avatar/11/a.png");
    }

    @Test
    void deactivate_avatarDeleteFailure_stillSucceeds() {
        User withAvatar = user(11L, "13912345678", null,
                "/api/user/files/public/user/avatar/11/a.png", "HR", "ACTIVE");
        when(userRepository.findById(11L)).thenReturn(Optional.of(withAvatar));
        when(passwordHasher.matches("Passw0rd!", "$2a$10$hash")).thenReturn(true);
        when(passwordHasher.hash(anyString())).thenReturn("$2a$10$randomhash");
        doThrow(new StorageException("s3 down")).when(s3StorageClient).delete("user/avatar/11/a.png");

        assertThatCode(() -> service.deactivate(11L, new DeactivateRequest("Passw0rd!")))
                .doesNotThrowAnyException();

        verify(userRepository).deactivate(eq(11L), anyString(), eq("$2a$10$randomhash"));
    }

    @Test
    void deactivate_disabledUser_throws20005() {
        when(userRepository.findById(11L)).thenReturn(Optional.of(
                user(11L, "13912345678", null, null, "HR", "DISABLED")));

        assertThatThrownBy(() -> service.deactivate(11L, new DeactivateRequest("Passw0rd!")))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(20005));
        verifyNoInteractions(passwordHasher);
    }

    // ------------------------------------------------------------------ 修改密码（M8 / 密码策略）

    @Test
    void changePassword_wrongOldPassword_throws20004WithoutValidatingNewOrUpdating() {
        when(userRepository.findById(11L)).thenReturn(Optional.of(user()));
        when(passwordHasher.matches("wrong", "$2a$10$hash")).thenReturn(false);

        assertThatThrownBy(() -> service.changePassword(11L, new ChangePasswordRequest("wrong", "short")))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(20004));
        verify(userRepository, never()).updatePasswordHash(anyLong(), anyString());
        verify(passwordHasher, never()).hash(anyString());
    }

    @Test
    void changePassword_invalidNewPassword_throws10002BeforeHashing() {
        when(userRepository.findById(11L)).thenReturn(Optional.of(user()));
        when(passwordHasher.matches("Passw0rd!", "$2a$10$hash")).thenReturn(true);

        for (String pwd : new String[]{"short", "p".repeat(65), "密".repeat(25), null}) {
            assertThatThrownBy(() -> service.changePassword(11L, new ChangePasswordRequest("Passw0rd!", pwd)))
                    .as("newPassword %s", pwd)
                    .isInstanceOfSatisfying(BizException.class, ex -> {
                        assertThat(ex.getCode()).isEqualTo(10002);
                        assertThat(ex.getMessage()).isEqualTo("密码长度需为 8-64 位");
                    });
        }
        verify(userRepository, never()).updatePasswordHash(anyLong(), anyString());
        verify(passwordHasher, never()).hash(anyString());
    }

    @Test
    void changePassword_success_updatesPasswordHash() {
        when(userRepository.findById(11L)).thenReturn(Optional.of(user()));
        when(passwordHasher.matches("Passw0rd!", "$2a$10$hash")).thenReturn(true);
        when(passwordHasher.hash("NewPass123")).thenReturn("$2a$10$newhash");

        service.changePassword(11L, new ChangePasswordRequest("Passw0rd!", "NewPass123"));

        verify(userRepository).updatePasswordHash(11L, "$2a$10$newhash");
    }
}
