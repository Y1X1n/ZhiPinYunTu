package com.zhipinyuntu.fair.service;

import com.zhipinyuntu.common.error.BizException;
import com.zhipinyuntu.common.mq.EventPublisher;
import com.zhipinyuntu.common.result.PageResult;
import com.zhipinyuntu.fair.domain.FairParticipation;
import com.zhipinyuntu.fair.domain.FairStatus;
import com.zhipinyuntu.fair.domain.FairType;
import com.zhipinyuntu.fair.domain.JobFair;
import com.zhipinyuntu.fair.domain.ParticipationStatus;
import com.zhipinyuntu.fair.dto.AdminParticipationItem;
import com.zhipinyuntu.fair.dto.CreateFairRequest;
import com.zhipinyuntu.fair.dto.FairAdminResponse;
import com.zhipinyuntu.fair.dto.UpdateFairRequest;
import com.zhipinyuntu.fair.repository.FairCompanyRepository;
import com.zhipinyuntu.fair.repository.FairRepository;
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
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * FairAdminService 单测：招聘会创建/编辑/发布/下线状态机（42001/42002/10002）、
 * 列表状态过滤（空=全部、具体值精确过滤、非法值 10002）、参展报名审核
 * （仅 PENDING 可审 42005、驳回原因必填 10002、FAIR_AUDIT 站内信通知内容）。
 */
@ExtendWith(MockitoExtension.class)
class FairAdminServiceTest {

    private static final long ADMIN_UID = 1L;
    private static final long HR_UID = 42L;
    private static final long FAIR_ID = 30L;
    private static final long PARTICIPATION_ID = 100L;
    private static final long COMPANY_ID = 20L;
    private static final OffsetDateTime START = OffsetDateTime.parse("2026-12-25T09:00:00+08:00");
    private static final OffsetDateTime END = OffsetDateTime.parse("2026-12-26T18:00:00+08:00");
    private static final OffsetDateTime NOW = OffsetDateTime.parse("2026-12-21T10:00:00+08:00");
    private static final String FAIR_TITLE = "2026 冬季招聘会";

    @Mock
    private FairRepository fairRepository;
    @Mock
    private FairCompanyRepository companyRepository;
    @Mock
    private EventPublisher eventPublisher;

    private FairAdminService service;

    @BeforeEach
    void setUp() {
        service = new FairAdminService(fairRepository, companyRepository, eventPublisher);
    }

    private static JobFair fair(FairStatus status) {
        return new JobFair(FAIR_ID, FAIR_TITLE, FairType.SOCIAL, START, END, "上海张江", null, "简介", null,
                status, ADMIN_UID, NOW, NOW);
    }

    private static FairParticipation participation(ParticipationStatus status, Long appliedBy) {
        return new FairParticipation(PARTICIPATION_ID, FAIR_ID, COMPANY_ID, "某某科技", status, appliedBy, null,
                null, NOW, NOW);
    }

    private static CreateFairRequest createRequest(String title, String type, OffsetDateTime start, OffsetDateTime end) {
        return new CreateFairRequest(title, type, start, end, " 上海张江 ", " ", " 简介 ", null);
    }

    // ---------------- 管理端招聘会列表 ----------------

    @Test
    void listFairs_blankStatus_returnsAllRecordsPage1PageSize10() {
        FairAdminResponse item = new FairAdminResponse(FAIR_ID, FAIR_TITLE, "SOCIAL", START, END, "上海张江", null,
                "简介", null, "DRAFT", 2L, 1L, NOW, NOW);
        when(fairRepository.countAdmin(null)).thenReturn(1L);
        when(fairRepository.listAdmin(null, 10, 0L)).thenReturn(List.of(item));

        PageResult<FairAdminResponse> result = service.listFairs("  ", 0, 0);

        assertThat(result.total()).isEqualTo(1);
        assertThat(result.page()).isEqualTo(1);
        assertThat(result.pageSize()).isEqualTo(10);
        assertThat(result.items()).containsExactly(item);
        verify(fairRepository).countAdmin(null);
    }

    @Test
    void listFairs_specificStatus_filtersExactlyAndClampsPageSize() {
        when(fairRepository.countAdmin("PUBLISHED")).thenReturn(0L);

        PageResult<FairAdminResponse> result = service.listFairs("published", 3, 500);

        assertThat(result.total()).isZero();
        assertThat(result.page()).isEqualTo(3);
        assertThat(result.pageSize()).isEqualTo(100);
        verify(fairRepository).countAdmin("PUBLISHED");
        verify(fairRepository, never()).listAdmin(any(), anyInt(), anyLong());
    }

