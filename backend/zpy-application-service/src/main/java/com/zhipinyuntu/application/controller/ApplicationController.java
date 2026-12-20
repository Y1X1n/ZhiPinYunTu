package com.zhipinyuntu.application.controller;

import com.zhipinyuntu.application.dto.ApplicationHrDetail;
import com.zhipinyuntu.application.dto.ApplicationHrListItem;
import com.zhipinyuntu.application.dto.ApplicationSeekerListItem;
import com.zhipinyuntu.application.dto.ApplyRequest;
import com.zhipinyuntu.application.dto.RejectRequest;
import com.zhipinyuntu.application.service.ApplicationService;
import com.zhipinyuntu.common.auth.AuthUser;
import com.zhipinyuntu.common.auth.UserContext;
import com.zhipinyuntu.common.result.PageResult;
import com.zhipinyuntu.common.result.Result;
import jakarta.validation.Valid;
import org.springframework.http.HttpHeaders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 投递接口（M1_CONTRACTS §6 {@code /api/application}）。
 *
 * <ul>
 *   <li>POST {@code /applications}：SEEKER 投递；</li>
 *   <li>GET {@code /applications/mine}：SEEKER 本人投递（不含评分）；</li>
 *   <li>GET {@code /applications/{id}}：SEEKER 本人（不含评分）/ HR 本企业（含评分与理由）；</li>
 *   <li>GET {@code /applications}：HR 本企业候选人列表；</li>
 *   <li>POST {@code /applications/{id}/reject}：HR 标记不合适。</li>
 * </ul>
 *
 * <p>HR 归属校验需要转发 HR 的 {@code Authorization} 头调用 company-service。</p>
 *
 * @author zhipinyuntu
 */
@RestController
@RequestMapping("/api/application")
public class ApplicationController {

    private final ApplicationService applicationService;

    public ApplicationController(ApplicationService applicationService) {
        this.applicationService = applicationService;
    }

    /**
     * 投递简历（SEEKER，JS-JOB-04）：body {@code {jobId*, resumeId*}}。
     */
    @PostMapping("/applications")
    public Result<ApplicationHrDetail> apply(
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @Valid @RequestBody ApplyRequest request) {
        long seekerUid = Roles.requireSeeker();
        return Result.ok(applicationService.create(seekerUid, authorization, request));
    }

    /**
     * 本人投递分页列表（SEEKER；不返回 matchScore 等评分字段，D8）。
     */
    @GetMapping("/applications/mine")
    public Result<PageResult<ApplicationSeekerListItem>> listMine(
            @RequestParam(value = "page", defaultValue = "1") int page,
            @RequestParam(value = "pageSize", defaultValue = "10") int pageSize) {
        long seekerUid = Roles.requireSeeker();
        return Result.ok(applicationService.listMine(seekerUid, page, pageSize));
    }

    /**
     * 投递详情（SEEKER 本人 / HR 本企业）：不存在 40030；越权 20003。
     */
    @GetMapping("/applications/{id}")
    public Result<Object> detail(
            @PathVariable("id") long id,
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization) {
        AuthUser user = UserContext.require();
        return Result.ok(applicationService.getDetail(user.uid(), user.role(), authorization, id));
    }

    /**
     * 本企业投递候选人分页列表（HR）：支持 {@code jobId / status} 过滤，默认按匹配分降序（NULL 最后）。
     */
    @GetMapping("/applications")
    public Result<PageResult<ApplicationHrListItem>> listForHr(
            @RequestParam(value = "jobId", required = false) Long jobId,
            @RequestParam(value = "status", required = false) String status,
            @RequestParam(value = "page", defaultValue = "1") int page,
            @RequestParam(value = "pageSize", defaultValue = "20") int pageSize,
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization) {
        long hrUid = Roles.requireHr();
        return Result.ok(applicationService.listForHr(hrUid, authorization, jobId, status, page, pageSize));
    }

    /**
     * 标记不合适（HR 本企业）：允许状态 TO_REVIEW / CHATTING / INTERVIEW_DONE，否则 40003；通知求职者。
     */
    @PostMapping("/applications/{id}/reject")
    public Result<ApplicationHrDetail> reject(
            @PathVariable("id") long id,
            @RequestBody(required = false) RejectRequest request,
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization) {
        long hrUid = Roles.requireHr();
        return Result.ok(applicationService.reject(hrUid, authorization, id, request));
    }
}
