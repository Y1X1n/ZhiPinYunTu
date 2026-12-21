package com.zhipinyuntu.user.controller;

import com.zhipinyuntu.common.auth.AuthUser;
import com.zhipinyuntu.common.auth.UserContext;
import com.zhipinyuntu.common.error.BizException;
import com.zhipinyuntu.common.result.PageResult;
import com.zhipinyuntu.common.result.Result;
import com.zhipinyuntu.user.dto.AnnouncementItem;
import com.zhipinyuntu.user.dto.AnnouncementRequest;
import com.zhipinyuntu.user.dto.BatchSensitiveWordsRequest;
import com.zhipinyuntu.user.dto.BatchSensitiveWordsResponse;
import com.zhipinyuntu.user.dto.CreateDictItemRequest;
import com.zhipinyuntu.user.dto.CreateSensitiveWordRequest;
import com.zhipinyuntu.user.dto.DictItemResponse;
import com.zhipinyuntu.user.dto.DictListResponse;
import com.zhipinyuntu.user.dto.RiskConfigResponse;
import com.zhipinyuntu.user.dto.SensitiveWordItem;
import com.zhipinyuntu.user.dto.UpdateDictItemRequest;
import com.zhipinyuntu.user.dto.UpdateRiskConfigRequest;
import com.zhipinyuntu.user.dto.UpdateSensitiveWordRequest;
import com.zhipinyuntu.user.service.SystemConfigService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.OffsetDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * SystemConfigController 单测：全部接口要求 system:manage（无权限 / 非 ADMIN → 20003、未登录 → 20001），
 * 有权限时委托 service 并透传管理员 uid / 参数。
 */
@ExtendWith(MockitoExtension.class)
class SystemConfigControllerTest {

    @Mock
    private SystemConfigService systemConfigService;

    private SystemConfigController controller;

    @BeforeEach
    void setUp() {
        controller = new SystemConfigController(systemConfigService);
    }

    @AfterEach
    void tearDown() {
        UserContext.clear();
    }

    @Test
    void allEndpoints_adminWithoutSystemManage_throw20003() {
        UserContext.set(new AuthUser(10L, "ADMIN", List.of("admin:manage")));
        AnnouncementRequest announcement = new AnnouncementRequest("标题", "内容", "NOTICE", null, null, null, null, null);
        List<Runnable> calls = List.of(
                () -> controller.listDicts(null),
                () -> controller.createDictItem(new CreateDictItemRequest("city", "武汉", null)),
                () -> controller.updateDictItem(1L, new UpdateDictItemRequest("名称", null, null)),
                () -> controller.deleteDictItem(1L),
                () -> controller.listAnnouncements(null, null, null, 1, 10),
                () -> controller.createAnnouncement(announcement),
                () -> controller.updateAnnouncement(1L, announcement),
                () -> controller.deleteAnnouncement(1L),
                () -> controller.getRiskConfig(),
                () -> controller.updateRiskConfig(new UpdateRiskConfigRequest(true, false)),
                () -> controller.listSensitiveWords(null, null, null, 1, 10),
                () -> controller.createSensitiveWord(new CreateSensitiveWordRequest("词", null, null)),
                () -> controller.batchCreateSensitiveWords(new BatchSensitiveWordsRequest(List.of("词"), null, null)),
                () -> controller.updateSensitiveWord(1L, new UpdateSensitiveWordRequest("词", null, null, null)),
                () -> controller.deleteSensitiveWord(1L));
        for (Runnable call : calls) {
            assertThatThrownBy(call::run)
                    .isInstanceOfSatisfying(BizException.class, ex -> {
                        assertThat(ex.getCode()).isEqualTo(20003);
                        assertThat(ex.getMessage()).isEqualTo("无权限访问该功能");
                    });
        }
        verifyNoInteractions(systemConfigService);
    }

    @Test
    void nonAdminOrNotLoggedIn_throws20003Or20001() {
        UserContext.set(new AuthUser(5L, "SEEKER"));
        assertThatThrownBy(() -> controller.listDicts(null))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(20003));

