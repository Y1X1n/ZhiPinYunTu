package com.zhipinyuntu.job.controller;

import com.zhipinyuntu.common.auth.UserContext;
import com.zhipinyuntu.common.result.PageResult;
import com.zhipinyuntu.common.result.Result;
import com.zhipinyuntu.job.dto.CreateReportRequest;
import com.zhipinyuntu.job.dto.HandleReportRequest;
import com.zhipinyuntu.job.dto.ReportCreatedResponse;
import com.zhipinyuntu.job.dto.ReportView;
import com.zhipinyuntu.job.service.JobReportService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 职位举报与处置接口（M3_CONTRACTS §3）。
 *
 * <ul>
 *   <li>{@code POST /api/job/jobs/{id}/report}：登录任意角色（未登录由 AuthInterceptor 返回 401 / 20001）；</li>
 *   <li>{@code GET /api/job/admin/reports} 与 {@code POST /api/job/admin/reports/{id}/handle}：role=ADMIN 且具备权限点
 *       {@code report:handle}（M7_CONTRACTS §0.1 / §3.2；否则 20003）。</li>
 * </ul>
 *
 * @author zhipinyuntu
 */
@RestController
@RequestMapping("/api/job")
public class JobReportController {

    private final JobReportService jobReportService;

    public JobReportController(JobReportService jobReportService) {
        this.jobReportService = jobReportService;
    }

    /**
     * 提交职位举报（登录任意角色）：body {@code {reason*, detail?}}；返回 {@code {id, jobId, status}}；
     * 同一用户对同一职位已有 PENDING 举报时幂等返回已有记录。
     */
    @PostMapping("/jobs/{id}/report")
    public Result<ReportCreatedResponse> report(@PathVariable("id") long id,
                                                @RequestBody CreateReportRequest request) {
        long uid = UserContext.requireUid();
        return Result.ok(jobReportService.report(uid, id, request.reason(), request.detail()));
    }

    /**
     * 管理端举报列表（ADMIN）：{@code ?status=&page=&pageSize=}；status 空/缺省返回全部，否则按
     * PENDING / RESOLVED / DISMISSED 过滤；created_at 倒序。
     */
    @GetMapping("/admin/reports")
    public Result<PageResult<ReportView>> listReports(
            @RequestParam(value = "status", required = false) String status,
            @RequestParam(value = "page", required = false, defaultValue = "1") int page,
            @RequestParam(value = "pageSize", required = false, defaultValue = "10") int pageSize) {
        Roles.requireAdmin("report:handle");
        return Result.ok(jobReportService.listReports(status, page, pageSize));
    }

    /**
     * 管理端处置举报（ADMIN）：body {@code {action:"RESOLVE"|"DISMISS", offlineJob?, note?}}；
     * 不存在 40060；非 PENDING 40061；返回更新后的举报记录。
     */
    @PostMapping("/admin/reports/{id}/handle")
    public Result<ReportView> handle(@PathVariable("id") long id,
                                     @RequestBody HandleReportRequest request) {
        long adminUid = Roles.requireAdmin("report:handle");
        return Result.ok(jobReportService.handle(adminUid, id, request.action(), request.offlineJob(),
                request.note()));
    }
}
