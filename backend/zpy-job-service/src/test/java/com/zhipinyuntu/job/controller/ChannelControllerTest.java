package com.zhipinyuntu.job.controller;

import com.zhipinyuntu.common.auth.AuthUser;
import com.zhipinyuntu.common.auth.PublicApi;
import com.zhipinyuntu.common.auth.UserContext;
import com.zhipinyuntu.common.error.BizException;
import com.zhipinyuntu.common.result.PageResult;
import com.zhipinyuntu.common.result.Result;
import com.zhipinyuntu.job.dto.CallbackResponse;
import com.zhipinyuntu.job.dto.ChannelEvent;
import com.zhipinyuntu.job.dto.ChannelListItem;
import com.zhipinyuntu.job.dto.ChannelStats;
import com.zhipinyuntu.job.dto.ChannelTestResult;
import com.zhipinyuntu.job.dto.ChannelUpsertRequest;
import com.zhipinyuntu.job.dto.ChannelView;
import com.zhipinyuntu.job.service.ChannelService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * 渠道管理端 / 回传控制器单测（M8_CONTRACTS §5.2）：管理端全部接口要求 ADMIN + 权限点 system:manage
 * （未登录 20001、非 ADMIN / 缺权限 20003）；回传接口 @PublicApi 且原样透传 channelId / 签名头 / 原始字节。
 */
@ExtendWith(MockitoExtension.class)
class ChannelControllerTest {

    @Mock
    private ChannelService channelService;

    private ChannelAdminController adminController;
    private ChannelCallbackController callbackController;

    @BeforeEach
    void setUp() {
        adminController = new ChannelAdminController(channelService);
        callbackController = new ChannelCallbackController(channelService);
    }

    @AfterEach
    void tearDown() {
        UserContext.clear();
    }

    // ------------------------------------------------------------------ 管理端权限守卫

