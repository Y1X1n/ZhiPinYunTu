package com.zhipinyuntu.notify.service;

import com.zhipinyuntu.common.error.BizException;
import com.zhipinyuntu.common.result.PageResult;
import com.zhipinyuntu.notify.domain.Notification;
import com.zhipinyuntu.notify.dto.NotificationResponse;
import com.zhipinyuntu.notify.dto.ReadResponse;
import com.zhipinyuntu.notify.repository.NotificationRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * NotificationService 单测：分页默认值与边界、未读数、单条已读越权守卫（20003）、全部已读、事件幂等落库。
 */
@ExtendWith(MockitoExtension.class)
class NotificationServiceTest {

    private static final long UID = 42L;
    private static final long NOTIFICATION_ID = 100L;

    @Mock
    private NotificationRepository notificationRepository;

    private NotificationService service;

    @BeforeEach
    void setUp() {
        service = new NotificationService(notificationRepository);
    }

    private static Notification notification(long id, long userId, boolean isRead) {
        return new Notification(id, userId, "COMPANY_AUDIT", "企业认证通过", "某某科技 的企业认证已通过审核",
                "IN_APP", isRead, OffsetDateTime.now(), "evt-" + id);
    }

    @Test
    void list_defaultsToPage1PageSize20() {
        when(notificationRepository.countByUser(UID, false)).thenReturn(0L);

        PageResult<NotificationResponse> result = service.list(UID, 0, 0, false);

        assertThat(result.total()).isZero();
        assertThat(result.page()).isEqualTo(1);
        assertThat(result.pageSize()).isEqualTo(20);
        assertThat(result.items()).isEmpty();
        verify(notificationRepository, never()).listByUser(anyLong(), anyBoolean(), anyInt(), anyLong());
    }

    @Test
    void list_mapsItemsAndComputesOffset() {
        when(notificationRepository.countByUser(UID, true)).thenReturn(25L);
        when(notificationRepository.listByUser(UID, true, 10, 10L))
                .thenReturn(List.of(notification(1L, UID, false)));

        PageResult<NotificationResponse> result = service.list(UID, 2, 10, true);

        assertThat(result.total()).isEqualTo(25L);
        assertThat(result.page()).isEqualTo(2);
        assertThat(result.pageSize()).isEqualTo(10);
        assertThat(result.items()).hasSize(1);
        assertThat(result.items().get(0).id()).isEqualTo(1L);
        assertThat(result.items().get(0).isRead()).isFalse();
        assertThat(result.items().get(0).channel()).isEqualTo("IN_APP");
    }

    @Test
    void list_pageSizeClampedTo100() {
        when(notificationRepository.countByUser(UID, false)).thenReturn(0L);
        PageResult<NotificationResponse> result = service.list(UID, 1, 999, false);
        assertThat(result.pageSize()).isEqualTo(100);
    }

    @Test
    void unreadCount_delegatesToRepository() {
        when(notificationRepository.countUnread(UID)).thenReturn(3L);
        assertThat(service.unreadCount(UID)).isEqualTo(3L);
    }

    @Test
    void markRead_otherUsersNotification_throws20003() {
        when(notificationRepository.findById(NOTIFICATION_ID))
                .thenReturn(Optional.of(notification(NOTIFICATION_ID, 999L, false)));

        assertThatThrownBy(() -> service.markRead(UID, NOTIFICATION_ID))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(20003));
        verify(notificationRepository, never()).markRead(anyLong(), anyLong());
    }

    @Test
    void markRead_notFound_throws20003() {
        when(notificationRepository.findById(NOTIFICATION_ID)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.markRead(UID, NOTIFICATION_ID))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(20003));
    }

    @Test
    void markRead_unreadOwnNotification_updatesAndReturnsReadTrue() {
        when(notificationRepository.findById(NOTIFICATION_ID))
                .thenReturn(Optional.of(notification(NOTIFICATION_ID, UID, false)));

        ReadResponse response = service.markRead(UID, NOTIFICATION_ID);

        assertThat(response.id()).isEqualTo(NOTIFICATION_ID);
        assertThat(response.isRead()).isTrue();
        verify(notificationRepository).markRead(NOTIFICATION_ID, UID);
    }

    @Test
    void markRead_alreadyRead_isIdempotent() {
        when(notificationRepository.findById(NOTIFICATION_ID))
                .thenReturn(Optional.of(notification(NOTIFICATION_ID, UID, true)));

        ReadResponse response = service.markRead(UID, NOTIFICATION_ID);

        assertThat(response.isRead()).isTrue();
        verify(notificationRepository, never()).markRead(anyLong(), anyLong());
    }

    @Test
    void markAllRead_returnsUpdatedCount() {
        when(notificationRepository.markAllRead(UID)).thenReturn(4);
        assertThat(service.markAllRead(UID)).isEqualTo(4L);
    }

    @Test
    void createFromEvent_insertsWithInAppChannel() {
        when(notificationRepository.insertIfAbsent("evt-1", UID, "COMPANY_AUDIT", "企业认证通过", "内容", "IN_APP"))
                .thenReturn(true);

        assertThat(service.createFromEvent("evt-1", UID, "COMPANY_AUDIT", "企业认证通过", "内容")).isTrue();
    }

    @Test
    void createFromEvent_duplicate_returnsFalse() {
        when(notificationRepository.insertIfAbsent("evt-1", UID, "COMPANY_AUDIT", "企业认证通过", "内容", "IN_APP"))
                .thenReturn(false);

        assertThat(service.createFromEvent("evt-1", UID, "COMPANY_AUDIT", "企业认证通过", "内容")).isFalse();
    }
}
