package com.zhipinyuntu.user.service;

import com.zhipinyuntu.common.error.BizException;
import com.zhipinyuntu.common.mq.EventPublisher;
import com.zhipinyuntu.common.result.PageResult;
import com.zhipinyuntu.user.domain.User;
import com.zhipinyuntu.user.dto.AdminUserItem;
import com.zhipinyuntu.user.repository.AdminOperationRepository;
import com.zhipinyuntu.user.repository.UserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * AdminUserService 单测（Mockito 隔离 repository）：
 * 列表过滤（keyword / role / status）、非法参数 10002、分页边界、
 * 状态更新 ACTIVE↔DISABLED 与幂等（同时断言管理端操作留痕写入 admin_operations）、
 * 目标为 ADMIN → 20003、用户不存在 → 21001。
 */
@ExtendWith(MockitoExtension.class)
class AdminUserServiceTest {

    private static final long USER_ID = 11L;
    private static final long ADMIN_ID = 1L;
    private static final Instant CREATED_AT = Instant.parse("2026-12-20T02:00:00Z");

    @Mock
    private UserRepository userRepository;
    @Mock
    private AdminOperationRepository adminOperationRepository;
    @Mock
    private EventPublisher eventPublisher;

    private AdminUserService service;

    @BeforeEach
    void setUp() {
        service = new AdminUserService(userRepository, adminOperationRepository, eventPublisher);
    }

    private static User user(long id, String phone, String nickname, String role, String status) {
        return new User(id, phone, "$2a$10$secret-bcrypt-hash", nickname, null, role, status, null,
                null, null, CREATED_AT, CREATED_AT.plusSeconds(60));
    }

    // ------------------------------------------------------------------ listUsers

    @Test
    void listUsers_passesFiltersAndMapsItems() {
        User seeker = user(USER_ID, "13812345678", "小明", "SEEKER", "ACTIVE");
        when(userRepository.countByFilter("SEEKER", "ACTIVE", "%1381234%")).thenReturn(21L);
        when(userRepository.findByFilter("SEEKER", "ACTIVE", "%1381234%", 5, 10L)).thenReturn(List.of(seeker));

        PageResult<AdminUserItem> result = service.listUsers("SEEKER", "ACTIVE", "  1381234  ", 3, 5);

        assertThat(result.total()).isEqualTo(21L);
        assertThat(result.page()).isEqualTo(3);
        assertThat(result.pageSize()).isEqualTo(5);
        assertThat(result.items()).hasSize(1);
        AdminUserItem item = result.items().get(0);
        assertThat(item.id()).isEqualTo(USER_ID);
        assertThat(item.phone()).isEqualTo("13812345678");
        assertThat(item.nickname()).isEqualTo("小明");
        assertThat(item.avatarUrl()).isNull();
        assertThat(item.role()).isEqualTo("SEEKER");
        assertThat(item.status()).isEqualTo("ACTIVE");
        assertThat(item.createdAt()).isEqualTo(OffsetDateTime.ofInstant(CREATED_AT, ZoneId.systemDefault()));
    }

    @Test
    void listUsers_blankFiltersMeanAll() {
        User hr = user(20L, "13900002222", "HR 小王", "HR", "DISABLED");
        when(userRepository.countByFilter(null, null, null)).thenReturn(1L);
        when(userRepository.findByFilter(null, null, null, 10, 0L)).thenReturn(List.of(hr));

        PageResult<AdminUserItem> result = service.listUsers("", "  ", "   ", 1, 10);

        assertThat(result.total()).isEqualTo(1L);
        assertThat(result.items()).extracting(AdminUserItem::id).containsExactly(20L);
        verify(userRepository).countByFilter(null, null, null);
        verify(userRepository).findByFilter(null, null, null, 10, 0L);
    }

