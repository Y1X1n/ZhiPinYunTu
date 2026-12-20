package com.zhipinyuntu.application.controller;

import com.zhipinyuntu.application.dto.MatchResultRequest;
import com.zhipinyuntu.application.dto.MatchResultResponse;
import com.zhipinyuntu.application.dto.MatchStatusRequest;
import com.zhipinyuntu.application.dto.MatchStatusResponse;
import com.zhipinyuntu.application.service.ApplicationService;
import com.zhipinyuntu.common.auth.InternalApi;
import com.zhipinyuntu.common.result.Result;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 投递服务内部接口（{@code @InternalApi}，X-Internal-Token；hub-service 调用，不经网关对外暴露）。
 *
 * @author zhipinyuntu
 */
@RestController
@RequestMapping("/api/application/internal/applications")
public class InternalApplicationController {

    private final ApplicationService applicationService;

    public InternalApplicationController(ApplicationService applicationService) {
        this.applicationService = applicationService;
    }

    /**
     * 匹配评估开始：body {@code {status:"RUNNING"}}；当前 SUBMITTED → MATCHING、match_status=RUNNING；
     * 幂等；返回 {@code {id,status,matchStatus}}。
     */
    @InternalApi
    @PostMapping("/{id}/match-status")
    public Result<MatchStatusResponse> matchStatus(@PathVariable("id") long id,
                                                   @RequestBody MatchStatusRequest request) {
        return Result.ok(applicationService.matchStatus(id, request));
    }

    /**
     * 匹配评估结果回写：成功 {@code {success:true, score, dimensions, reason}} / 失败 {@code {success:false, error}}；
     * 仅 SUBMITTED/MATCHING 推进 TO_REVIEW 并写 timeline；终态不覆盖、幂等；不存在 40030。
     */
    @InternalApi
    @PostMapping("/{id}/match-result")
    public Result<MatchResultResponse> matchResult(@PathVariable("id") long id,
                                                   @RequestBody MatchResultRequest request) {
        return Result.ok(applicationService.matchResult(id, request));
    }
}
