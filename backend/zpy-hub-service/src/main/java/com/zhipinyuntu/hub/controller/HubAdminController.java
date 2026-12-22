package com.zhipinyuntu.hub.controller;

import com.zhipinyuntu.common.result.PageResult;
import com.zhipinyuntu.common.result.Result;
import com.zhipinyuntu.hub.dto.HubTaskItem;
import com.zhipinyuntu.hub.service.AiQuotaGate;
import com.zhipinyuntu.hub.service.HubTaskAdminService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/**
 * 中枢管理端接口（HUB-05，M4_CONTRACTS §3.3 {@code /api/hub/admin}）。
 *
 * <p>全部要求 role=ADMIN 且具备权限点 {@code log:view}（不符合或缺少权限点 20003）；无 Token 由 {@code AuthInterceptor} 返回 401（20001）；
 * 本控制器不标 {@code @PublicApi}，受 {@code /api/**} 拦截器保护。</p>
 *
 * @author zhipinyuntu
 */
@RestController
@RequestMapping("/api/hub/admin")
public class HubAdminController {

    private final HubTaskAdminService hubTaskAdminService;
    private final AiQuotaGate aiQuotaGate;

    public HubAdminController(HubTaskAdminService hubTaskAdminService, AiQuotaGate aiQuotaGate) {
        this.hubTaskAdminService = hubTaskAdminService;
        this.aiQuotaGate = aiQuotaGate;
    }

    /**
     * 中枢任务观测分页列表（created_at DESC；HUB-05）：
     * status（PENDING/RUNNING/DONE/FAILED，空=全部，非法 10002）、
     * taskType（MATCH_EVALUATE / INTERVIEW_QUESTIONS / INTERVIEW_EVALUATE / TALENT_COACH_EVALUATE /
     * TALENT_INVENTORY_INSIGHT / TALENT_DEV_PLAN，空=全部，非法 10002）、
     * keyword 对 biz_id ILIKE；page 默认 1，pageSize 默认 10 最大 100。
     */
    @GetMapping("/tasks")
    public Result<PageResult<HubTaskItem>> listTasks(
            @RequestParam(value = "status", required = false) String status,
            @RequestParam(value = "taskType", required = false) String taskType,
            @RequestParam(value = "keyword", required = false) String keyword,
            @RequestParam(value = "page", required = false, defaultValue = "1") int page,
            @RequestParam(value = "pageSize", required = false, defaultValue = "10") int pageSize) {
        Roles.requireAdmin("log:view");
        return Result.ok(hubTaskAdminService.listTasks(status, taskType, keyword, page, pageSize));
    }

    /**
     * AI 并发配额快照（M8_CONTRACTS §8 / HUB-06）：{@code {maxTotal, maxBatch, activeTotal, activeBatch,
     * waitingHigh, waitingLow}}；要求 ADMIN 且具备权限点 {@code log:view}。
     */
    @GetMapping("/quota")
    public Result<Map<String, Object>> quota() {
        Roles.requireAdmin("log:view");
        return Result.ok(aiQuotaGate.snapshot());
    }
}