        UserContext.clear();
        assertThatThrownBy(() -> controller.getRiskConfig())
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(20001));
        verifyNoInteractions(systemConfigService);
    }

    @Test
    void dictEndpoints_delegate() {
        UserContext.set(new AuthUser(1L, "ADMIN", List.of("system:manage")));
        DictListResponse list = new DictListResponse(List.of(), List.of());
        when(systemConfigService.listDicts("city")).thenReturn(list);
        assertThat(controller.listDicts("city").data()).isSameAs(list);

        CreateDictItemRequest createRequest = new CreateDictItemRequest("city", "武汉", null);
        DictItemResponse created = new DictItemResponse(100L, "city", "城市", "武汉", 18, true,
                OffsetDateTime.parse("2026-12-21T10:00:00+08:00"), OffsetDateTime.parse("2026-12-21T10:00:00+08:00"));
        when(systemConfigService.createDictItem(1L, createRequest)).thenReturn(created);
        assertThat(controller.createDictItem(createRequest).data()).isSameAs(created);

        UpdateDictItemRequest updateRequest = new UpdateDictItemRequest("武汉2", 3, false);
        when(systemConfigService.updateDictItem(1L, 100L, updateRequest)).thenReturn(created);
        assertThat(controller.updateDictItem(100L, updateRequest).data()).isSameAs(created);

        Result<Void> deleted = controller.deleteDictItem(100L);
        assertThat(deleted.code()).isZero();
        assertThat(deleted.data()).isNull();
        verify(systemConfigService).deleteDictItem(1L, 100L);
    }

    @Test
    void announcementEndpoints_delegateWithAdminUid() {
        UserContext.set(new AuthUser(1L, "ADMIN", List.of("system:manage")));
        AnnouncementRequest request = new AnnouncementRequest("标题", "内容", "NOTICE", null, null, null, null, null);
        AnnouncementItem item = new AnnouncementItem(9L, "标题", "内容", "NOTICE", null, false, 0, null, null,
                OffsetDateTime.parse("2026-12-21T10:00:00+08:00"), OffsetDateTime.parse("2026-12-21T10:00:00+08:00"));
        when(systemConfigService.createAnnouncement(1L, request)).thenReturn(item);
        assertThat(controller.createAnnouncement(request).data()).isSameAs(item);

        when(systemConfigService.updateAnnouncement(1L, 9L, request)).thenReturn(item);
        assertThat(controller.updateAnnouncement(9L, request).data()).isSameAs(item);

        PageResult<AnnouncementItem> page = PageResult.of(1, 1, 10, List.of(item));
        when(systemConfigService.listAnnouncements("NOTICE", "true", "标", 1, 10)).thenReturn(page);
        assertThat(controller.listAnnouncements("NOTICE", "true", "标", 1, 10).data()).isSameAs(page);

        Result<Void> deleted = controller.deleteAnnouncement(9L);
        assertThat(deleted.code()).isZero();
        verify(systemConfigService).deleteAnnouncement(1L, 9L);
    }

    @Test
    void riskConfigEndpoints_delegate() {
        UserContext.set(new AuthUser(1L, "ADMIN", List.of("*")));
        RiskConfigResponse config = new RiskConfigResponse(true, false,
                OffsetDateTime.parse("2026-12-21T10:00:00+08:00"));
        when(systemConfigService.getRiskConfig()).thenReturn(config);
        assertThat(controller.getRiskConfig().data()).isSameAs(config);

        UpdateRiskConfigRequest request = new UpdateRiskConfigRequest(true, false);
        when(systemConfigService.updateRiskConfig(1L, request)).thenReturn(config);
        assertThat(controller.updateRiskConfig(request).data()).isSameAs(config);
    }

    @Test
    void sensitiveWordEndpoints_delegate() {
        UserContext.set(new AuthUser(1L, "ADMIN", List.of("system:manage")));
        SensitiveWordItem item = new SensitiveWordItem(1L, "刷单", "违禁词", "MEDIUM", true,
                OffsetDateTime.parse("2026-12-21T10:00:00+08:00"), OffsetDateTime.parse("2026-12-21T10:00:00+08:00"));
        PageResult<SensitiveWordItem> page = PageResult.of(1, 1, 10, List.of(item));
        when(systemConfigService.listSensitiveWords("刷单", "HIGH", "true", 1, 10)).thenReturn(page);
        assertThat(controller.listSensitiveWords("刷单", "HIGH", "true", 1, 10).data()).isSameAs(page);

        CreateSensitiveWordRequest createRequest = new CreateSensitiveWordRequest("刷单", null, null);
        when(systemConfigService.createSensitiveWord(1L, createRequest)).thenReturn(item);
        assertThat(controller.createSensitiveWord(createRequest).data()).isSameAs(item);

        BatchSensitiveWordsRequest batchRequest = new BatchSensitiveWordsRequest(List.of("a", "b"), null, null);
        BatchSensitiveWordsResponse batchResponse = new BatchSensitiveWordsResponse(2, 0);
        when(systemConfigService.batchCreateSensitiveWords(1L, batchRequest)).thenReturn(batchResponse);
        assertThat(controller.batchCreateSensitiveWords(batchRequest).data()).isSameAs(batchResponse);

        UpdateSensitiveWordRequest updateRequest = new UpdateSensitiveWordRequest(null, null, "HIGH", false);
        when(systemConfigService.updateSensitiveWord(1L, 1L, updateRequest)).thenReturn(item);
        assertThat(controller.updateSensitiveWord(1L, updateRequest).data()).isSameAs(item);

        Result<Void> deleted = controller.deleteSensitiveWord(1L);
        assertThat(deleted.code()).isZero();
        verify(systemConfigService).deleteSensitiveWord(1L, 1L);
    }
}
