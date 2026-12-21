package com.zhipinyuntu.job.controller;

import com.zhipinyuntu.common.result.PageResult;
import com.zhipinyuntu.common.result.Result;
import com.zhipinyuntu.job.dto.JobDetailResponse;
import com.zhipinyuntu.job.dto.OfflineRequest;
import com.zhipinyuntu.job.dto.RejectRequest;
import com.zhipinyuntu.job.dto.ReviewQueueItem;
import com.zhipinyuntu.job.service.JobAuditService;
import com.zhipinyuntu.job.service.JobExpireService;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 管理端职位内容风控审核接口（ADM-CRC-01 ~ ADM-CRC-03，M1_CONTRACTS §4 `/api/job/admin`）。
 *
 * <p>全部要求 role=ADMIN 且具备权限点 {@code review:content}（M7_CONTRACTS §0.1 / §3.2；不符合 20003）。</p>
 *
 * @author zhipinyuntu
 */
@RestController
@RequestMapping("/api/job/admin")
public class JobAdminController {

    private final JobAuditService jobAuditService;
    private final JobExpireService jobExpireService;

    public JobAdminController(JobAuditService jobAuditService, JobExpireService jobExpireService) {
        this.jobAuditService = jobAuditService;
        this.jobExpireService = jobExpireService;
    }

    /**
     * 审核队列（ADM-CRC-01）：默认 status=REVIEWING、page=1、pageSize=10；keyword 按 title / companyName 模糊；
     * 联查最新审核记录返回 riskLevel / hitItems。
     */
    @GetMapping("/reviews")
    public Result<PageResult<ReviewQueueItem>> listReviews(
            @RequestParam(value = "status", required = false, defaultValue = "REVIEWING") String status,
            @RequestParam(value = "page", required = false, defaultValue = "1") int page,
            @RequestParam(value = "pageSize", required = false, defaultValue = "10") int pageSize,
            @RequestParam(value = "keyword", required = false) String keyword) {
        Roles.requireAdmin("review:content");
        return Result.ok(jobAuditService.listReviews(status, page, pageSize, keyword));
    }

    /**
     * 管理端职位详情（ADM-CRC-02）：完整职位 + 最新 review。
     */
    @GetMapping("/jobs/{id}")
    public Result<JobDetailResponse> getJob(@PathVariable("id") long id) {
        Roles.requireAdmin("review:content");
        return Result.ok(jobAuditService.getAdminJob(id));
    }

    /**
     * 审核通过（ADM-CRC-03）：仅 REVIEWING（否则 40011）→ PUBLISHED；写 ES、清缓存、通知 HR。
     */
    @PostMapping("/reviews/{jobId}/approve")
    public Result<JobDetailResponse> approve(@PathVariable("jobId") long jobId) {
        long adminUid = Roles.requireAdmin("review:content");
        return Result.ok(jobAuditService.approve(adminUid, jobId));
    }

    /**
     * 审核驳回（ADM-CRC-03）：body {@code {reason}} 必填；仅 REVIEWING（否则 40011）→ REJECTED；通知 HR。
     */
    @PostMapping("/reviews/{jobId}/reject")
    public Result<JobDetailResponse> reject(@PathVariable("jobId") long jobId,
                                            @Valid @RequestBody RejectRequest request) {
        long adminUid = Roles.requireAdmin("review:content");
        return Result.ok(jobAuditService.reject(adminUid, jobId, request.reason()));
    }

    /**
     * 平台违规下架（ADM-CRC-03）：body {@code {reason?}} 选填；PUBLISHED / PAUSED → OFFLINE；
     * 从 ES 移除、清缓存、通知 HR。
     */
    @PostMapping("/jobs/{jobId}/offline")
    public Result<JobDetailResponse> offline(@PathVariable("jobId") long jobId,
                                             @RequestBody(required = false) OfflineRequest request) {
        long adminUid = Roles.requireAdmin("review:content");
        return Result.ok(jobAuditService.offline(adminUid, jobId, request == null ? null : request.reason()));
    }

    /**
     * 手动触发职位过期扫描（M6_CONTRACTS §2）：执行与定时任务相同的过期逻辑（PUBLISHED 且 deadline 早于今天
     * → EXPIRED、移出 ES、删 Redis 详情缓存），返回 {@code {expired, jobIds}}。
     */
    @PostMapping("/jobs/expire-scan")
    public Result<JobExpireService.ExpireResult> expireScan() {
        Roles.requireAdmin("review:content");
        return Result.ok(jobExpireService.expireJobs());
    }

    /**
     * 向量回填重建（M8_CONTRACTS §5.3）：对全部 PUBLISHED 职位逐个写入向量，
     * 返回 {@code {total, embedded, failed}}。
     */
    @PostMapping("/vectors/reindex")
    public Result<JobAuditService.ReindexResult> reindexVectors() {
        Roles.requireAdmin("review:content");
        return Result.ok(jobAuditService.reindexVectors());
    }
}
