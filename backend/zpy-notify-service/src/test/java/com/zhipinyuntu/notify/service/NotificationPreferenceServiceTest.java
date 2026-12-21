package com.zhipinyuntu.notify.service;

import com.zhipinyuntu.common.error.BizException;
import com.zhipinyuntu.notify.domain.NotificationCategory;
import com.zhipinyuntu.notify.dto.PreferenceItemResponse;
import com.zhipinyuntu.notify.dto.PreferencesUpdateRequest;
import com.zhipinyuntu.notify.repository.NotificationPreferenceRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * NotificationPreferenceService 单测：5 类固定顺序与默认 true、已存偏好合并、PUT 校验（10002）与 upsert、
 * isEnabled 默认 true / 已存 false。
 */
@ExtendWith(MockitoExtension.class)
class NotificationPreferenceServiceTest {

    private static final long UID = 42L;

    @Mock
    private NotificationPreferenceRepository preferenceRepository;

    private NotificationPreferenceService service;

    @BeforeEach
    void setUp() {
        service = new NotificationPreferenceService(preferenceRepository);
    }

    @Test
    void list_noRecords_defaultsAllEnabledInFixedOrder() {
        when(preferenceRepository.findByUser(UID)).thenReturn(Map.of());

        List<PreferenceItemResponse> items = service.list(UID);

        assertThat(items).hasSize(5);
        assertThat(items).extracting(PreferenceItemResponse::category)
                .containsExactly("APPLICATION", "OFFER", "MESSAGE", "COMPANY", "SYSTEM");
        assertThat(items).extracting(PreferenceItemResponse::name)
                .containsExactly("投递与面试", "Offer 与入职", "沟通消息", "企业与职位", "平台与系统");
        assertThat(items).extracting(PreferenceItemResponse::enabled).containsOnly(true);
        assertThat(items.get(0).description()).isEqualTo("投递进展、面试邀约/报告");
        assertThat(items.get(3).description()).isEqualTo("企业认证、职位审核、招聘会、成员");
        assertThat(items.get(4).description()).isEqualTo("违规警告、其他");
    }

    @Test
    void list_mergesStoredPreferencesAndDefaultsOthersTrue() {
        when(preferenceRepository.findByUser(UID)).thenReturn(Map.of("APPLICATION", false, "SYSTEM", false));

        List<PreferenceItemResponse> items = service.list(UID);

        assertThat(items).extracting(PreferenceItemResponse::enabled)
                .containsExactly(false, true, true, true, false);
    }

    @Test
    void update_validItems_upsertsAndReturnsSameStructureAsGet() {
        when(preferenceRepository.findByUser(UID)).thenReturn(Map.of("APPLICATION", false));

        List<PreferenceItemResponse> result = service.update(UID,
                new PreferencesUpdateRequest(List.of(
                        new PreferencesUpdateRequest.Item("APPLICATION", false),
                        new PreferencesUpdateRequest.Item("OFFER", true))));

        verify(preferenceRepository).upsert(UID, "APPLICATION", false);
        verify(preferenceRepository).upsert(UID, "OFFER", true);
        assertThat(result).hasSize(5);
        assertThat(result).extracting(PreferenceItemResponse::category)
                .containsExactly("APPLICATION", "OFFER", "MESSAGE", "COMPANY", "SYSTEM");
        assertThat(result.get(0).enabled()).isFalse();
        assertThat(result.get(1).enabled()).isTrue();
    }

    @Test
    void update_nullRequest_throws10002() {
        assertThatThrownBy(() -> service.update(UID, null))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(10002));
        verifyNoInteractions(preferenceRepository);
    }

    @Test
    void update_nullOrEmptyItems_throws10002() {
        assertThatThrownBy(() -> service.update(UID, new PreferencesUpdateRequest(null)))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(10002));
        assertThatThrownBy(() -> service.update(UID, new PreferencesUpdateRequest(List.of())))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(10002));
        verifyNoInteractions(preferenceRepository);
    }

    @Test
    void update_moreThanFiveItems_throws10002() {
        List<PreferencesUpdateRequest.Item> six = List.of(
                new PreferencesUpdateRequest.Item("APPLICATION", true),
                new PreferencesUpdateRequest.Item("OFFER", true),
                new PreferencesUpdateRequest.Item("MESSAGE", true),
                new PreferencesUpdateRequest.Item("COMPANY", true),
                new PreferencesUpdateRequest.Item("SYSTEM", true),
                new PreferencesUpdateRequest.Item("SYSTEM", false));

        assertThatThrownBy(() -> service.update(UID, new PreferencesUpdateRequest(six)))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(10002));
        verifyNoInteractions(preferenceRepository);
    }

    @Test
    void update_illegalCategory_throws10002WithoutUpsert() {
        assertThatThrownBy(() -> service.update(UID, new PreferencesUpdateRequest(List.of(
                new PreferencesUpdateRequest.Item("APPLICATION", true),
                new PreferencesUpdateRequest.Item("UNKNOWN", false)))))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(10002));

        verify(preferenceRepository, never()).upsert(anyLong(), anyString(), anyBoolean());
    }

    @Test
    void update_nullCategoryOrLowercase_throws10002() {
        assertThatThrownBy(() -> service.update(UID, new PreferencesUpdateRequest(List.of(
                new PreferencesUpdateRequest.Item(null, true)))))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(10002));
        assertThatThrownBy(() -> service.update(UID, new PreferencesUpdateRequest(List.of(
                new PreferencesUpdateRequest.Item("application", true)))))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(10002));
        verifyNoInteractions(preferenceRepository);
    }

    @Test
    void update_nullEnabled_throws10002WithoutUpsert() {
        assertThatThrownBy(() -> service.update(UID, new PreferencesUpdateRequest(List.of(
                new PreferencesUpdateRequest.Item("MESSAGE", null)))))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(10002));

        verify(preferenceRepository, never()).upsert(anyLong(), anyString(), anyBoolean());
    }

    @Test
    void update_nullItem_throws10002() {
        List<PreferencesUpdateRequest.Item> items = new java.util.ArrayList<>();
        items.add(null);
        assertThatThrownBy(() -> service.update(UID, new PreferencesUpdateRequest(items)))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(10002));
        verifyNoInteractions(preferenceRepository);
    }

    @Test
    void isEnabled_noRecord_defaultsTrue() {
        when(preferenceRepository.findEnabled(UID, "APPLICATION")).thenReturn(Optional.empty());

        assertThat(service.isEnabled(UID, NotificationCategory.APPLICATION)).isTrue();
    }

    @Test
    void isEnabled_storedFalseOrTrue_returnedAsIs() {
        when(preferenceRepository.findEnabled(UID, "APPLICATION")).thenReturn(Optional.of(false));
        when(preferenceRepository.findEnabled(UID, "OFFER")).thenReturn(Optional.of(true));

        assertThat(service.isEnabled(UID, NotificationCategory.APPLICATION)).isFalse();
        assertThat(service.isEnabled(UID, NotificationCategory.OFFER)).isTrue();
    }

    @Test
    void isEnabled_nullCategory_defaultsTrueWithoutQuery() {
        assertThat(service.isEnabled(UID, null)).isTrue();
        verifyNoInteractions(preferenceRepository);
    }
}
