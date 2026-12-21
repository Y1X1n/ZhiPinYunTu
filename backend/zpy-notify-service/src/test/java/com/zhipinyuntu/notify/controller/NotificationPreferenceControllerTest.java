package com.zhipinyuntu.notify.controller;

import com.zhipinyuntu.common.auth.AuthUser;
import com.zhipinyuntu.common.auth.UserContext;
import com.zhipinyuntu.common.error.BizException;
import com.zhipinyuntu.common.result.Result;
import com.zhipinyuntu.notify.dto.PreferenceItemResponse;
import com.zhipinyuntu.notify.dto.PreferencesUpdateRequest;
import com.zhipinyuntu.notify.repository.NotificationPreferenceRepository;
import com.zhipinyuntu.notify.service.NotificationPreferenceService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * NotificationPreferenceController 单测（真实 service + mock repository）：未登录 20001、任意角色可访问、
 * GET 5 类默认结构、PUT 校验（10002）与 upsert 后返回同 GET 结构。
 */
@ExtendWith(MockitoExtension.class)
class NotificationPreferenceControllerTest {

    private static final long UID = 42L;

    @Mock
    private NotificationPreferenceRepository preferenceRepository;

    private NotificationPreferenceController controller;

    @BeforeEach
    void setUp() {
        controller = new NotificationPreferenceController(new NotificationPreferenceService(preferenceRepository));
    }

    @AfterEach
    void tearDown() {
        UserContext.clear();
    }

    @Test
    void list_withoutLogin_throws20001() {
        assertThatThrownBy(() -> controller.list())
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(20001));
    }

    @Test
    void list_anyRole_returnsFiveCategoriesDefaultEnabledTrue() {
        UserContext.set(new AuthUser(UID, "SEEKER"));
        when(preferenceRepository.findByUser(UID)).thenReturn(Map.of());

        Result<List<PreferenceItemResponse>> result = controller.list();

        assertThat(result.code()).isZero();
        assertThat(result.data()).hasSize(5);
        assertThat(result.data()).extracting(PreferenceItemResponse::category)
                .containsExactly("APPLICATION", "OFFER", "MESSAGE", "COMPANY", "SYSTEM");
        assertThat(result.data()).extracting(PreferenceItemResponse::enabled).containsOnly(true);
        assertThat(result.data().get(0).name()).isEqualTo("投递与面试");
        assertThat(result.data().get(0).description()).isEqualTo("投递进展、面试邀约/报告");
    }

    @Test
    void list_hrRole_alsoAllowed() {
        UserContext.set(new AuthUser(UID, "HR"));
        when(preferenceRepository.findByUser(UID)).thenReturn(Map.of("SYSTEM", false));

        Result<List<PreferenceItemResponse>> result = controller.list();

        assertThat(result.code()).isZero();
        assertThat(result.data().get(4).enabled()).isFalse();
    }

    @Test
    void update_validBody_upsertsAndReturnsGetStructure() {
        UserContext.set(new AuthUser(UID, "SEEKER"));
        when(preferenceRepository.findByUser(UID)).thenReturn(Map.of("APPLICATION", false));

        Result<List<PreferenceItemResponse>> result = controller.update(
                new PreferencesUpdateRequest(List.of(
                        new PreferencesUpdateRequest.Item("APPLICATION", false))));

        verify(preferenceRepository).upsert(UID, "APPLICATION", false);
        assertThat(result.code()).isZero();
        assertThat(result.data()).hasSize(5);
        assertThat(result.data().get(0).enabled()).isFalse();
        assertThat(result.data().get(1).enabled()).isTrue();
    }

    @Test
    void update_illegalCategory_throws10002() {
        UserContext.set(new AuthUser(UID, "SEEKER"));

        assertThatThrownBy(() -> controller.update(new PreferencesUpdateRequest(List.of(
                new PreferencesUpdateRequest.Item("INVALID", true)))))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(10002));

        verify(preferenceRepository, never()).upsert(anyLong(), anyString(), anyBoolean());
    }

    @Test
    void update_missingEnabled_throws10002() {
        UserContext.set(new AuthUser(UID, "HR"));

        assertThatThrownBy(() -> controller.update(new PreferencesUpdateRequest(List.of(
                new PreferencesUpdateRequest.Item("MESSAGE", null)))))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(10002));

        verify(preferenceRepository, never()).upsert(anyLong(), anyString(), anyBoolean());
    }

    @Test
    void update_emptyOrMissingItems_throws10002() {
        UserContext.set(new AuthUser(UID, "ADMIN"));

        assertThatThrownBy(() -> controller.update(null))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(10002));
        assertThatThrownBy(() -> controller.update(new PreferencesUpdateRequest(List.of())))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(10002));
    }

    @Test
    void update_withoutLogin_throws20001() {
        assertThatThrownBy(() -> controller.update(new PreferencesUpdateRequest(List.of(
                new PreferencesUpdateRequest.Item("APPLICATION", true)))))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(20001));

        verify(preferenceRepository, never()).upsert(anyLong(), anyString(), anyBoolean());
    }
}
