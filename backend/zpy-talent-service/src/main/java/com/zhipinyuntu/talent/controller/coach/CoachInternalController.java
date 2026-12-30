package com.zhipinyuntu.talent.controller.coach;

import com.fasterxml.jackson.databind.JsonNode;
import com.zhipinyuntu.common.auth.InternalApi;
import com.zhipinyuntu.common.result.Result;
import com.zhipinyuntu.talent.coach.service.CoachInternalService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/**
 * COACH 内部接口（Hub 调用，@InternalApi + X-Internal-Token，不走用户 JWT）。
 */
@InternalApi
@RestController
@RequestMapping("/api/talent/internal/coach-sessions")
public class CoachInternalController {

    private final CoachInternalService internalService;

    public CoachInternalController(CoachInternalService internalService) {
        this.internalService = internalService;
    }

    @GetMapping("/{id}/eval-input")
    public Result<Map<String, Object>> evalInput(@PathVariable("id") long id,
            @RequestHeader("X-Coach-Report-Task") String taskToken,
            @RequestParam(name = "checkOnly", defaultValue = "false") boolean checkOnly) {
        if (checkOnly) {
            return Result.ok(Map.of("applied", internalService.isCurrentReportTask(id, taskToken)));
        }
        return Result.ok(internalService.buildEvalInput(id, taskToken));
    }

    @PostMapping("/{id}/report-result")
    public Result<Map<String, Object>> reportResult(@PathVariable("id") long id,
                                                    @RequestBody(required = false) JsonNode body) {
        return Result.ok(internalService.applyReportResult(id, body));
    }
}
