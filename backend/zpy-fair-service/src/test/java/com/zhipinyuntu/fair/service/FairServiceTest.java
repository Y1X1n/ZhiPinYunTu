package com.zhipinyuntu.fair.service;

import com.zhipinyuntu.common.error.BizException;
import com.zhipinyuntu.common.error.CommonErrorCode;
import com.zhipinyuntu.common.result.PageResult;
import com.zhipinyuntu.fair.client.CompanyClient;
import com.zhipinyuntu.fair.client.JobClient;
import com.zhipinyuntu.fair.domain.FairJob;
import com.zhipinyuntu.fair.domain.FairParticipation;
import com.zhipinyuntu.fair.domain.FairStatus;
import com.zhipinyuntu.fair.domain.FairType;
import com.zhipinyuntu.fair.domain.JobFair;
import com.zhipinyuntu.fair.domain.ParticipationStatus;
import com.zhipinyuntu.fair.dto.CompanyBrief;
import com.zhipinyuntu.fair.dto.FairDetailResponse;
import com.zhipinyuntu.fair.dto.FairJobBrief;
import com.zhipinyuntu.fair.dto.FairListItem;
import com.zhipinyuntu.fair.dto.LinkJobResponse;
import com.zhipinyuntu.fair.dto.MyFairDetailResponse;
import com.zhipinyuntu.fair.dto.MyFairItem;
import com.zhipinyuntu.fair.dto.ParticipationResponse;
import com.zhipinyuntu.fair.error.FairErrorCode;
import com.zhipinyuntu.fair.repository.FairCompanyRepository;
import com.zhipinyuntu.fair.repository.FairJobRepository;
import com.zhipinyuntu.fair.repository.FairRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DuplicateKeyException;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * FairService 单测（公开列表 / 详情、报名参展、关联与解除职位、my-fairs、my-fair）：
 * 状态守卫（42001/42002/42003/42004/42005/42006/42007）、企业校验（40012/30001）、
 * job-service 快照失败降级跳过、职位归属校验与幂等关联。
 */
@ExtendWith(MockitoExtension.class)
class FairServiceTest {

    private static final long HR_UID = 10L;
    private static final long OTHER_HR_UID = 11L;
    private static final long COMPANY_ID = 20L;
    private static final long OTHER_COMPANY_ID = 21L;
    private static final long FAIR_ID = 30L;
    private static final long PARTICIPATION_ID = 100L;
    private static final String AUTH = "Bearer hr-token";
    private static final OffsetDateTime START = OffsetDateTime.parse("2026-12-25T09:00:00+08:00");
    private static final OffsetDateTime END = OffsetDateTime.parse("2026-12-26T18:00:00+08:00");
    private static final OffsetDateTime NOW = OffsetDateTime.parse("2026-12-21T10:00:00+08:00");

    @Mock
    private FairRepository fairRepository;
    @Mock
    private FairCompanyRepository companyRepository;
    @Mock
    private FairJobRepository fairJobRepository;
    @Mock
    private CompanyClient companyClient;
    @Mock
    private JobClient jobClient;

    private FairService service;

    @BeforeEach
    void setUp() {
        service = new FairService(fairRepository, companyRepository, fairJobRepository, companyClient, jobClient);
    }

    private static JobFair fair(FairStatus status) {
        return new JobFair(FAIR_ID, "2026 冬季招聘会", FairType.SOCIAL, START, END, "上海张江",
                "https://live.example.com/1", "简介", "https://cdn.example.com/cover.png", status, 1L, NOW, NOW);
    }

    private static FairParticipation participation(ParticipationStatus status, Long appliedBy) {
        return new FairParticipation(PARTICIPATION_ID, FAIR_ID, COMPANY_ID, "某某科技", status, appliedBy, null,
                status == ParticipationStatus.REJECTED ? "资质不符" : null, NOW, NOW);
    }

    private static CompanyClient.CompanyInfo company(String certStatus) {
        return new CompanyClient.CompanyInfo(COMPANY_ID, "某某科技", certStatus);
    }

