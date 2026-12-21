package com.zhipinyuntu.user.service;

import com.zhipinyuntu.common.error.BizException;
import com.zhipinyuntu.common.storage.S3StorageClient;
import com.zhipinyuntu.common.storage.StorageException;
import com.zhipinyuntu.user.domain.User;
import com.zhipinyuntu.user.dto.UserResponse;
import com.zhipinyuntu.user.repository.UserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.mock.web.MockMultipartFile;

import java.time.Instant;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * UserAvatarService 单测（M8 个人中心）：
 * 头像类型 / 大小 / 上传失败（60001 / 60005 / 60004）、S3 key 规则 {@code user/avatar/{uid}/{uuid}.{ext}}、
 * avatar_url 更新为 {@code /api/user/files/public/user/avatar/...}、公开文件前缀限制（仅 user/avatar/，否则 10002）。
 */
@ExtendWith(MockitoExtension.class)
class UserAvatarServiceTest {

    private static final Instant T0 = Instant.parse("2026-12-21T02:00:00Z");
    private static final byte[] PNG = new byte[]{(byte) 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 1, 2, 3};
    private static final byte[] JPEG = new byte[]{(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xE0, 1, 2};
    private static final byte[] WEBP = new byte[]{'R', 'I', 'F', 'F', 1, 2, 3, 4, 'W', 'E', 'B', 'P', 5};

    @Mock
    private UserRepository userRepository;
    @Mock
    private S3StorageClient s3StorageClient;

    private UserAvatarService service;

    @BeforeEach
    void setUp() {
        service = new UserAvatarService(userRepository, s3StorageClient);
    }

    private static User activeUser() {
        return new User(11L, "13912345678", "$2a$10$hash", "小招", null, "SEEKER", "ACTIVE", null,
                null, null, T0, T0);
    }

    @Test
    void upload_png_savesToUserAvatarKeyAndUpdatesAvatarUrl() {
        when(userRepository.findById(11L)).thenReturn(Optional.of(activeUser()), Optional.of(
                new User(11L, "13912345678", "$2a$10$hash", "小招",
                        "/api/user/files/public/user/avatar/11/placeholder.png", "SEEKER", "ACTIVE", null,
                        null, null, T0, T0)));
        MockMultipartFile file = new MockMultipartFile("file", "avatar.PNG", "image/png", PNG);

        UserResponse response = service.uploadAvatar(11L, file);

        ArgumentCaptor<String> keyCaptor = ArgumentCaptor.forClass(String.class);
        verify(s3StorageClient).put(keyCaptor.capture(), eq(PNG), eq("image/png"));
        assertThat(keyCaptor.getValue()).matches("user/avatar/11/[0-9a-f-]{36}\\.png");

        ArgumentCaptor<String> urlCaptor = ArgumentCaptor.forClass(String.class);
        verify(userRepository).updateAvatar(eq(11L), urlCaptor.capture());
        assertThat(urlCaptor.getValue()).isEqualTo("/api/user/files/public/" + keyCaptor.getValue());
        assertThat(response.id()).isEqualTo(11L);
    }

    @Test
    void upload_jpgJpegWebp_allowedWithExpectedKeyExtension() {
        for (String[] pair : new String[][]{
                {"a.jpg", "jpg", "image/jpeg", null},
                {"a.jpeg", "jpeg", "image/jpeg", null},
                {"a.webp", "webp", "image/webp", null}}) {
            clearInvocations(s3StorageClient, userRepository);
            byte[] data = "jpg".equals(pair[1]) || "jpeg".equals(pair[1]) ? JPEG : WEBP;
            when(userRepository.findById(11L)).thenReturn(Optional.of(activeUser()));
            MockMultipartFile file = new MockMultipartFile("file", pair[0], pair[2], data);

            service.uploadAvatar(11L, file);

            ArgumentCaptor<String> keyCaptor = ArgumentCaptor.forClass(String.class);
            verify(s3StorageClient).put(keyCaptor.capture(), eq(data), eq(pair[2]));
            assertThat(keyCaptor.getValue()).matches("user/avatar/11/[0-9a-f-]{36}\\." + pair[1]);
            verify(userRepository).updateAvatar(eq(11L), anyString());
        }
    }

    @Test
    void upload_withExistingAvatar_updatesUrlThenDeletesOldObject() {
        User oldAvatarUser = new User(11L, "13912345678", "$2a$10$hash", "小招",
                "/api/user/files/public/user/avatar/11/old.png", "SEEKER", "ACTIVE", null,
                null, null, T0, T0);
        when(userRepository.findById(11L)).thenReturn(Optional.of(oldAvatarUser), Optional.of(oldAvatarUser));
        MockMultipartFile file = new MockMultipartFile("file", "new.png", "image/png", PNG);

        service.uploadAvatar(11L, file);

        ArgumentCaptor<String> urlCaptor = ArgumentCaptor.forClass(String.class);
        InOrder order = inOrder(userRepository, s3StorageClient);
        order.verify(userRepository).updateAvatar(eq(11L), urlCaptor.capture());
        order.verify(s3StorageClient).delete("user/avatar/11/old.png");
        assertThat(urlCaptor.getValue()).matches("/api/user/files/public/user/avatar/11/[0-9a-f-]{36}\\.png");
    }

    @Test
    void upload_oldAvatarDeleteFailure_stillReturnsUpdatedUser() {
        User oldAvatarUser = new User(11L, "13912345678", "$2a$10$hash", "小招",
                "/api/user/files/public/user/avatar/11/old.png", "SEEKER", "ACTIVE", null,
                null, null, T0, T0);
        when(userRepository.findById(11L)).thenReturn(Optional.of(oldAvatarUser), Optional.of(oldAvatarUser));
        doThrow(new StorageException("s3 down")).when(s3StorageClient).delete("user/avatar/11/old.png");

        assertThatCode(() -> service.uploadAvatar(11L,
                new MockMultipartFile("file", "new.png", "image/png", PNG)))
                .doesNotThrowAnyException();
        verify(userRepository).updateAvatar(eq(11L), anyString());
    }

    @Test
    void upload_externalAvatarUrl_notDeleted() {
        User external = new User(11L, "13912345678", "$2a$10$hash", "小招",
                "https://cdn.example.com/a.png", "SEEKER", "ACTIVE", null, null, null, T0, T0);
        when(userRepository.findById(11L)).thenReturn(Optional.of(external));

        service.uploadAvatar(11L, new MockMultipartFile("file", "new.png", "image/png", PNG));

        verify(s3StorageClient, never()).delete(anyString());
    }

    @Test
    void upload_unsupportedTypeOrFakeExtension_throws60001() {
        when(userRepository.findById(11L)).thenReturn(Optional.of(activeUser()));

        assertThatThrownBy(() -> service.uploadAvatar(11L,
                new MockMultipartFile("file", "a.gif", "image/gif", new byte[]{'G', 'I', 'F', '8'})))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(60001));
        assertThatThrownBy(() -> service.uploadAvatar(11L,
                new MockMultipartFile("file", "noext", "image/png", PNG)))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(60001));
        assertThatThrownBy(() -> service.uploadAvatar(11L,
                new MockMultipartFile("file", "fake.png", "image/png", "hello".getBytes())))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(60001));
        verifyNoInteractions(s3StorageClient);
        verify(userRepository, never()).updateAvatar(anyLong(), anyString());
    }

    @Test
    void upload_oversize_throws60005() {
        when(userRepository.findById(11L)).thenReturn(Optional.of(activeUser()));
        byte[] big = new byte[(int) UserAvatarService.MAX_FILE_SIZE_BYTES + 1];
        big[0] = (byte) 0x89;
        big[1] = 0x50;
        big[2] = 0x4E;
        big[3] = 0x47;
        big[4] = 0x0D;
        big[5] = 0x0A;
        big[6] = 0x1A;
        big[7] = 0x0A;

        assertThatThrownBy(() -> service.uploadAvatar(11L,
                new MockMultipartFile("file", "big.png", "image/png", big)))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(60005));
        verifyNoInteractions(s3StorageClient);
    }

    @Test
    void upload_emptyFile_throws10002() {
        when(userRepository.findById(11L)).thenReturn(Optional.of(activeUser()));

        assertThatThrownBy(() -> service.uploadAvatar(11L,
                new MockMultipartFile("file", "empty.png", "image/png", new byte[0])))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(10002));
        verifyNoInteractions(s3StorageClient);
    }

    @Test
    void upload_storageFailure_throws60004() {
        when(userRepository.findById(11L)).thenReturn(Optional.of(activeUser()));
        doThrow(new StorageException("s3 down")).when(s3StorageClient).put(anyString(), any(), anyString());

        assertThatThrownBy(() -> service.uploadAvatar(11L,
                new MockMultipartFile("file", "a.png", "image/png", PNG)))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(60004));
        verify(userRepository, never()).updateAvatar(anyLong(), anyString());
    }

    @Test
    void upload_disabledUser_throws20005() {
        User disabled = new User(11L, "13912345678", "$2a$10$hash", "小招", null, "SEEKER", "DISABLED", null,
                null, null, T0, T0);
        when(userRepository.findById(11L)).thenReturn(Optional.of(disabled));

        assertThatThrownBy(() -> service.uploadAvatar(11L,
                new MockMultipartFile("file", "a.png", "image/png", PNG)))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(20005));
        verifyNoInteractions(s3StorageClient);
    }

    @Test
    void loadPublicFile_avatarPrefix_returnsBytesAndContentType() {
        when(s3StorageClient.get("user/avatar/11/a.png")).thenReturn(PNG);

        UserAvatarService.PublicFile file = service.loadPublicFile("/user/avatar/11/a.png");

        assertThat(file.data()).isEqualTo(PNG);
        assertThat(file.contentType()).isEqualTo("image/png");

        when(s3StorageClient.get("user/avatar/11/a.jpg")).thenReturn(JPEG);
        assertThat(service.loadPublicFile("user/avatar/11/a.jpg").contentType()).isEqualTo("image/jpeg");
        when(s3StorageClient.get("user/avatar/11/a.jpeg")).thenReturn(JPEG);
        assertThat(service.loadPublicFile("user/avatar/11/a.jpeg").contentType()).isEqualTo("image/jpeg");
        when(s3StorageClient.get("user/avatar/11/a.webp")).thenReturn(WEBP);
        assertThat(service.loadPublicFile("user/avatar/11/a.webp").contentType()).isEqualTo("image/webp");
    }

    @Test
    void loadPublicFile_otherPrefixOrMissing_throws10002FileNotFound() {
        for (String key : new String[]{null, "", "/", "/company/logo/x.png", "company/logo/x.png",
                "user/avatar/../company/cert/x.png", "/user/other/a.png", "user/avatar/",
                "user/avatar/11/a.gif", "user/avatar/11/a.svg", "user/avatar/11/noext",
                "user/avatar/11/a.png/extra", "user/avatar/11\\a.png", "user/avatar/11/a\n.png",
                "user/avatar/11/a\u0000.png"}) {
            assertThatThrownBy(() -> service.loadPublicFile(key))
                    .as("key %s", key)
                    .isInstanceOfSatisfying(BizException.class, ex -> {
                        assertThat(ex.getCode()).isEqualTo(10002);
                        assertThat(ex.getMessage()).isEqualTo("文件不存在");
                    });
        }
        verifyNoInteractions(s3StorageClient);
    }

    @Test
    void loadPublicFile_emptyObject_throws10002() {
        when(s3StorageClient.get("user/avatar/11/empty.png")).thenReturn(new byte[0]);

        assertThatThrownBy(() -> service.loadPublicFile("user/avatar/11/empty.png"))
                .isInstanceOfSatisfying(BizException.class, ex -> {
                    assertThat(ex.getCode()).isEqualTo(10002);
                    assertThat(ex.getMessage()).isEqualTo("文件不存在");
                });
    }

    @Test
    void keyFromAvatarUrl_derivesKeyOnlyFromValidPublicAvatarUrls() {
        assertThat(UserAvatarService.keyFromAvatarUrl(
                "/api/user/files/public/user/avatar/11/a.png")).isEqualTo("user/avatar/11/a.png");
        assertThat(UserAvatarService.keyFromAvatarUrl(
                " /api/user/files/public/user/avatar/11/a.webp ")).isEqualTo("user/avatar/11/a.webp");
        assertThat(UserAvatarService.keyFromAvatarUrl("https://cdn/a.png")).isNull();
        assertThat(UserAvatarService.keyFromAvatarUrl(null)).isNull();
        assertThat(UserAvatarService.keyFromAvatarUrl(
                "/api/user/files/public/company/logo/a.png")).isNull();
        assertThat(UserAvatarService.keyFromAvatarUrl(
                "/api/user/files/public/user/avatar/../company/logo/a.png")).isNull();
        assertThat(UserAvatarService.keyFromAvatarUrl(
                "/api/user/files/public/user/avatar/")).isNull();
        assertThat(UserAvatarService.keyFromAvatarUrl(
                "/api/user/files/public/user/avatar/11/a.gif")).isNull();
        assertThat(UserAvatarService.keyFromAvatarUrl(
                "/api/user/files/public/user/avatar/11/a\\b.png")).isNull();
    }

    @Test
    void loadPublicFile_storageFailure_throws10002() {
        when(s3StorageClient.get("user/avatar/11/missing.png")).thenThrow(new StorageException("not found"));

        assertThatThrownBy(() -> service.loadPublicFile("user/avatar/11/missing.png"))
                .isInstanceOfSatisfying(BizException.class, ex -> {
                    assertThat(ex.getCode()).isEqualTo(10002);
                    assertThat(ex.getMessage()).isEqualTo("文件不存在");
                });
    }
}
