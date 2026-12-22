package com.zhipinyuntu.talent.controller.development;

import com.zhipinyuntu.common.auth.InternalApi;
import com.zhipinyuntu.common.result.Result;
import com.zhipinyuntu.talent.development.DevPlanService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/**
 * Hub 中枢调用的发展建议内部接口（X-Internal-Token 鉴权，不经网关）。
 */
@RestController
@RequestMapping("/api/talent/internal/dev-plans")
@InternalApi
public class DevInternalController {

    private final DevPlanService planService;

    public DevInternalController(DevPlanService planService) {
        this.planService = planService;
    }

    @GetMapping("/{id}/ai-input")
    public Result<Map<String, Object>> aiInput(@PathVariable long id) {
        return Result.ok(planService.getAiInput(id));
    }

    @PostMapping("/{id}/ai-result")
    public Result<Map<String, Object>> aiResult(@PathVariable long id,
                                               @RequestBody(required = false) Map<String, Object> body) {
        return Result.ok(planService.applyAiResult(id, body));
    }
}
