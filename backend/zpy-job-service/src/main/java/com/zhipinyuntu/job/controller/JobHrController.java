package com.zhipinyuntu.job.controller;

import com.zhipinyuntu.common.result.PageResult;
import com.zhipinyuntu.common.result.Result;
import com.zhipinyuntu.job.dto.CreateJobRequest;
import com.zhipinyuntu.job.dto.GenerateResponse;
import com.zhipinyuntu.job.dto.JobDetailResponse;
import com.zhipinyuntu.job.dto.JobManageCard;
import com.zhipinyuntu.job.dto.UpdateJobRequest;
import com.zhipinyuntu.job.service.JobService;
import jakarta.validation.Valid;
import org.springframework.http.HttpHeaders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 职位 HR 接口（HR-JOB-01 ~ HR-JOB-04，M1_CONTRACTS §4 `/api/job/jobs`）。
 *
 * <p>全部要求 role=HR（不符合 20003）；按 id 的操作由服务层校验企业归属（M5_CONTRACTS §1.3：
 * 当前 HR 所属 {@code companyId} 与职位 {@code companyId} 一致，同企业成员共享，跨企业 20003；
 * 无企业写操作 40012）。</p>
 *
 * @author zhipinyuntu
 */
@RestController
@RequestMapping("/api/job/jobs")
public class JobHrController {

    private final JobService jobService;

    public JobHrController(JobService jobService) {
        this.jobService = jobService;
    }

    /**
     * 新建职位草稿（HR-JOB-01）：校验 HR 已有企业（无 → 40012），创建 DRAFT；返回完整职位。
     */
    @PostMapping
    public Result<JobDetailResponse> create(
            @Valid @RequestBody CreateJobRequest request,
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization) {
        long uid = Roles.requireHr();
        return Result.ok(jobService.create(uid, authorization, request));
    }

    /**
     * 更新职位（HR-JOB-01）：仅 DRAFT / REJECTED 可编辑（否则 40011）；可改全部字段含 description / profile；
     * 同企业成员可编辑。
     */
    @PutMapping("/{id}")
    public Result<JobDetailResponse> update(
            @PathVariable("id") long id,
            @Valid @RequestBody UpdateJobRequest request,
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization) {
        long uid = Roles.requireHr();
        return Result.ok(jobService.update(uid, authorization, id, request));
    }

    /**
     * AI 生成职位描述与岗位画像（HR-JOB-02）：调 AI-JOB-01，成功写入职位并返回 {@code {description, profile}}；
     * AI 失败 → 40013；同企业成员可用。
     */
    @PostMapping("/{id}/generate")
    public Result<GenerateResponse> generate(
            @PathVariable("id") long id,
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization) {
        long uid = Roles.requireHr();
        return Result.ok(jobService.generate(uid, authorization, id));
    }

    /**
     * 提交发布（HR-JOB-03）：DRAFT / REJECTED → REVIEWING；公司需 APPROVED（30001）；description 非空（10002）；
     * 触发 AI 内容合规检查并写入审核记录；同企业成员可提交。
     */
    @PostMapping("/{id}/submit")
    public Result<JobDetailResponse> submit(
            @PathVariable("id") long id,
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization) {
        long uid = Roles.requireHr();
        return Result.ok(jobService.submit(uid, authorization, id));
    }

    /**
     * 暂停招聘（HR-JOB-04）：PUBLISHED → PAUSED（其他状态 40011）；同步 ES / Redis；同企业成员可操作。
     */
    @PostMapping("/{id}/pause")
    public Result<JobDetailResponse> pause(
            @PathVariable("id") long id,
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization) {
        long uid = Roles.requireHr();
        return Result.ok(jobService.pause(uid, authorization, id));
    }

    /**
     * 恢复招聘（HR-JOB-04）：PAUSED → PUBLISHED（其他状态 40011）；同步 ES / Redis；同企业成员可操作。
     */
    @PostMapping("/{id}/resume")
    public Result<JobDetailResponse> resume(
            @PathVariable("id") long id,
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization) {
        long uid = Roles.requireHr();
        return Result.ok(jobService.resume(uid, authorization, id));
    }

    /**
     * HR 下线职位（HR-JOB-04）：PUBLISHED / PAUSED → OFFLINE（其他状态 40011）；同步 ES / Redis；同企业成员可操作。
     */
    @PostMapping("/{id}/offline")
    public Result<JobDetailResponse> offline(
            @PathVariable("id") long id,
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization) {
        long uid = Roles.requireHr();
        return Result.ok(jobService.offline(uid, authorization, id));
    }

    /**
     * 当前 HR 所属企业的职位分页（HR-JOB-04）：{@code ?status=&page=&pageSize=}；同企业成员共享；
     * 返回 PageResult&lt;职位卡片&gt;；无所属企业时返回空分页。
     */
    @GetMapping("/mine")
    public Result<PageResult<JobManageCard>> mine(
            @RequestParam(value = "status", required = false) String status,
            @RequestParam(value = "page", required = false, defaultValue = "1") int page,
            @RequestParam(value = "pageSize", required = false, defaultValue = "10") int pageSize,
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization) {
        long uid = Roles.requireHr();
        return Result.ok(jobService.listMine(uid, authorization, status, page, pageSize));
    }

    /**
     * 职位详情（HR-JOB-04）：含 description / profile / status / rejectReason / 最新 review；
     * 同企业成员可查看，跨企业 20003。
     */
    @GetMapping("/{id}/manage")
    public Result<JobDetailResponse> manage(
            @PathVariable("id") long id,
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization) {
        long uid = Roles.requireHr();
        return Result.ok(jobService.manage(uid, authorization, id));
    }
}