    private static JobClient.JobSnapshot job(long id, Long hrUserId, long companyId, String status) {
        return new JobClient.JobSnapshot(id, hrUserId, companyId, "某某科技", "Java 后端工程师", status, "上海",
                "技术", "FULL_TIME", 15000, 25000, false, "3-5年", "本科");
    }

    private static void assertBizCode(Throwable ex, int code) {
        assertThat(ex).isInstanceOfSatisfying(BizException.class,
                biz -> assertThat(biz.getCode()).isEqualTo(code));
    }

    // ---------------- 公开招聘列表 ----------------

    @Test
    void listPublicFairs_blankType_queriesAllAndClampsPaging() {
        FairListItem item = new FairListItem(FAIR_ID, "2026 冬季招聘会", "SOCIAL", START, END, "上海张江",
                "https://live.example.com/1", "简介", null, 2L);
        when(fairRepository.countPublished(null)).thenReturn(1L);
        when(fairRepository.listPublished(null, 10, 0L)).thenReturn(List.of(item));

        PageResult<FairListItem> result = service.listPublicFairs(null, 0, 0);

        assertThat(result.total()).isEqualTo(1);
        assertThat(result.page()).isEqualTo(1);
        assertThat(result.pageSize()).isEqualTo(10);
        assertThat(result.items()).containsExactly(item);
    }

    @Test
    void listPublicFairs_typeNormalizedAndPageSizeClampedTo100() {
        when(fairRepository.countPublished("CAMPUS")).thenReturn(0L);

        PageResult<FairListItem> result = service.listPublicFairs(" campus ", 2, 500);

        assertThat(result.total()).isZero();
        assertThat(result.page()).isEqualTo(2);
        assertThat(result.pageSize()).isEqualTo(100);
        assertThat(result.items()).isEmpty();
        verify(fairRepository).countPublished("CAMPUS");
        verify(fairRepository, never()).listPublished(any(), anyInt(), anyLong());
    }

