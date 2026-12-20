package com.zhipinyuntu.job.service;

import com.zhipinyuntu.common.error.BizException;
import com.zhipinyuntu.common.error.CommonErrorCode;
import com.zhipinyuntu.common.result.PageResult;
import com.zhipinyuntu.job.domain.Job;
import com.zhipinyuntu.job.domain.Report;
import com.zhipinyuntu.job.domain.ReportStatus;
import com.zhipinyuntu.job.dto.ReportCreatedResponse;
import com.zhipinyuntu.job.dto.ReportView;
import com.zhipinyuntu.job.error.JobErrorCode;
import com.zhipinyuntu.job.repository.JobRepository;
import com.zhipinyuntu.job.repository.ReportRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Locale;

/**
 * 职位举报与处置业务（M3_CONTRACTS §3）。
 *
 * <ul>
 *   <li>提交举报：任意登录角色可对已存在职位提交（reason 去空白 1–100 字、detail ≤ 1000 字，否则 10002；
 *       职位不存在 40010）；同一用户对同一职位已有 PENDING 举报时幂等返回已有记录；</li>
 *   <li>管理端列表：status 为空/缺省返回全部，否则按 PENDING / RESOLVED / DISMISSED 过滤，created_at 倒序；</li>
 *   <li>管理端处置：不存在 40060；非 PENDING 40061；RESOLVE → RESOLVED（offlineJob=true 且职位为
 *       PUBLISHED/PAUSED 时复用 {@link JobAuditService#offline} 下架：置 OFFLINE、ES 移除、通知 HR；
 *       其他状态仅标记已处理）；DISMISS → DISMISSED；均回填 handled_*。</li>
 * </ul>
 *
 * @author zhipinyuntu
 */
@Service
public class JobReportService {

    /** 处置动作：举报成立（已处理）。 */
    public static final String ACTION_RESOLVE = "RESOLVE";
    /** 处置动作：忽略举报。 */
    public static final String ACTION_DISMISS = "DISMISS";

    /** 举报原因最大长度（去空白后）。 */
    static final int MAX_REASON_LENGTH = 100;
    /** 补充说明最大长度（去空白后）。 */
    static final int MAX_DETAIL_LENGTH = 1000;

    private final ReportRepository reportRepository;
    private final JobRepository jobRepository;
    private final JobAuditService jobAuditService;

    public JobReportService(ReportRepository reportRepository, JobRepository jobRepository,
                            JobAuditService jobAuditService) {
        this.reportRepository = reportRepository;
        this.jobRepository = jobRepository;
        this.jobAuditService = jobAuditService;
    }

    /**
     * 提交职位举报：校验 reason / detail 长度（10002）；职位不存在 40010；
     * 同一用户对同一职位已有 PENDING 举报则幂等返回已有记录；否则写入（job_title 取当前职位名称快照）。
     */
    @Transactional
    public ReportCreatedResponse report(long uid, long jobId, String reason, String detail) {
        String trimmedReason = reason == null ? "" : reason.trim();
        if (trimmedReason.isEmpty() || trimmedReason.length() > MAX_REASON_LENGTH) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "举报原因需为 1-100 个字符");
        }
        String trimmedDetail = trimToNull(detail);
        if (trimmedDetail != null && trimmedDetail.length() > MAX_DETAIL_LENGTH) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "补充说明不能超过 1000 个字符");
        }
        Job job = jobRepository.findById(jobId)
                .orElseThrow(() -> new BizException(JobErrorCode.JOB_NOT_FOUND));
        var existing = reportRepository.findPendingByReporter(jobId, uid);
        if (existing.isPresent()) {
            Report report = existing.get();
            return new ReportCreatedResponse(report.id(), report.jobId(), report.status());
        }
        long id = reportRepository.insert(jobId, job.title(), uid, trimmedReason, trimmedDetail);
        return new ReportCreatedResponse(id, jobId, ReportStatus.PENDING.name());
    }

    /**
     * 管理端举报分页列表：status 为空/缺省返回全部，否则按 PENDING / RESOLVED / DISMISSED 过滤（非法值 10002）；
     * created_at 倒序。
     */
    @Transactional(readOnly = true)
    public PageResult<ReportView> listReports(String statusParam, int pageParam, int pageSizeParam) {
        String status = (statusParam == null || statusParam.isBlank()) ? null : ReportStatus.parse(statusParam).name();
        int page = PageResult.clampPage(pageParam);
        int pageSize = PageResult.clampPageSize(pageSizeParam, 10);
        long total = reportRepository.count(status);
        List<ReportView> items = total == 0
                ? List.of()
                : reportRepository.list(status, pageSize, (long) (page - 1) * pageSize)
                        .stream().map(ReportView::from).toList();
        return PageResult.of(total, page, pageSize, items);
    }

    /**
     * 管理端处置举报：不存在 40060；非 PENDING 40061；action 非法 10002。
     * RESOLVE → RESOLVED（offlineJob=true 且职位当前 PUBLISHED/PAUSED 时同步执行下架逻辑，其他状态仅标记已处理）；
     * DISMISS → DISMISSED；均回填 handled_by / handled_at / handle_note 并返回更新后的举报。
     */
    @Transactional
    public ReportView handle(long adminUid, long reportId, String action, Boolean offlineJob, String note) {
        String normalizedAction = normalizeAction(action);
        String trimmedNote = trimToNull(note);
        Report report = reportRepository.findByIdForUpdate(reportId)
                .orElseThrow(() -> new BizException(JobErrorCode.REPORT_NOT_FOUND));
        if (!ReportStatus.PENDING.name().equals(report.status())) {
            throw new BizException(JobErrorCode.REPORT_STATE_INVALID);
        }
        boolean resolve = ACTION_RESOLVE.equals(normalizedAction);
        String targetStatus = resolve ? ReportStatus.RESOLVED.name() : ReportStatus.DISMISSED.name();
        reportRepository.updateHandled(reportId, targetStatus, adminUid, trimmedNote);
        Report updated = reportRepository.findById(reportId)
                .orElseThrow(() -> new BizException(JobErrorCode.REPORT_NOT_FOUND));
        if (resolve && Boolean.TRUE.equals(offlineJob)) {
            // 复用现有下架逻辑（置 OFFLINE、ES 移除、清缓存、通知 HR）；职位不存在或非 PUBLISHED/PAUSED 时仅标记已处理
            jobRepository.findById(report.jobId())
                    .filter(job -> job.status().canOffline())
                    .ifPresent(job -> jobAuditService.offline(adminUid, job.id(), trimmedNote));
        }
        return ReportView.from(updated);
    }

    // ------------------------------------------------------------------ 内部工具

    private static String normalizeAction(String action) {
        String normalized = action == null ? "" : action.trim().toUpperCase(Locale.ROOT);
        if (!ACTION_RESOLVE.equals(normalized) && !ACTION_DISMISS.equals(normalized)) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "处置动作不合法，仅支持 RESOLVE / DISMISS");
        }
        return normalized;
    }

    private static String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }
}
