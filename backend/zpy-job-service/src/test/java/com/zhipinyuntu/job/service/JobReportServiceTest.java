package com.zhipinyuntu.job.service;

import com.zhipinyuntu.common.error.BizException;
import com.zhipinyuntu.common.result.PageResult;
import com.zhipinyuntu.job.domain.Job;
import com.zhipinyuntu.job.domain.JobStatus;
import com.zhipinyuntu.job.domain.Report;
import com.zhipinyuntu.job.dto.ReportCreatedResponse;
import com.zhipinyuntu.job.dto.ReportView;
import com.zhipinyuntu.job.repository.JobRepository;
import com.zhipinyuntu.job.repository.ReportRepository;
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
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * JobReportService 单测（M3_CONTRACTS §3）：举报创建参数校验 / 职位不存在 40010 / 重复举报幂等、
 * 管理端列表过滤与分页、处置状态守卫 40060 / 40061、RESOLVE + offlineJob 复用下架逻辑、
 * 非 PUBLISHED/PAUSED 仅标记已处理、DISMISS 忽略举报。
 */
@ExtendWith(MockitoExtension.class)
class JobReportServiceTest {

    private static final long ADMIN_UID = 1L;
    private static final long REPORTER_UID = 42L;
    private static final long JOB_ID = 1001L;
    private static final long REPORT_ID = 500L;

    @Mock
    private ReportRepository reportRepository;
    @Mock
    private JobRepository jobRepository;
    @Mock
    private JobAuditService jobAuditService;

    private JobReportService service;

    @BeforeEach
    void setUp() {
        service = new JobReportService(reportRepository, jobRepository, jobAuditService);
    }

    private static Job job(JobStatus status) {
        OffsetDateTime now = OffsetDateTime.of(2026, 12, 21, 10, 0, 0, 0, OffsetDateTime.now().getOffset());
        return new Job(JOB_ID, 17L, 7L, "某某科技", "Java后端开发工程师", "技术", "上海", "FULL_TIME",
                15000, 25000, false, "3-5年", "本科", 2, "负责后端开发", null, status, null, null, null,
                10, 3, 1, now, now);
    }

    private static Report report(String status, Long handledBy, String handleNote, OffsetDateTime handledAt) {
        OffsetDateTime now = OffsetDateTime.of(2026, 12, 21, 11, 0, 0, 0, OffsetDateTime.now().getOffset());
        return new Report(REPORT_ID, JOB_ID, "Java后端开发工程师", REPORTER_UID, "虚假职位", "薪资与描述不符",
                status, handledBy, handleNote, handledAt, now, now);
    }

    // ------------------------------------------------------------------ report

    @Test
    void report_success_trimsInputAndStoresTitleSnapshot() {
        when(jobRepository.findById(JOB_ID)).thenReturn(Optional.of(job(JobStatus.PUBLISHED)));
        when(reportRepository.findPendingByReporter(JOB_ID, REPORTER_UID)).thenReturn(Optional.empty());
        when(reportRepository.insert(JOB_ID, "Java后端开发工程师", REPORTER_UID, "虚假职位", "薪资与描述不符"))
                .thenReturn(REPORT_ID);

        ReportCreatedResponse result = service.report(REPORTER_UID, JOB_ID, "  虚假职位 ", "  薪资与描述不符  ");

        assertThat(result.id()).isEqualTo(REPORT_ID);
        assertThat(result.jobId()).isEqualTo(JOB_ID);
        assertThat(result.status()).isEqualTo("PENDING");
        verify(reportRepository).insert(JOB_ID, "Java后端开发工程师", REPORTER_UID, "虚假职位", "薪资与描述不符");
    }

    @Test
    void report_blankDetailStoredAsNull() {
        when(jobRepository.findById(JOB_ID)).thenReturn(Optional.of(job(JobStatus.PUBLISHED)));
        when(reportRepository.findPendingByReporter(JOB_ID, REPORTER_UID)).thenReturn(Optional.empty());
        when(reportRepository.insert(JOB_ID, "Java后端开发工程师", REPORTER_UID, "虚假职位", null))
                .thenReturn(REPORT_ID);

        ReportCreatedResponse result = service.report(REPORTER_UID, JOB_ID, "虚假职位", "   ");

        assertThat(result.status()).isEqualTo("PENDING");
        verify(reportRepository).insert(JOB_ID, "Java后端开发工程师", REPORTER_UID, "虚假职位", null);
    }