    @Test
    void listPublicFairs_invalidType_throws10002() {
        assertThatThrownBy(() -> service.listPublicFairs("ONLINE", 1, 10))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(10002));
        verifyNoInteractions(fairRepository);
    }

    // ---------------- 公开招聘详情 ----------------

    @Test
    void getPublicFairDetail_notFoundOrNotPublished_throws42001() {
        when(fairRepository.findById(FAIR_ID)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.getPublicFairDetail(FAIR_ID))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(42001));

        for (FairStatus status : new FairStatus[]{FairStatus.DRAFT, FairStatus.OFFLINE}) {
            when(fairRepository.findById(FAIR_ID)).thenReturn(Optional.of(fair(status)));
            assertThatThrownBy(() -> service.getPublicFairDetail(FAIR_ID))
                    .as("status %s", status)
                    .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(42001));
        }
        verifyNoInteractions(companyRepository, fairJobRepository, jobClient);
    }

    @Test
    void getPublicFairDetail_keepsOnlyPublishedJobs_andSkipsSnapshotFailures() {
        when(fairRepository.findById(FAIR_ID)).thenReturn(Optional.of(fair(FairStatus.PUBLISHED)));
        when(companyRepository.listApprovedByFair(FAIR_ID))
                .thenReturn(List.of(new CompanyBrief(COMPANY_ID, "某某科技")));
        when(fairJobRepository.listByFair(FAIR_ID)).thenReturn(List.of(
                new FairJob(1L, FAIR_ID, COMPANY_ID, 501L, NOW),
                new FairJob(2L, FAIR_ID, COMPANY_ID, 502L, NOW),
                new FairJob(3L, FAIR_ID, COMPANY_ID, 503L, NOW),
                new FairJob(4L, FAIR_ID, COMPANY_ID, 504L, NOW)));
        when(jobClient.fetchSnapshot(501L)).thenReturn(Optional.of(job(501L, HR_UID, COMPANY_ID, "PUBLISHED")));
        when(jobClient.fetchSnapshot(502L)).thenReturn(Optional.of(job(502L, HR_UID, COMPANY_ID, "PAUSED")));
        when(jobClient.fetchSnapshot(503L)).thenThrow(new BizException(CommonErrorCode.SERVICE_UNAVAILABLE));
        when(jobClient.fetchSnapshot(504L)).thenReturn(Optional.empty());

        FairDetailResponse detail = service.getPublicFairDetail(FAIR_ID);

        assertThat(detail.id()).isEqualTo(FAIR_ID);
        assertThat(detail.title()).isEqualTo("2026 冬季招聘会");
        assertThat(detail.type()).isEqualTo("SOCIAL");
        assertThat(detail.companies()).containsExactly(new CompanyBrief(COMPANY_ID, "某某科技"));
        assertThat(detail.jobs()).extracting(FairJobBrief::id).containsExactly(501L);
        FairJobBrief job = detail.jobs().get(0);
        assertThat(job.title()).isEqualTo("Java 后端工程师");
        assertThat(job.companyName()).isEqualTo("某某科技");
        assertThat(job.city()).isEqualTo("上海");
        assertThat(job.category()).isEqualTo("技术");
        assertThat(job.workType()).isEqualTo("FULL_TIME");
        assertThat(job.salaryMin()).isEqualTo(15000);
        assertThat(job.salaryMax()).isEqualTo(25000);
        assertThat(job.salaryNegotiable()).isFalse();
        assertThat(job.experience()).isEqualTo("3-5年");
        assertThat(job.education()).isEqualTo("本科");
    }

    // ---------------- 报名参展 ----------------

    @Test
    void apply_success_createsPendingRecordWithCompanySnapshotAndAppliedBy() {
        when(fairRepository.findById(FAIR_ID)).thenReturn(Optional.of(fair(FairStatus.PUBLISHED)));
        when(companyClient.fetchMine(AUTH)).thenReturn(Optional.of(company("APPROVED")));
        when(companyRepository.findByFairAndCompany(FAIR_ID, COMPANY_ID)).thenReturn(Optional.empty());
        when(companyRepository.insert(FAIR_ID, COMPANY_ID, "某某科技", HR_UID, "PENDING"))
                .thenReturn(PARTICIPATION_ID);
        when(companyRepository.findById(PARTICIPATION_ID))
                .thenReturn(Optional.of(participation(ParticipationStatus.PENDING, HR_UID)));

        ParticipationResponse response = service.apply(HR_UID, AUTH, FAIR_ID);

        assertThat(response.id()).isEqualTo(PARTICIPATION_ID);
        assertThat(response.fairId()).isEqualTo(FAIR_ID);
        assertThat(response.companyId()).isEqualTo(COMPANY_ID);
        assertThat(response.companyName()).isEqualTo("某某科技");
        assertThat(response.status()).isEqualTo("PENDING");
        assertThat(response.rejectReason()).isNull();
        assertThat(response.createdAt()).isEqualTo(NOW);
        verify(companyRepository).insert(FAIR_ID, COMPANY_ID, "某某科技", HR_UID, "PENDING");
    }

    @Test
    void apply_fairNotFound_throws42001() {
        when(fairRepository.findById(FAIR_ID)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.apply(HR_UID, AUTH, FAIR_ID))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(42001));
        verifyNoInteractions(companyClient);
    }

    @Test
    void apply_fairNotPublished_throws42002() {
        for (FairStatus status : new FairStatus[]{FairStatus.DRAFT, FairStatus.OFFLINE}) {
            when(fairRepository.findById(FAIR_ID)).thenReturn(Optional.of(fair(status)));
            assertThatThrownBy(() -> service.apply(HR_UID, AUTH, FAIR_ID))
                    .as("status %s", status)
                    .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(42002));
        }
        verifyNoInteractions(companyClient, companyRepository);
    }

    @Test
    void apply_noCompany_throws40012() {
        when(fairRepository.findById(FAIR_ID)).thenReturn(Optional.of(fair(FairStatus.PUBLISHED)));
        when(companyClient.fetchMine(AUTH)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.apply(HR_UID, AUTH, FAIR_ID))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(40012));
        verify(companyRepository, never()).insert(anyLong(), anyLong(), any(), any(), anyString());
    }

    @Test
    void apply_companyNotApproved_throws30001() {
        for (String certStatus : new String[]{"DRAFT", "REVIEWING", "REJECTED"}) {
            when(fairRepository.findById(FAIR_ID)).thenReturn(Optional.of(fair(FairStatus.PUBLISHED)));
            when(companyClient.fetchMine(AUTH)).thenReturn(Optional.of(company(certStatus)));
            assertThatThrownBy(() -> service.apply(HR_UID, AUTH, FAIR_ID))
                    .as("certStatus %s", certStatus)
                    .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(30001));
        }
        verify(companyRepository, never()).findByFairAndCompany(anyLong(), anyLong());
    }

    @Test
    void apply_existingParticipation_throws42004() {
        when(fairRepository.findById(FAIR_ID)).thenReturn(Optional.of(fair(FairStatus.PUBLISHED)));
        when(companyClient.fetchMine(AUTH)).thenReturn(Optional.of(company("APPROVED")));
        when(companyRepository.findByFairAndCompany(FAIR_ID, COMPANY_ID))
                .thenReturn(Optional.of(participation(ParticipationStatus.PENDING, HR_UID)));

        assertThatThrownBy(() -> service.apply(HR_UID, AUTH, FAIR_ID))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(42004));
        verify(companyRepository, never()).insert(anyLong(), anyLong(), any(), any(), anyString());
    }

    @Test
    void apply_concurrentDuplicateKey_throws42004() {
        when(fairRepository.findById(FAIR_ID)).thenReturn(Optional.of(fair(FairStatus.PUBLISHED)));
        when(companyClient.fetchMine(AUTH)).thenReturn(Optional.of(company("APPROVED")));
        when(companyRepository.findByFairAndCompany(FAIR_ID, COMPANY_ID)).thenReturn(Optional.empty());
        when(companyRepository.insert(FAIR_ID, COMPANY_ID, "某某科技", HR_UID, "PENDING"))
                .thenThrow(new DuplicateKeyException("duplicate key"));

        assertThatThrownBy(() -> service.apply(HR_UID, AUTH, FAIR_ID))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(42004));
    }

    // ---------------- 关联职位 ----------------

    @Test
    void linkJob_noCompanyOrNoParticipation_throws42003() {
        when(fairRepository.findById(FAIR_ID)).thenReturn(Optional.of(fair(FairStatus.PUBLISHED)));

        when(companyClient.fetchMine(AUTH)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.linkJob(HR_UID, AUTH, FAIR_ID, 501L))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(42003));

        when(companyClient.fetchMine(AUTH)).thenReturn(Optional.of(company("APPROVED")));
        when(companyRepository.findByFairAndCompany(FAIR_ID, COMPANY_ID)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.linkJob(HR_UID, AUTH, FAIR_ID, 501L))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(42003));

        verifyNoInteractions(jobClient, fairJobRepository);
    }

    @Test
    void linkJob_participationNotApproved_throws42005() {
        for (ParticipationStatus status : new ParticipationStatus[]{ParticipationStatus.PENDING,
                ParticipationStatus.REJECTED}) {
            when(fairRepository.findById(FAIR_ID)).thenReturn(Optional.of(fair(FairStatus.PUBLISHED)));
            when(companyClient.fetchMine(AUTH)).thenReturn(Optional.of(company("APPROVED")));
            when(companyRepository.findByFairAndCompany(FAIR_ID, COMPANY_ID))
                    .thenReturn(Optional.of(participation(status, HR_UID)));
            assertThatThrownBy(() -> service.linkJob(HR_UID, AUTH, FAIR_ID, 501L))
                    .as("participation status %s", status)
                    .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(42005));
        }
        verifyNoInteractions(jobClient, fairJobRepository);
    }

    @Test
    void linkJob_fairNotPublished_throws42002() {
        when(fairRepository.findById(FAIR_ID)).thenReturn(Optional.of(fair(FairStatus.OFFLINE)));
        when(companyClient.fetchMine(AUTH)).thenReturn(Optional.of(company("APPROVED")));
        when(companyRepository.findByFairAndCompany(FAIR_ID, COMPANY_ID))
                .thenReturn(Optional.of(participation(ParticipationStatus.APPROVED, HR_UID)));

        assertThatThrownBy(() -> service.linkJob(HR_UID, AUTH, FAIR_ID, 501L))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(42002));
        verifyNoInteractions(jobClient, fairJobRepository);
    }

    @Test
    void linkJob_fairNotFound_throws42001() {
        when(fairRepository.findById(FAIR_ID)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.linkJob(HR_UID, AUTH, FAIR_ID, 501L))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(42001));
        verifyNoInteractions(companyClient, jobClient);
    }

    @Test
    void linkJob_jobNotFound_throws42006() {
        stubApprovedParticipationOnPublishedFair();
        when(jobClient.fetchSnapshot(501L)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.linkJob(HR_UID, AUTH, FAIR_ID, 501L))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(42006));
        verify(fairJobRepository, never()).insertIfAbsent(anyLong(), anyLong(), anyLong());
    }

    @Test
    void linkJob_jobNotOwnedByHrOrCompany_throws42006() {
        stubApprovedParticipationOnPublishedFair();

        when(jobClient.fetchSnapshot(501L)).thenReturn(Optional.of(job(501L, OTHER_HR_UID, COMPANY_ID, "PUBLISHED")));
        assertThatThrownBy(() -> service.linkJob(HR_UID, AUTH, FAIR_ID, 501L))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(42006));

        when(jobClient.fetchSnapshot(502L))
                .thenReturn(Optional.of(job(502L, HR_UID, OTHER_COMPANY_ID, "PUBLISHED")));
        assertThatThrownBy(() -> service.linkJob(HR_UID, AUTH, FAIR_ID, 502L))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(42006));

        when(jobClient.fetchSnapshot(503L)).thenReturn(Optional.of(job(503L, null, COMPANY_ID, "PUBLISHED")));
        assertThatThrownBy(() -> service.linkJob(HR_UID, AUTH, FAIR_ID, 503L))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(42006));

        verify(fairJobRepository, never()).insertIfAbsent(anyLong(), anyLong(), anyLong());
    }

    @Test
    void linkJob_jobNotPublished_throws42007() {
        stubApprovedParticipationOnPublishedFair();
        for (String status : new String[]{"DRAFT", "REVIEWING", "REJECTED", "PAUSED", "OFFLINE"}) {
            when(jobClient.fetchSnapshot(501L)).thenReturn(Optional.of(job(501L, HR_UID, COMPANY_ID, status)));
            assertThatThrownBy(() -> service.linkJob(HR_UID, AUTH, FAIR_ID, 501L))
                    .as("job status %s", status)
                    .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(42007));
        }
        verify(fairJobRepository, never()).insertIfAbsent(anyLong(), anyLong(), anyLong());
    }

    @Test
    void linkJob_success_insertsIdempotentlyAndReturnsIds() {
        stubApprovedParticipationOnPublishedFair();
        when(jobClient.fetchSnapshot(501L)).thenReturn(Optional.of(job(501L, HR_UID, COMPANY_ID, "PUBLISHED")));
        when(fairJobRepository.insertIfAbsent(FAIR_ID, COMPANY_ID, 501L)).thenReturn(1).thenReturn(0);

        LinkJobResponse first = service.linkJob(HR_UID, AUTH, FAIR_ID, 501L);
        LinkJobResponse second = service.linkJob(HR_UID, AUTH, FAIR_ID, 501L);

        assertThat(first.fairId()).isEqualTo(FAIR_ID);
        assertThat(first.jobId()).isEqualTo(501L);
        assertThat(second).isEqualTo(first);
        verify(fairJobRepository, org.mockito.Mockito.times(2)).insertIfAbsent(FAIR_ID, COMPANY_ID, 501L);
    }

    @Test
    void linkJob_nullOrNonPositiveJobId_throws10002() {
        assertThatThrownBy(() -> service.linkJob(HR_UID, AUTH, FAIR_ID, null)).satisfies(ex -> assertBizCode(ex, 10002));
        assertThatThrownBy(() -> service.linkJob(HR_UID, AUTH, FAIR_ID, 0L)).satisfies(ex -> assertBizCode(ex, 10002));
        verifyNoInteractions(fairRepository, companyClient, jobClient);
    }

    // ---------------- 解除职位 ----------------

    @Test
    void unlinkJob_deletesForOwnCompany_idempotentWhenNoCompany() {
        when(companyClient.fetchMine(AUTH)).thenReturn(Optional.of(company("APPROVED")));
        when(fairJobRepository.delete(FAIR_ID, COMPANY_ID, 501L)).thenReturn(1);

        LinkJobResponse response = service.unlinkJob(AUTH, FAIR_ID, 501L);

        assertThat(response.fairId()).isEqualTo(FAIR_ID);
        assertThat(response.jobId()).isEqualTo(501L);
        verify(fairJobRepository).delete(FAIR_ID, COMPANY_ID, 501L);

        when(companyClient.fetchMine(AUTH)).thenReturn(Optional.empty());
        LinkJobResponse noCompany = service.unlinkJob(AUTH, FAIR_ID, 502L);
        assertThat(noCompany.jobId()).isEqualTo(502L);
        verify(fairJobRepository, never()).delete(FAIR_ID, COMPANY_ID, 502L);
    }

    // ---------------- my-fairs / my-fair ----------------

    @Test
    void myFairs_noCompany_returnsEmptyPage() {
        when(companyClient.fetchMine(AUTH)).thenReturn(Optional.empty());

        PageResult<MyFairItem> result = service.myFairs(AUTH, 0, 0);

        assertThat(result.total()).isZero();
        assertThat(result.page()).isEqualTo(1);
        assertThat(result.pageSize()).isEqualTo(10);
        assertThat(result.items()).isEmpty();
        verifyNoInteractions(companyRepository);
    }

    @Test
    void myFairs_returnsPagedItemsForOwnCompany() {
        MyFairItem item = new MyFairItem(FAIR_ID, "2026 冬季招聘会", "SOCIAL", START, END, "上海张江",
                null, "PUBLISHED", "APPROVED", null);
        when(companyClient.fetchMine(AUTH)).thenReturn(Optional.of(company("APPROVED")));
        when(companyRepository.countByCompanyId(COMPANY_ID)).thenReturn(1L);
        when(companyRepository.listByCompanyId(COMPANY_ID, 5, 5L)).thenReturn(List.of(item));

        PageResult<MyFairItem> result = service.myFairs(AUTH, 2, 5);

        assertThat(result.total()).isEqualTo(1);
        assertThat(result.page()).isEqualTo(2);
        assertThat(result.pageSize()).isEqualTo(5);
        assertThat(result.items()).containsExactly(item);
    }

    @Test
    void myFair_returnsFairInfoParticipationAndLinkedJobs() {
        when(fairRepository.findById(FAIR_ID)).thenReturn(Optional.of(fair(FairStatus.PUBLISHED)));
        when(companyClient.fetchMine(AUTH)).thenReturn(Optional.of(company("APPROVED")));
        when(companyRepository.findByFairAndCompany(FAIR_ID, COMPANY_ID))
                .thenReturn(Optional.of(participation(ParticipationStatus.APPROVED, HR_UID)));
        when(fairJobRepository.listByFairAndCompany(FAIR_ID, COMPANY_ID)).thenReturn(List.of(
                new FairJob(1L, FAIR_ID, COMPANY_ID, 501L, NOW),
                new FairJob(2L, FAIR_ID, COMPANY_ID, 502L, NOW)));
        when(jobClient.fetchSnapshot(501L)).thenReturn(Optional.of(job(501L, HR_UID, COMPANY_ID, "PUBLISHED")));
        when(jobClient.fetchSnapshot(502L)).thenThrow(new BizException(CommonErrorCode.SERVICE_UNAVAILABLE));
        when(companyRepository.countsByFair(FAIR_ID)).thenReturn(new FairCompanyRepository.CompanyCounts(3L, 1L));

        MyFairDetailResponse detail = service.myFair(AUTH, FAIR_ID);

        assertThat(detail.fair().id()).isEqualTo(FAIR_ID);
        assertThat(detail.fair().title()).isEqualTo("2026 冬季招聘会");
        assertThat(detail.fair().status()).isEqualTo("PUBLISHED");
        assertThat(detail.fair().companyCount()).isEqualTo(3L);
        assertThat(detail.participation()).isNotNull();
        assertThat(detail.participation().status()).isEqualTo("APPROVED");
        assertThat(detail.participation().rejectReason()).isNull();
        assertThat(detail.jobs()).extracting(MyFairDetailResponse.MyFairJob::jobId).containsExactly(501L);
        assertThat(detail.jobs().get(0).title()).isEqualTo("Java 后端工程师");
        assertThat(detail.jobs().get(0).status()).isEqualTo("PUBLISHED");
    }

    @Test
    void myFair_noParticipation_returnsNullParticipationAndEmptyJobs() {
        when(fairRepository.findById(FAIR_ID)).thenReturn(Optional.of(fair(FairStatus.PUBLISHED)));
        when(companyClient.fetchMine(AUTH)).thenReturn(Optional.of(company("APPROVED")));
        when(companyRepository.findByFairAndCompany(FAIR_ID, COMPANY_ID)).thenReturn(Optional.empty());
        when(fairJobRepository.listByFairAndCompany(FAIR_ID, COMPANY_ID)).thenReturn(List.of());
        when(companyRepository.countsByFair(FAIR_ID)).thenReturn(new FairCompanyRepository.CompanyCounts(0L, 0L));

        MyFairDetailResponse detail = service.myFair(AUTH, FAIR_ID);

        assertThat(detail.fair().status()).isEqualTo("PUBLISHED");
        assertThat(detail.fair().companyCount()).isZero();
        assertThat(detail.participation()).isNull();
        assertThat(detail.jobs()).isEmpty();
    }

    @Test
    void myFair_fairNotFound_throws42001() {
        when(fairRepository.findById(FAIR_ID)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.myFair(AUTH, FAIR_ID))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(42001));
        verifyNoInteractions(companyClient);
    }

    private void stubApprovedParticipationOnPublishedFair() {
        when(fairRepository.findById(FAIR_ID)).thenReturn(Optional.of(fair(FairStatus.PUBLISHED)));
        when(companyClient.fetchMine(AUTH)).thenReturn(Optional.of(company("APPROVED")));
        when(companyRepository.findByFairAndCompany(FAIR_ID, COMPANY_ID))
                .thenReturn(Optional.of(participation(ParticipationStatus.APPROVED, HR_UID)));
    }

    @Test
    void errorCodes_registeredAsContract() {
        assertThat(FairErrorCode.FAIR_NOT_FOUND.code()).isEqualTo(42001);
        assertThat(FairErrorCode.FAIR_STATE_INVALID.code()).isEqualTo(42002);
        assertThat(FairErrorCode.FAIR_PARTICIPATION_REQUIRED.code()).isEqualTo(42003);
        assertThat(FairErrorCode.FAIR_PARTICIPATION_EXISTS.code()).isEqualTo(42004);
        assertThat(FairErrorCode.FAIR_PARTICIPATION_STATE_INVALID.code()).isEqualTo(42005);
        assertThat(FairErrorCode.FAIR_JOB_INVALID.code()).isEqualTo(42006);
        assertThat(FairErrorCode.FAIR_JOB_NOT_PUBLISHED.code()).isEqualTo(42007);
        assertThat(FairErrorCode.COMPANY_REQUIRED.code()).isEqualTo(40012);
    }
}