    @Test
    void listUsers_invalidRole_throws10002() {
        assertThatThrownBy(() -> service.listUsers("BOSS", null, null, 1, 10))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(10002));
        assertThatThrownBy(() -> service.listUsers("seeker", null, null, 1, 10))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(10002));
        verifyNoInteractions(userRepository);
    }

    @Test
    void listUsers_invalidStatus_throws10002() {
        assertThatThrownBy(() -> service.listUsers(null, "LOCKED", null, 1, 10))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(10002));
        assertThatThrownBy(() -> service.listUsers("SEEKER", "active", null, 1, 10))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(10002));
        verifyNoInteractions(userRepository);
    }

    @Test
    void listUsers_emptyResult_skipsListQueryAndClampsPagination() {
        when(userRepository.countByFilter(null, null, "%nothing%")).thenReturn(0L);

        PageResult<AdminUserItem> result = service.listUsers(null, null, "nothing", 0, 500);

        assertThat(result.total()).isZero();
        assertThat(result.page()).isEqualTo(1);
        assertThat(result.pageSize()).isEqualTo(100);
        assertThat(result.items()).isEmpty();
        verify(userRepository, never()).findByFilter(any(), any(), any(), anyInt(), anyLong());
    }

    @Test
    void listUsers_pageSizeZero_fallsBackToDefaultTen() {
        when(userRepository.countByFilter(null, null, null)).thenReturn(0L);

        PageResult<AdminUserItem> result = service.listUsers(null, null, null, 1, 0);

        assertThat(result.page()).isEqualTo(1);
        assertThat(result.pageSize()).isEqualTo(10);
    }

    @Test
    void toLikePattern_trimsEscapesWildcardsAndHandlesBlank() {
        assertThat(AdminUserService.toLikePattern(null)).isNull();
        assertThat(AdminUserService.toLikePattern("   ")).isNull();
        assertThat(AdminUserService.toLikePattern(" 138 ")).isEqualTo("%138%");
        assertThat(AdminUserService.toLikePattern("50%_\\")).isEqualTo("%50\\%\\_\\\\%");
    }

    // ------------------------------------------------------------------ updateStatus

    @Test
    void updateStatus_activeToDisabled_updatesReturnsDisabledItemAndWritesOperationLog() {
        User active = user(USER_ID, "13812345678", "小明", "SEEKER", "ACTIVE");
        User disabled = user(USER_ID, "13812345678", "小明", "SEEKER", "DISABLED");
        when(userRepository.findById(USER_ID)).thenReturn(Optional.of(active), Optional.of(disabled));

        AdminUserItem item = service.updateStatus(ADMIN_ID, USER_ID, "DISABLED");

        assertThat(item.id()).isEqualTo(USER_ID);
        assertThat(item.status()).isEqualTo("DISABLED");
        assertThat(item.role()).isEqualTo("SEEKER");
        verify(userRepository).updateStatus(USER_ID, "DISABLED");
        verify(adminOperationRepository).insert(ADMIN_ID, USER_ID,
                AdminOperationRepository.ACTION_USER_DISABLED, "status: ACTIVE → DISABLED");
    }

    @Test
    void updateStatus_disabledToActive_updatesReturnsActiveItemAndWritesOperationLog() {
        User disabled = user(USER_ID, "13812345678", "小明", "SEEKER", "DISABLED");
        User active = user(USER_ID, "13812345678", "小明", "SEEKER", "ACTIVE");
        when(userRepository.findById(USER_ID)).thenReturn(Optional.of(disabled), Optional.of(active));

        AdminUserItem item = service.updateStatus(ADMIN_ID, USER_ID, "ACTIVE");

        assertThat(item.status()).isEqualTo("ACTIVE");
        verify(userRepository).updateStatus(USER_ID, "ACTIVE");
        verify(adminOperationRepository).insert(ADMIN_ID, USER_ID,
                AdminOperationRepository.ACTION_USER_ENABLED, "status: DISABLED → ACTIVE");
    }

    @Test
    void updateStatus_sameStatus_isIdempotentWithoutWriteOrOperationLog() {
        User active = user(USER_ID, "13812345678", "小明", "HR", "ACTIVE");
        when(userRepository.findById(USER_ID)).thenReturn(Optional.of(active));

        AdminUserItem item = service.updateStatus(ADMIN_ID, USER_ID, "ACTIVE");

        assertThat(item.id()).isEqualTo(USER_ID);
        assertThat(item.status()).isEqualTo("ACTIVE");
        verify(userRepository, never()).updateStatus(anyLong(), anyString());
        verifyNoInteractions(adminOperationRepository);
    }

    @Test
    void updateStatus_adminTarget_throws20003WithoutOperationLog() {
        User admin = user(ADMIN_ID, "13800000000", "平台管理员", "ADMIN", "ACTIVE");
        when(userRepository.findById(ADMIN_ID)).thenReturn(Optional.of(admin));

        assertThatThrownBy(() -> service.updateStatus(ADMIN_ID, ADMIN_ID, "DISABLED"))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(20003));

        verify(userRepository, never()).updateStatus(anyLong(), anyString());
        verifyNoInteractions(adminOperationRepository);
    }

    @Test
    void updateStatus_notFound_throws21001WithoutOperationLog() {
        when(userRepository.findById(99999L)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.updateStatus(ADMIN_ID, 99999L, "DISABLED"))
                .isInstanceOfSatisfying(BizException.class, ex -> {
                    assertThat(ex.getCode()).isEqualTo(21001);
                    assertThat(ex.getMessage()).isEqualTo("用户不存在");
                });

        verify(userRepository, never()).updateStatus(anyLong(), anyString());
        verifyNoInteractions(adminOperationRepository);
    }

    @Test
    void updateStatus_invalidStatus_throws10002() {
        assertThatThrownBy(() -> service.updateStatus(ADMIN_ID, USER_ID, "BANNED"))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(10002));
        assertThatThrownBy(() -> service.updateStatus(ADMIN_ID, USER_ID, "  "))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(10002));
        assertThatThrownBy(() -> service.updateStatus(ADMIN_ID, USER_ID, null))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(10002));

        verifyNoInteractions(userRepository, adminOperationRepository);
    }

    // ------------------------------------------------------------------ warnUser (M8)

    @Test
    void warnUser_seeker_writesOperationLogAndPublishesPlatformWarning() {
        User target = user(USER_ID, "13812345678", "小明", "SEEKER", "ACTIVE");
        when(userRepository.findById(USER_ID)).thenReturn(Optional.of(target));

        service.warnUser(ADMIN_ID, USER_ID, "  发布虚假招聘信息  ");

        verify(adminOperationRepository).insert(ADMIN_ID, USER_ID,
                AdminOperationRepository.ACTION_USER_WARNED, "发布虚假招聘信息");
        verify(eventPublisher).notifyUser(USER_ID, "PLATFORM_WARNING", "平台违规警告",
                "您的账号因违规收到平台警告：发布虚假招聘信息。请遵守平台规则，多次违规将面临账号禁用等处置。");
    }

    @Test
    void warnUser_adminTarget_throws20003WithMessageAndDoesNotWriteLogOrNotify() {
        User admin = user(ADMIN_ID, "13800000000", "平台管理员", "ADMIN", "ACTIVE");
        when(userRepository.findById(ADMIN_ID)).thenReturn(Optional.of(admin));

        assertThatThrownBy(() -> service.warnUser(ADMIN_ID, ADMIN_ID, "违规"))
                .isInstanceOfSatisfying(BizException.class, ex -> {
                    assertThat(ex.getCode()).isEqualTo(20003);
                    assertThat(ex.getMessage()).isEqualTo("不可操作管理员账号");
                });

        verifyNoInteractions(adminOperationRepository, eventPublisher);
    }

    @Test
    void warnUser_notFound_throws21001() {
        when(userRepository.findById(99999L)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.warnUser(ADMIN_ID, 99999L, "违规"))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(21001));

        verifyNoInteractions(adminOperationRepository, eventPublisher);
    }

    @Test
    void warnUser_invalidReason_throws10002WithoutQuerying() {
        for (String reason : new String[]{null, "", "   ", "原".repeat(201)}) {
            assertThatThrownBy(() -> service.warnUser(ADMIN_ID, USER_ID, reason))
                    .as("reason %s", reason)
                    .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(10002));
        }
        verifyNoInteractions(userRepository, adminOperationRepository, eventPublisher);
    }

    @Test
    void warnUser_notificationFailure_stillSucceedsAndLogsOperation() {
        User target = user(USER_ID, "13812345678", "小明", "HR", "ACTIVE");
        when(userRepository.findById(USER_ID)).thenReturn(Optional.of(target));
        doThrow(new IllegalStateException("kafka down"))
                .when(eventPublisher).notifyUser(anyLong(), eq("PLATFORM_WARNING"), anyString(), anyString());

        assertThatCode(() -> service.warnUser(ADMIN_ID, USER_ID, "违规内容"))
                .doesNotThrowAnyException();

        verify(adminOperationRepository).insert(ADMIN_ID, USER_ID,
                AdminOperationRepository.ACTION_USER_WARNED, "违规内容");
    }

    @Test
    void warnUser_withActiveTransaction_registersAfterCommitNotificationInsteadOfSendingInsideTx() {
        User target = user(USER_ID, "13812345678", "小明", "SEEKER", "ACTIVE");
        when(userRepository.findById(USER_ID)).thenReturn(Optional.of(target));
        TransactionSynchronizationManager.initSynchronization();
        try {
            service.warnUser(ADMIN_ID, USER_ID, "发布虚假招聘信息");

            verify(adminOperationRepository).insert(ADMIN_ID, USER_ID,
                    AdminOperationRepository.ACTION_USER_WARNED, "发布虚假招聘信息");
            verifyNoInteractions(eventPublisher);
            List<TransactionSynchronization> synchronizations =
                    TransactionSynchronizationManager.getSynchronizations();
            assertThat(synchronizations).hasSize(1);

            synchronizations.forEach(TransactionSynchronization::afterCommit);

            verify(eventPublisher).notifyUser(USER_ID, "PLATFORM_WARNING", "平台违规警告",
                    "您的账号因违规收到平台警告：发布虚假招聘信息。请遵守平台规则，多次违规将面临账号禁用等处置。");
        } finally {
            TransactionSynchronizationManager.clearSynchronization();
        }
    }

    @Test
    void warnUser_afterCommitNotificationFailure_isSwallowed() {
        User target = user(USER_ID, "13812345678", "小明", "SEEKER", "ACTIVE");
        when(userRepository.findById(USER_ID)).thenReturn(Optional.of(target));
        doThrow(new IllegalStateException("kafka down"))
                .when(eventPublisher).notifyUser(anyLong(), eq("PLATFORM_WARNING"), anyString(), anyString());
        TransactionSynchronizationManager.initSynchronization();
        try {
            service.warnUser(ADMIN_ID, USER_ID, "违规内容");

            List<TransactionSynchronization> synchronizations =
                    TransactionSynchronizationManager.getSynchronizations();
            assertThat(synchronizations).hasSize(1);
            assertThatCode(() -> synchronizations.forEach(TransactionSynchronization::afterCommit))
                    .doesNotThrowAnyException();

            verify(eventPublisher).notifyUser(USER_ID, "PLATFORM_WARNING", "平台违规警告",
                    "您的账号因违规收到平台警告：违规内容。请遵守平台规则，多次违规将面临账号禁用等处置。");
        } finally {
            TransactionSynchronizationManager.clearSynchronization();
        }
    }
}
