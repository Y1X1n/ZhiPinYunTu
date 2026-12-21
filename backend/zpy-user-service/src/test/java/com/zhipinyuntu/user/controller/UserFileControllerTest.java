package com.zhipinyuntu.user.controller;

import com.zhipinyuntu.common.error.BizException;
import com.zhipinyuntu.user.service.UserAvatarService;
import com.zhipinyuntu.user.service.UserAvatarService.PublicFile;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * UserFileController 单测（M8）：公开头像读取返回字节 + Content-Type + Cache-Control，
 * 前缀非法 / 缺失时错误透传（10002「文件不存在」）。
 */
@ExtendWith(MockitoExtension.class)
class UserFileControllerTest {

    @Mock
    private UserAvatarService userAvatarService;

    private UserFileController controller;

    @BeforeEach
    void setUp() {
        controller = new UserFileController(userAvatarService);
    }

    @Test
    void publicFile_validKey_returnsBytesWithContentTypeAndCacheControl() {
        byte[] bytes = new byte[]{1, 2, 3};
        when(userAvatarService.loadPublicFile("/user/avatar/11/a.png"))
                .thenReturn(new PublicFile(bytes, "image/png"));

        ResponseEntity<byte[]> response = controller.publicFile("/user/avatar/11/a.png");

        assertThat(response.getStatusCode().value()).isEqualTo(200);
        assertThat(response.getBody()).isEqualTo(bytes);
        assertThat(response.getHeaders().getContentType().toString()).isEqualTo("image/png");
        assertThat(response.getHeaders().getFirst(HttpHeaders.CACHE_CONTROL)).isEqualTo("public, max-age=86400");
    }

    @Test
    void publicFile_prefixNotAllowed_propagates10002() {
        when(userAvatarService.loadPublicFile("/company/logo/x.png"))
                .thenThrow(new BizException(10002, "文件不存在"));

        assertThatThrownBy(() -> controller.publicFile("/company/logo/x.png"))
                .isInstanceOfSatisfying(BizException.class, ex -> {
                    assertThat(ex.getCode()).isEqualTo(10002);
                    assertThat(ex.getMessage()).isEqualTo("文件不存在");
                });
    }

    @Test
    void publicFile_missing_propagates10002() {
        when(userAvatarService.loadPublicFile("/user/avatar/11/missing.png"))
                .thenThrow(new BizException(10002, "文件不存在"));

        assertThatThrownBy(() -> controller.publicFile("/user/avatar/11/missing.png"))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(10002));
    }
}