    @Test
    void report_blankOrTooLongReason_throws10002() {
        assertThatThrownBy(() -> service.report(REPORTER_UID, JOB_ID, "   ", null))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(10002));
        assertThatThrownBy(() -> service.report(REPORTER_UID, JOB_ID, null, null))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(10002));
        assertThatThrownBy(() -> service.report(REPORTER_UID, JOB_ID, "原".repeat(101), null))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(10002));
        verifyNoInteractions(jobRepository, reportRepository);
    }

    @Test
    void report_tooLongDetail_throws10002() {
        assertThatThrownBy(() -> service.report(REPORTER_UID, JOB_ID, "虚假职位", "详".repeat(1001)))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(10002));
        verifyNoInteractions(jobRepository, reportRepository);
    }

    @Test
    void report_boundaryLengthsAccepted() {
        String reason = "因".repeat(100);
        String detail = "详".repeat(1000);
        when(jobRepository.findById(JOB_ID)).thenReturn(Optional.of(job(JobStatus.PUBLISHED)));
        when(reportRepository.findPendingByReporter(JOB_ID, REPORTER_UID)).thenReturn(Optional.empty());
        when(reportRepository.insert(JOB_ID, "Java后端开发工程师", REPORTER_UID, reason, detail))
                .thenReturn(REPORT_ID);

        ReportCreatedResponse result = service.report(REPORTER_UID, JOB_ID, " " + reason + " ", " " + detail + " ");

        assertThat(result.id()).isEqualTo(REPORT_ID);
        verify(reportRepository).insert(JOB_ID, "Java后端开发工程师", REPORTER_UID, reason, detail);
    }

    @Test
    void report_jobNotFound_throws40010() {
        when(jobRepository.findById(JOB_ID)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.report(REPORTER_UID, JOB_ID, "虚假职位", null))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(40010));
        verifyNoInteractions(reportRepository);
    }

    @Test
    void report_existingPendingReturnedIdempotently() {
        Report existing = report("PENDING", null, null, null);
        when(jobRepository.findById(JOB_ID)).thenReturn(Optional.of(job(JobStatus.PUBLISHED)));
        when(reportRepository.findPendingByReporter(JOB_ID, REPORTER_UID)).thenReturn(Optional.of(existing));

        ReportCreatedResponse result = service.report(REPORTER_UID, JOB_ID, "虚假职位", "重复提交");

        assertThat(result.id()).isEqualTo(REPORT_ID);
        assertThat(result.jobId()).isEqualTo(JOB_ID);
        assertThat(result.status()).isEqualTo("PENDING");
        verify(reportRepository, never()).insert(anyLong(), anyString(), anyLong(), anyString(), any());
    }

    // ------------------------------------------------------------------ listReports

    @Test
    void listReports_blankStatus_returnsAllAndClampsPaging() {
        Report first = report("PENDING", null, null, null);
        Report second = report("RESOLVED", ADMIN_UID, "违规属实", OffsetDateTime.now());
        when(reportRepository.count(null)).thenReturn(2L);
        when(reportRepository.list(null, 100, 0L)).thenReturn(List.of(first, second));

        PageResult<ReportView> result = service.listReports("  ", 0, 500);

        assertThat(result.total()).isEqualTo(2);
        assertThat(result.page()).isEqualTo(1);
        assertThat(result.pageSize()).isEqualTo(100);
        assertThat(result.items()).hasSize(2);
        ReportView view = result.items().get(1);
        assertThat(view.id()).isEqualTo(REPORT_ID);
        assertThat(view.jobId()).isEqualTo(JOB_ID);
        assertThat(view.jobTitle()).isEqualTo("Java后端开发工程师");
        assertThat(view.reporterUserId()).isEqualTo(REPORTER_UID);
        assertThat(view.reason()).isEqualTo("虚假职位");
        assertThat(view.detail()).isEqualTo("薪资与描述不符");
        assertThat(view.status()).isEqualTo("RESOLVED");
        assertThat(view.handledBy()).isEqualTo(ADMIN_UID);
        assertThat(view.handleNote()).isEqualTo("违规属实");
        assertThat(view.createdAt()).isNotNull();
        verify(reportRepository).count(null);
        verify(reportRepository).list(null, 100, 0L);
    }

    @Test
    void listReports_statusFilterNormalizedAndPaged() {
        Report pending = report("PENDING", null, null, null);
        when(reportRepository.count("PENDING")).thenReturn(1L);
        when(reportRepository.list("PENDING", 5, 5L)).thenReturn(List.of(pending));

        PageResult<ReportView> result = service.listReports("pending", 2, 5);

        assertThat(result.total()).isEqualTo(1);
        assertThat(result.page()).isEqualTo(2);
        assertThat(result.pageSize()).isEqualTo(5);
        assertThat(result.items()).hasSize(1);
        assertThat(result.items().get(0).status()).isEqualTo("PENDING");
        verify(reportRepository).count("PENDING");
        verify(reportRepository).list("PENDING", 5, 5L);
    }

    @Test
    void listReports_emptyTotal_skipsListQuery() {
        when(reportRepository.count("DISMISSED")).thenReturn(0L);

        PageResult<ReportView> result = service.listReports("DISMISSED", 1, 10);

        assertThat(result.total()).isZero();
        assertThat(result.items()).isEmpty();
        verify(reportRepository, never()).list(anyString(), anyInt(), anyLong());
    }

    @Test
    void listReports_invalidStatus_throws10002() {
        assertThatThrownBy(() -> service.listReports("UNKNOWN", 1, 10))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(10002));
        verifyNoInteractions(reportRepository);
    }

    // ------------------------------------------------------------------ handle

    @Test
    void handle_notFound_throws40060() {
        when(reportRepository.findByIdForUpdate(REPORT_ID)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.handle(ADMIN_UID, REPORT_ID, "RESOLVE", false, "违规属实"))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(40060));
        verify(reportRepository, never()).updateHandled(anyLong(), anyString(), anyLong(), any());
        verifyNoInteractions(jobAuditService);
    }

    @Test
    void handle_alreadyHandled_throws40061() {
        when(reportRepository.findByIdForUpdate(REPORT_ID))
                .thenReturn(Optional.of(report("RESOLVED", ADMIN_UID, "违规属实", OffsetDateTime.now())));

        assertThatThrownBy(() -> service.handle(ADMIN_UID, REPORT_ID, "DISMISS", false, null))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(40061));
        verify(reportRepository, never()).updateHandled(anyLong(), anyString(), anyLong(), any());
        verifyNoInteractions(jobAuditService);
    }

    @Test
    void handle_dismissedReport_throws40061() {
        when(reportRepository.findByIdForUpdate(REPORT_ID))
                .thenReturn(Optional.of(report("DISMISSED", ADMIN_UID, null, OffsetDateTime.now())));

        assertThatThrownBy(() -> service.handle(ADMIN_UID, REPORT_ID, "RESOLVE", true, "违规属实"))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(40061));
        verifyNoInteractions(jobAuditService);
    }

    @Test
    void handle_invalidAction_throws10002() {
        assertThatThrownBy(() -> service.handle(ADMIN_UID, REPORT_ID, "APPROVE", false, null))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(10002));
        assertThatThrownBy(() -> service.handle(ADMIN_UID, REPORT_ID, null, false, null))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(10002));
        verifyNoInteractions(reportRepository, jobAuditService);
    }

    @Test
    void handle_resolveWithOfflineJob_offlinesPublishedJobAndMarksResolved() {
        OffsetDateTime handledAt = OffsetDateTime.now();
        Report pending = report("PENDING", null, null, null);
        Report resolved = report("RESOLVED", ADMIN_UID, "违规属实", handledAt);
        when(reportRepository.findByIdForUpdate(REPORT_ID)).thenReturn(Optional.of(pending));
        when(reportRepository.findById(REPORT_ID)).thenReturn(Optional.of(resolved));
        when(jobRepository.findById(JOB_ID)).thenReturn(Optional.of(job(JobStatus.PUBLISHED)));

        ReportView result = service.handle(ADMIN_UID, REPORT_ID, " resolve ", true, "  违规属实 ");

        assertThat(result.status()).isEqualTo("RESOLVED");
        assertThat(result.handledBy()).isEqualTo(ADMIN_UID);
        assertThat(result.handleNote()).isEqualTo("违规属实");
        assertThat(result.handledAt()).isEqualTo(handledAt);
        verify(reportRepository).updateHandled(REPORT_ID, "RESOLVED", ADMIN_UID, "违规属实");
        verify(jobAuditService).offline(ADMIN_UID, JOB_ID, "违规属实");
    }

    @Test
    void handle_resolveWithOfflineJob_offlinesPausedJob() {
        Report pending = report("PENDING", null, null, null);
        Report resolved = report("RESOLVED", ADMIN_UID, null, OffsetDateTime.now());
        when(reportRepository.findByIdForUpdate(REPORT_ID)).thenReturn(Optional.of(pending));
        when(reportRepository.findById(REPORT_ID)).thenReturn(Optional.of(resolved));
        when(jobRepository.findById(JOB_ID)).thenReturn(Optional.of(job(JobStatus.PAUSED)));

        ReportView result = service.handle(ADMIN_UID, REPORT_ID, "RESOLVE", true, null);

        assertThat(result.status()).isEqualTo("RESOLVED");
        assertThat(result.handleNote()).isNull();
        verify(reportRepository).updateHandled(REPORT_ID, "RESOLVED", ADMIN_UID, null);
        verify(jobAuditService).offline(ADMIN_UID, JOB_ID, null);
    }

    @Test
    void handle_resolveWithOfflineJob_alreadyOfflineJob_onlyMarksHandled() {
        Report pending = report("PENDING", null, null, null);
        Report resolved = report("RESOLVED", ADMIN_UID, "违规属实", OffsetDateTime.now());
        when(reportRepository.findByIdForUpdate(REPORT_ID)).thenReturn(Optional.of(pending));
        when(reportRepository.findById(REPORT_ID)).thenReturn(Optional.of(resolved));
        when(jobRepository.findById(JOB_ID)).thenReturn(Optional.of(job(JobStatus.OFFLINE)));

        ReportView result = service.handle(ADMIN_UID, REPORT_ID, "RESOLVE", true, "违规属实");

        assertThat(result.status()).isEqualTo("RESOLVED");
        verify(reportRepository).updateHandled(REPORT_ID, "RESOLVED", ADMIN_UID, "违规属实");
        verifyNoInteractions(jobAuditService);
    }

    @Test
    void handle_resolveWithOfflineJob_missingJob_stillMarksHandled() {
        Report pending = report("PENDING", null, null, null);
        Report resolved = report("RESOLVED", ADMIN_UID, null, OffsetDateTime.now());
        when(reportRepository.findByIdForUpdate(REPORT_ID)).thenReturn(Optional.of(pending));
        when(reportRepository.findById(REPORT_ID)).thenReturn(Optional.of(resolved));
        when(jobRepository.findById(JOB_ID)).thenReturn(Optional.empty());

        ReportView result = service.handle(ADMIN_UID, REPORT_ID, "RESOLVE", true, "违规属实");

        assertThat(result.status()).isEqualTo("RESOLVED");
        verifyNoInteractions(jobAuditService);
    }

    @Test
    void handle_resolveWithoutOfflineFlag_doesNotTouchJob() {
        Report pending = report("PENDING", null, null, null);
        Report resolved = report("RESOLVED", ADMIN_UID, "仅标记", OffsetDateTime.now());
        when(reportRepository.findByIdForUpdate(REPORT_ID)).thenReturn(Optional.of(pending));
        when(reportRepository.findById(REPORT_ID)).thenReturn(Optional.of(resolved));

        ReportView result = service.handle(ADMIN_UID, REPORT_ID, "RESOLVE", false, "仅标记");

        assertThat(result.status()).isEqualTo("RESOLVED");
        verify(reportRepository).updateHandled(REPORT_ID, "RESOLVED", ADMIN_UID, "仅标记");
        verifyNoInteractions(jobRepository, jobAuditService);
    }

    @Test
    void handle_dismiss_marksDismissedAndIgnoresOfflineFlag() {
        Report pending = report("PENDING", null, null, null);
        Report dismissed = report("DISMISSED", ADMIN_UID, null, OffsetDateTime.now());
        when(reportRepository.findByIdForUpdate(REPORT_ID)).thenReturn(Optional.of(pending));
        when(reportRepository.findById(REPORT_ID)).thenReturn(Optional.of(dismissed));

        ReportView result = service.handle(ADMIN_UID, REPORT_ID, "dismiss", true, "   ");

        assertThat(result.status()).isEqualTo("DISMISSED");
        assertThat(result.handledBy()).isEqualTo(ADMIN_UID);
        assertThat(result.handleNote()).isNull();
        verify(reportRepository).updateHandled(REPORT_ID, "DISMISSED", ADMIN_UID, null);
        verifyNoInteractions(jobRepository, jobAuditService);
    }
}
