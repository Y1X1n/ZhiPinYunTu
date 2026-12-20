package com.zhipinyuntu.fair.controller;

import com.zhipinyuntu.common.result.PageResult;
import com.zhipinyuntu.common.result.Result;
import com.zhipinyuntu.fair.dto.LinkJobRequest;
import com.zhipinyuntu.fair.dto.LinkJobResponse;
import com.zhipinyuntu.fair.dto.MyFairDetailResponse;
import com.zhipinyuntu.fair.dto.MyFairItem;
import com.zhipinyuntu.fair.dto.ParticipationResponse;
import com.zhipinyuntu.fair.service.FairService;
import jakarta.validation.Valid;
import org.springframework.http.HttpHeaders;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 招聘会 HR 接口（M3_CONTRACTS §1 `/api/fair` HR 部分）。
 *
 * <p>全部要求 role=HR（不符合 20003）；本企业归属通过 company-service {@code GET /api/company/companies/mine}
 * 转发调用者 {@code Authorization} 解析；职位归属通过 job-service 内部快照校验（{@code hrUserId==uid && companyId==本企业}）。</p>
 *
 * @author zhipinyuntu
 */
@RestController
@RequestMapping("/api/fair")
public class FairHrController {

    private final FairService fairService;

    public FairHrController(FairService fairService) {
        this.fairService = fairService;
    }

    /**
     * 报名参展：招聘会须 PUBLISHED（否则 42001/42002）；企业须存在且 APPROVED（无公司 40012，未认证 30001）；
     * 已报名 42004；成功新建 PENDING 记录并返回 {@code {id, fairId, companyId, companyName, status, rejectReason, createdAt}}。
     */
    @PostMapping("/fairs/{id}/apply")
    public Result<ParticipationResponse> apply(
            @PathVariable("id") long id,
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization) {
        long uid = Roles.requireHr();
        return Result.ok(fairService.apply(uid, authorization, id));
    }

    /**
     * 本企业全部招聘会报名记录 + 招聘会概要（PageResult）：{@code {fairId, title, type, startAt, endAt,
     * location, onlineUrl, fairStatus, participationStatus, rejectReason}}。
     */
    @GetMapping("/my-fairs")
    public Result<PageResult<MyFairItem>> myFairs(
            @RequestParam(value = "page", required = false, defaultValue = "1") int page,
            @RequestParam(value = "pageSize", required = false, defaultValue = "10") int pageSize,
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization) {
        Roles.requireHr();
        return Result.ok(fairService.myFairs(authorization, page, pageSize));
    }

    /**
     * HR 视角招聘会详情：{@code {fair:{...同公开字段, status}, participation:{status, rejectReason}|null,
     * jobs:[{jobId, title, status}]}}。
     */
    @GetMapping("/fairs/{fairId}/my-fair")
    public Result<MyFairDetailResponse> myFair(
            @PathVariable("fairId") long fairId,
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization) {
        Roles.requireHr();
        return Result.ok(fairService.myFair(authorization, fairId));
    }

    /**
     * 关联职位：body {@code {jobId*}}；需本企业报名 APPROVED（无记录 42003，非 APPROVED 42005）；
     * 招聘会须 PUBLISHED（42002）；职位校验 42006 / 42007；已关联幂等返回 {@code {fairId, jobId}}。
     */
    @PostMapping("/fairs/{fairId}/jobs")
    public Result<LinkJobResponse> linkJob(
            @PathVariable("fairId") long fairId,
            @Valid @RequestBody LinkJobRequest request,
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization) {
        long uid = Roles.requireHr();
        return Result.ok(fairService.linkJob(uid, authorization, fairId, request.jobId()));
    }

    /**
     * 解除本企业职位关联（没有则幂等成功）；返回 {@code {fairId, jobId}}。
     */
    @DeleteMapping("/fairs/{fairId}/jobs/{jobId}")
    public Result<LinkJobResponse> unlinkJob(
            @PathVariable("fairId") long fairId,
            @PathVariable("jobId") long jobId,
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization) {
        Roles.requireHr();
        return Result.ok(fairService.unlinkJob(authorization, fairId, jobId));
    }
}
