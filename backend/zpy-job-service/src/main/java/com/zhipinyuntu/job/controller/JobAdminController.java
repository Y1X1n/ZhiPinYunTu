package com.zhipinyuntu.job.controller;

import com.zhipinyuntu.common.result.PageResult;
import com.zhipinyuntu.common.result.Result;
import com.zhipinyuntu.job.dto.JobDetailResponse;
import com.zhipinyuntu.job.dto.OfflineRequest;
import com.zhipinyuntu.job.dto.RejectRequest;
import com.zhipinyuntu.job.dto.ReviewQueueItem;
import com.zhipinyuntu.job.service.JobAuditService;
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
 * <p>全部要求 role=ADMIN（不符合 20003）。</p>
 *
 * @author zhipinyuntu
 */
@RestController
@RequestMapping("/api/job/admin")
public class JobAdminController {

    private final JobAuditService jobAuditService;

    public JobAdminController(JobAuditService jobAuditService) {
        this.jobAuditService = jobAuditService;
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
        Roles.requireAdmin();
        return Result.ok(jobAuditService.listReviews(status, page, pageSize, keyword));
    }

    /**
     * 管理端职位详情（ADM-CRC-02）：完整职位 + 最新 review。
     */
    @GetMapping("/jobs/{id}")
    public Result<JobDetailResponse> getJob(@PathVariable("id") long id) {
        Roles.requireAdmin();
        return Result.ok(jobAuditService.getAdminJob(id));
    }

    /**
     * 审核通过（ADM-CRC-03）：仅 REVIEWING（否则 40011）→ PUBLISHED；写 ES、清缓存、通知 HR。
     */
    @PostMapping("/reviews/{jobId}/approve")
    public Result<JobDetailResponse> approve(@PathVariable("jobId") long jobId) {
        long adminUid = Roles.requireAdmin();
        return Result.ok(jobAuditService.approve(adminUid, jobId));
    }

    /**
     * 审核驳回（ADM-CRC-03）：body {@code {reason}} 必填；仅 REVIEWING（否则 40011）→ REJECTED；通知 HR。
     */
    @PostMapping("/reviews/{jobId}/reject")
    public Result<JobDetailResponse> reject(@PathVariable("jobId") long jobId,
                                            @Valid @RequestBody RejectRequest request) {
        long adminUid = Roles.requireAdmin();
        return Result.ok(jobAuditService.reject(adminUid, jobId, request.reason()));
    }

    /**
     * 平台违规下架（ADM-CRC-03）：body {@code {reason?}} 选填；PUBLISHED / PAUSED → OFFLINE；
     * 从 ES 移除、清缓存、通知 HR。
     */
    @PostMapping("/jobs/{jobId}/offline")
    public Result<JobDetailResponse> offline(@PathVariable("jobId") long jobId,
                                             @RequestBody(required = false) OfflineRequest request) {
        long adminUid = Roles.requireAdmin();
        return Result.ok(jobAuditService.offline(adminUid, jobId, request == null ? null : request.reason()));
    }
}