    @Test
    void listFairs_invalidStatus_throws10002() {
        assertThatThrownBy(() -> service.listFairs("ARCHIVED", 1, 10))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(10002));
        verifyNoInteractions(fairRepository);
    }

    // ---------------- 新建招聘会 ----------------

    @Test
    void createFair_success_insertsDraftWithTrimmedFieldsAndAdminAsCreator() {
        when(fairRepository.insert(eq(FAIR_TITLE), eq("SOCIAL"), eq(START), eq(END), eq("上海张江"), eq(null),
                eq("简介"), eq(null), eq("DRAFT"), eq(ADMIN_UID))).thenReturn(77L);
        when(fairRepository.findById(77L)).thenReturn(Optional.of(new JobFair(77L, FAIR_TITLE, FairType.SOCIAL,
                START, END, "上海张江", null, "简介", null, FairStatus.DRAFT, ADMIN_UID, NOW, NOW)));
        when(companyRepository.countsByFair(77L)).thenReturn(new FairCompanyRepository.CompanyCounts(0L, 0L));

        FairAdminResponse response = service.createFair(ADMIN_UID,
                createRequest(" 2026 冬季招聘会 ", " social ", START, END));

        assertThat(response.id()).isEqualTo(77L);
        assertThat(response.title()).isEqualTo(FAIR_TITLE);
        assertThat(response.type()).isEqualTo("SOCIAL");
        assertThat(response.status()).isEqualTo("DRAFT");
        assertThat(response.companyCount()).isZero();
        assertThat(response.pendingCount()).isZero();
    }

    @Test
    void createFair_endNotAfterStart_throws10002() {
        assertThatThrownBy(() -> service.createFair(ADMIN_UID,
                createRequest(FAIR_TITLE, "SOCIAL", START, START)))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(10002));
        assertThatThrownBy(() -> service.createFair(ADMIN_UID,
                createRequest(FAIR_TITLE, "SOCIAL", END, START)))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(10002));
        verify(fairRepository, never()).insert(any(), any(), any(), any(), any(), any(), any(), any(), any(), any());
    }

    @Test
    void createFair_invalidType_throws10002() {
        assertThatThrownBy(() -> service.createFair(ADMIN_UID,
                createRequest(FAIR_TITLE, "ONLINE", START, END)))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(10002));
        verifyNoInteractions(fairRepository);
    }

    // ---------------- 编辑招聘会 ----------------

    @Test
    void updateFair_notFound_throws42001() {
        when(fairRepository.findByIdForUpdate(FAIR_ID)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.updateFair(FAIR_ID,
                new UpdateFairRequest(FAIR_TITLE, "SOCIAL", START, END, null, null, null, null)))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(42001));
        verify(fairRepository, never()).update(anyLong(), any(), any(), any(), any(), any(), any(), any(), any());
    }

    @Test
    void updateFair_offline_throws42002() {
        when(fairRepository.findByIdForUpdate(FAIR_ID)).thenReturn(Optional.of(fair(FairStatus.OFFLINE)));

        assertThatThrownBy(() -> service.updateFair(FAIR_ID,
                new UpdateFairRequest("新标题", "CAMPUS", START, END, null, null, null, null)))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(42002));
        verify(fairRepository, never()).update(anyLong(), any(), any(), any(), any(), any(), any(), any(), any());
    }

    @Test
    void updateFair_endNotAfterStart_throws10002() {
        when(fairRepository.findByIdForUpdate(FAIR_ID)).thenReturn(Optional.of(fair(FairStatus.DRAFT)));

        assertThatThrownBy(() -> service.updateFair(FAIR_ID,
                new UpdateFairRequest(FAIR_TITLE, "SOCIAL", START, START, null, null, null, null)))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(10002));
        verify(fairRepository, never()).update(anyLong(), any(), any(), any(), any(), any(), any(), any(), any());
    }

    @Test
    void updateFair_published_status_updatesFieldsAndReturnsUpdatedFair() {
        when(fairRepository.findByIdForUpdate(FAIR_ID)).thenReturn(Optional.of(fair(FairStatus.PUBLISHED)));
        when(fairRepository.update(FAIR_ID, "新标题", "CAMPUS", START, END, "北京", "https://live.example.com/2",
                "新简介", "https://cdn.example.com/new.png")).thenReturn(1);
        JobFair updated = new JobFair(FAIR_ID, "新标题", FairType.CAMPUS, START, END, "北京",
                "https://live.example.com/2", "新简介", "https://cdn.example.com/new.png",
                FairStatus.PUBLISHED, ADMIN_UID, NOW, NOW);
        when(fairRepository.findById(FAIR_ID)).thenReturn(Optional.of(updated));
        when(companyRepository.countsByFair(FAIR_ID)).thenReturn(new FairCompanyRepository.CompanyCounts(4L, 2L));

        FairAdminResponse response = service.updateFair(FAIR_ID, new UpdateFairRequest(" 新标题 ", "campus",
                START, END, "北京", "https://live.example.com/2", "新简介", "https://cdn.example.com/new.png"));

        assertThat(response.title()).isEqualTo("新标题");
        assertThat(response.type()).isEqualTo("CAMPUS");
        assertThat(response.status()).isEqualTo("PUBLISHED");
        assertThat(response.companyCount()).isEqualTo(4L);
        assertThat(response.pendingCount()).isEqualTo(2L);
    }

    // ---------------- 发布 / 下线状态机 ----------------

    @Test
    void publish_onlyDraftAllowed_else42002() {
        for (FairStatus status : new FairStatus[]{FairStatus.PUBLISHED, FairStatus.OFFLINE}) {
            when(fairRepository.findByIdForUpdate(FAIR_ID)).thenReturn(Optional.of(fair(status)));
            assertThatThrownBy(() -> service.publish(FAIR_ID))
                    .as("status %s", status)
                    .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(42002));
        }
        verify(fairRepository, never()).updateStatus(anyLong(), anyString(), anyString());
    }

    @Test
    void publish_notFound_throws42001() {
        when(fairRepository.findByIdForUpdate(FAIR_ID)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.publish(FAIR_ID))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(42001));
    }

    @Test
    void publish_success_draftToPublished() {
        when(fairRepository.findByIdForUpdate(FAIR_ID)).thenReturn(Optional.of(fair(FairStatus.DRAFT)));
        when(fairRepository.updateStatus(FAIR_ID, "DRAFT", "PUBLISHED")).thenReturn(1);
        when(fairRepository.findById(FAIR_ID)).thenReturn(Optional.of(fair(FairStatus.PUBLISHED)));
        when(companyRepository.countsByFair(FAIR_ID)).thenReturn(new FairCompanyRepository.CompanyCounts(0L, 0L));

        FairAdminResponse response = service.publish(FAIR_ID);

        assertThat(response.status()).isEqualTo("PUBLISHED");
        verify(fairRepository).updateStatus(FAIR_ID, "DRAFT", "PUBLISHED");
    }

    @Test
    void publish_casConflict_throws42002() {
        when(fairRepository.findByIdForUpdate(FAIR_ID)).thenReturn(Optional.of(fair(FairStatus.DRAFT)));
        when(fairRepository.updateStatus(FAIR_ID, "DRAFT", "PUBLISHED")).thenReturn(0);

        assertThatThrownBy(() -> service.publish(FAIR_ID))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(42002));
    }

    @Test
    void offline_onlyPublishedAllowed_else42002() {
        for (FairStatus status : new FairStatus[]{FairStatus.DRAFT, FairStatus.OFFLINE}) {
            when(fairRepository.findByIdForUpdate(FAIR_ID)).thenReturn(Optional.of(fair(status)));
            assertThatThrownBy(() -> service.offline(FAIR_ID))
                    .as("status %s", status)
                    .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(42002));
        }
        verify(fairRepository, never()).updateStatus(anyLong(), anyString(), anyString());
    }

    @Test
    void offline_success_publishedToOffline() {
        when(fairRepository.findByIdForUpdate(FAIR_ID)).thenReturn(Optional.of(fair(FairStatus.PUBLISHED)));
        when(fairRepository.updateStatus(FAIR_ID, "PUBLISHED", "OFFLINE")).thenReturn(1);
        when(fairRepository.findById(FAIR_ID)).thenReturn(Optional.of(fair(FairStatus.OFFLINE)));
        when(companyRepository.countsByFair(FAIR_ID)).thenReturn(new FairCompanyRepository.CompanyCounts(2L, 0L));

        FairAdminResponse response = service.offline(FAIR_ID);

        assertThat(response.status()).isEqualTo("OFFLINE");
        assertThat(response.companyCount()).isEqualTo(2L);
        verify(fairRepository).updateStatus(FAIR_ID, "PUBLISHED", "OFFLINE");
    }

    @Test
    void offline_notFound_throws42001() {
        when(fairRepository.findByIdForUpdate(FAIR_ID)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.offline(FAIR_ID))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(42001));
    }

    // ---------------- 参展报名审核队列 ----------------

    @Test
    void listParticipations_blankStatus_returnsAllRecords() {
        AdminParticipationItem item = new AdminParticipationItem(PARTICIPATION_ID, FAIR_ID, FAIR_TITLE, COMPANY_ID,
                "某某科技", "APPROVED", null, NOW);
        when(companyRepository.countAdmin(null)).thenReturn(1L);
        when(companyRepository.listAdmin(null, 10, 0L)).thenReturn(List.of(item));

        PageResult<AdminParticipationItem> result = service.listParticipations("", 0, 0);

        assertThat(result.total()).isEqualTo(1);
        assertThat(result.page()).isEqualTo(1);
        assertThat(result.pageSize()).isEqualTo(10);
        assertThat(result.items()).containsExactly(item);
        verify(companyRepository).countAdmin(null);
    }

    @Test
    void listParticipations_specificStatus_filtersExactly() {
        when(companyRepository.countAdmin("PENDING")).thenReturn(0L);

        PageResult<AdminParticipationItem> result = service.listParticipations(" pending ", 2, 20);

        assertThat(result.total()).isZero();
        assertThat(result.page()).isEqualTo(2);
        assertThat(result.pageSize()).isEqualTo(20);
        verify(companyRepository).countAdmin("PENDING");
        verify(companyRepository, never()).listAdmin(any(), anyInt(), anyLong());
    }

    @Test
    void listParticipations_invalidStatus_throws10002() {
        assertThatThrownBy(() -> service.listParticipations("DONE", 1, 10))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(10002));
        verifyNoInteractions(companyRepository);
    }

    // ---------------- 审核通过 / 驳回 ----------------

    @Test
    void approveParticipation_notFound_throws42005() {
        when(companyRepository.findByIdForUpdate(PARTICIPATION_ID)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.approveParticipation(PARTICIPATION_ID, ADMIN_UID))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(42005));
        verify(companyRepository, never()).markApproved(anyLong(), anyLong());
        verify(eventPublisher, never()).notifyUser(anyLong(), anyString(), anyString(), anyString());
    }

    @Test
    void approveParticipation_notPending_throws42005() {
        for (ParticipationStatus status : new ParticipationStatus[]{ParticipationStatus.APPROVED,
                ParticipationStatus.REJECTED}) {
            when(companyRepository.findByIdForUpdate(PARTICIPATION_ID))
                    .thenReturn(Optional.of(participation(status, HR_UID)));
            assertThatThrownBy(() -> service.approveParticipation(PARTICIPATION_ID, ADMIN_UID))
                    .as("participation status %s", status)
                    .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(42005));
        }
        verify(companyRepository, never()).markApproved(anyLong(), anyLong());
        verify(eventPublisher, never()).notifyUser(anyLong(), anyString(), anyString(), anyString());
    }

    @Test
    void approveParticipation_casConflict_throws42005() {
        when(companyRepository.findByIdForUpdate(PARTICIPATION_ID))
                .thenReturn(Optional.of(participation(ParticipationStatus.PENDING, HR_UID)));
        when(companyRepository.markApproved(PARTICIPATION_ID, ADMIN_UID)).thenReturn(0);

        assertThatThrownBy(() -> service.approveParticipation(PARTICIPATION_ID, ADMIN_UID))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(42005));
        verify(eventPublisher, never()).notifyUser(anyLong(), anyString(), anyString(), anyString());
    }

    @Test
    void approveParticipation_success_marksApprovedAndNotifiesAppliedHr() {
        when(companyRepository.findByIdForUpdate(PARTICIPATION_ID))
                .thenReturn(Optional.of(participation(ParticipationStatus.PENDING, HR_UID)));
        when(companyRepository.markApproved(PARTICIPATION_ID, ADMIN_UID)).thenReturn(1);
        when(fairRepository.findById(FAIR_ID)).thenReturn(Optional.of(fair(FairStatus.PUBLISHED)));

        AdminParticipationItem item = service.approveParticipation(PARTICIPATION_ID, ADMIN_UID);

        assertThat(item.id()).isEqualTo(PARTICIPATION_ID);
        assertThat(item.fairId()).isEqualTo(FAIR_ID);
        assertThat(item.fairTitle()).isEqualTo(FAIR_TITLE);
        assertThat(item.companyId()).isEqualTo(COMPANY_ID);
        assertThat(item.companyName()).isEqualTo("某某科技");
        assertThat(item.status()).isEqualTo("APPROVED");
        assertThat(item.rejectReason()).isNull();
        assertThat(item.createdAt()).isEqualTo(NOW);
        verify(companyRepository).markApproved(PARTICIPATION_ID, ADMIN_UID);
        verify(eventPublisher).notifyUser(HR_UID, "FAIR_AUDIT", "参展报名通过",
                "《2026 冬季招聘会》参展报名已通过，可关联在招职位");
    }

    @Test
    void approveParticipation_nullAppliedBy_skipsNotification() {
        when(companyRepository.findByIdForUpdate(PARTICIPATION_ID))
                .thenReturn(Optional.of(participation(ParticipationStatus.PENDING, null)));
        when(companyRepository.markApproved(PARTICIPATION_ID, ADMIN_UID)).thenReturn(1);
        when(fairRepository.findById(FAIR_ID)).thenReturn(Optional.of(fair(FairStatus.PUBLISHED)));

        AdminParticipationItem item = service.approveParticipation(PARTICIPATION_ID, ADMIN_UID);

        assertThat(item.status()).isEqualTo("APPROVED");
        verify(eventPublisher, never()).notifyUser(anyLong(), anyString(), anyString(), anyString());
    }

    @Test
    void rejectParticipation_blankReason_throws10002() {
        for (String reason : new String[]{null, "", "   "}) {
            assertThatThrownBy(() -> service.rejectParticipation(PARTICIPATION_ID, ADMIN_UID, reason))
                    .as("reason %s", reason)
                    .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(10002));
        }
        verifyNoInteractions(fairRepository, companyRepository, eventPublisher);
    }

    @Test
    void rejectParticipation_notFoundOrNotPending_throws42005() {
        when(companyRepository.findByIdForUpdate(PARTICIPATION_ID)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.rejectParticipation(PARTICIPATION_ID, ADMIN_UID, "资质不符"))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(42005));

        for (ParticipationStatus status : new ParticipationStatus[]{ParticipationStatus.APPROVED,
                ParticipationStatus.REJECTED}) {
            when(companyRepository.findByIdForUpdate(PARTICIPATION_ID))
                    .thenReturn(Optional.of(participation(status, HR_UID)));
            assertThatThrownBy(() -> service.rejectParticipation(PARTICIPATION_ID, ADMIN_UID, "资质不符"))
                    .as("participation status %s", status)
                    .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(42005));
        }
        verify(companyRepository, never()).markRejected(anyLong(), anyLong(), anyString());
        verify(eventPublisher, never()).notifyUser(anyLong(), anyString(), anyString(), anyString());
    }

    @Test
    void rejectParticipation_casConflict_throws42005() {
        when(companyRepository.findByIdForUpdate(PARTICIPATION_ID))
                .thenReturn(Optional.of(participation(ParticipationStatus.PENDING, HR_UID)));
        when(companyRepository.markRejected(PARTICIPATION_ID, ADMIN_UID, "资质不符")).thenReturn(0);

        assertThatThrownBy(() -> service.rejectParticipation(PARTICIPATION_ID, ADMIN_UID, "资质不符"))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(42005));
        verify(eventPublisher, never()).notifyUser(anyLong(), anyString(), anyString(), anyString());
    }

    @Test
    void rejectParticipation_success_marksRejectedAndNotifiesWithReason() {
        when(companyRepository.findByIdForUpdate(PARTICIPATION_ID))
                .thenReturn(Optional.of(participation(ParticipationStatus.PENDING, HR_UID)));
        when(companyRepository.markRejected(PARTICIPATION_ID, ADMIN_UID, "资质材料不清晰")).thenReturn(1);
        when(fairRepository.findById(FAIR_ID)).thenReturn(Optional.of(fair(FairStatus.PUBLISHED)));

        AdminParticipationItem item = service.rejectParticipation(PARTICIPATION_ID, ADMIN_UID, " 资质材料不清晰 ");

        assertThat(item.status()).isEqualTo("REJECTED");
        assertThat(item.rejectReason()).isEqualTo("资质材料不清晰");
        assertThat(item.fairTitle()).isEqualTo(FAIR_TITLE);
        verify(companyRepository).markRejected(PARTICIPATION_ID, ADMIN_UID, "资质材料不清晰");
        verify(eventPublisher).notifyUser(HR_UID, "FAIR_AUDIT", "参展报名被驳回",
                "《2026 冬季招聘会》参展报名被驳回：资质材料不清晰");
    }
}