    @Test
    void list_withoutLogin_throws20001() {
        assertThatThrownBy(() -> adminController.list())
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(20001));
        verifyNoInteractions(channelService);
    }

    @Test
    void list_nonAdminRoles_throw20003() {
        for (String role : new String[]{"HR", "SEEKER"}) {
            UserContext.set(new AuthUser(42L, role));
            assertThatThrownBy(() -> adminController.list())
                    .as("role %s", role)
                    .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(20003));
        }
        verifyNoInteractions(channelService);
    }

    @Test
    void list_adminWithoutSystemManagePermission_throws20003() {
        UserContext.set(new AuthUser(1L, "ADMIN", List.of("review:content")));

        assertThatThrownBy(() -> adminController.list())
                .isInstanceOfSatisfying(BizException.class, ex -> {
                    assertThat(ex.getCode()).isEqualTo(20003);
                    assertThat(ex.getMessage()).isEqualTo("无权限访问该功能");
                });
        verifyNoInteractions(channelService);
    }

    @Test
    void adminEndpoints_allRequireSystemManagePermission() {
        ChannelUpsertRequest request = new ChannelUpsertRequest("渠道", "https://hook.test/a", "secret-123", true);
        UserContext.set(new AuthUser(1L, "ADMIN", List.of("review:content")));

        List<org.assertj.core.api.ThrowableAssert.ThrowingCallable> calls = List.of(
                () -> adminController.list(),
                () -> adminController.create(request),
                () -> adminController.update(1L, request),
                () -> adminController.delete(1L),
                () -> adminController.test(1L),
                () -> adminController.events(1L, 1, 10));
        for (var call : calls) {
            assertThatThrownBy(call)
                    .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(20003));
        }
        verifyNoInteractions(channelService);
    }

    // ------------------------------------------------------------------ 管理端委托

    @Test
    void list_adminWithPermission_delegates() {
        UserContext.set(new AuthUser(1L, "ADMIN", List.of("system:manage")));
        ChannelListItem item = new ChannelListItem(1L, "渠道", "https://hook.test/a", true, null, null,
                new ChannelStats(1, 1, 0, 0));
        when(channelService.listChannels()).thenReturn(List.of(item));

        Result<List<ChannelListItem>> result = adminController.list();

        assertThat(result.code()).isZero();
        assertThat(result.data()).containsExactly(item);
    }

    @Test
    void create_adminWithPermission_delegates() {
        UserContext.set(new AuthUser(1L, "ADMIN", List.of("system:manage")));
        ChannelUpsertRequest request = new ChannelUpsertRequest("渠道", "https://hook.test/a", "secret-123", null);
        ChannelView view = new ChannelView(5L, "渠道", "https://hook.test/a", true, null, null);
        when(channelService.createChannel(request)).thenReturn(view);

        Result<ChannelView> result = adminController.create(request);

        assertThat(result.data()).isSameAs(view);
        verify(channelService).createChannel(request);
    }

    @Test
    void update_adminWithPermission_delegates() {
        UserContext.set(new AuthUser(1L, "ADMIN", List.of("system:manage")));
        ChannelUpsertRequest request = new ChannelUpsertRequest(null, null, null, false);
        ChannelView view = new ChannelView(5L, "渠道", "https://hook.test/a", false, null, null);
        when(channelService.updateChannel(5L, request)).thenReturn(view);

        Result<ChannelView> result = adminController.update(5L, request);

        assertThat(result.data()).isSameAs(view);
    }

    @Test
    void delete_adminWithPermission_delegatesAndReturnsNullData() {
        UserContext.set(new AuthUser(1L, "ADMIN", List.of("system:manage")));

        Result<Void> result = adminController.delete(5L);

        assertThat(result.code()).isZero();
        assertThat(result.data()).isNull();
        verify(channelService).deleteChannel(5L);
    }

    @Test
    void test_adminWithPermission_delegates() {
        UserContext.set(new AuthUser(1L, "ADMIN", List.of("system:manage")));
        ChannelTestResult expected = new ChannelTestResult("SUCCESS", 200, null);
        when(channelService.testPush(5L)).thenReturn(expected);

        Result<ChannelTestResult> result = adminController.test(5L);

        assertThat(result.data()).isSameAs(expected);
    }

    @Test
    void events_adminWithPermission_delegates() {
        UserContext.set(new AuthUser(1L, "ADMIN", List.of("system:manage")));
        PageResult<ChannelEvent> page = PageResult.of(0, 1, 10, List.of());
        when(channelService.listEvents(5L, 1, 10)).thenReturn(page);

        Result<PageResult<ChannelEvent>> result = adminController.events(5L, 1, 10);

        assertThat(result.data()).isSameAs(page);
        verify(channelService).listEvents(5L, 1, 10);
    }

    // ------------------------------------------------------------------ 回传接口（@PublicApi）

    @Test
    void callback_methodIsAnnotatedPublicApi() throws NoSuchMethodException {
        Method method = ChannelCallbackController.class.getMethod("callback", long.class, String.class, byte[].class);
        assertThat(method.getAnnotation(PublicApi.class)).isNotNull();
    }

    @Test
    void callback_passesRawBodySignatureAndChannelIdToService() {
        byte[] rawBody = "{\"jobId\":123,\"event\":\"VIEW\"}".getBytes(StandardCharsets.UTF_8);
        when(channelService.handleCallback(5L, "sha256=abc", rawBody)).thenReturn(new CallbackResponse(true));

        Result<CallbackResponse> result = callbackController.callback(5L, "sha256=abc", rawBody);

        assertThat(result.code()).isZero();
        assertThat(result.data().received()).isTrue();
        verify(channelService).handleCallback(5L, "sha256=abc", rawBody);
    }

    @Test
    void callback_serviceErrorsPropagate() {
        when(channelService.handleCallback(anyLong(), any(), any()))
                .thenThrow(new BizException(com.zhipinyuntu.job.error.JobErrorCode.CHANNEL_NOT_FOUND));

        assertThatThrownBy(() -> callbackController.callback(9L, "sha256=abc", new byte[0]))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(40016));
    }

    @Test
    void callback_withoutLoginContext_stillDelegates() {
        // @PublicApi 由拦截器放行，回调逻辑不依赖 UserContext
        UserContext.clear();
        byte[] rawBody = new byte[0];
        when(channelService.handleCallback(5L, null, rawBody)).thenReturn(new CallbackResponse(true));

        Result<CallbackResponse> result = callbackController.callback(5L, null, rawBody);

        assertThat(result.data().received()).isTrue();
        verify(channelService).handleCallback(5L, null, rawBody);
    }
}
