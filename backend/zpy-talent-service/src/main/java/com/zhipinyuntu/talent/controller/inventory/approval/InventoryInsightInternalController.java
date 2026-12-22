package com.zhipinyuntu.talent.controller.inventory.approval;

import com.zhipinyuntu.common.auth.InternalApi;
import com.zhipinyuntu.common.result.Result;
import com.zhipinyuntu.talent.inventory.approval.InventoryInsightService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/**
 * Hub 拉取盘点洞察输入与回写洞察结果的内部接口（X-Internal-Token 鉴权）。
 */
@InternalApi
@RestController
@RequestMapping("/api/talent/internal/inventory-batches")
public class InventoryInsightInternalController {

    private final InventoryInsightService insightService;

    public InventoryInsightInternalController(InventoryInsightService insightService) {
        this.insightService = insightService;
    }

    @GetMapping("/{batchId}/insight-input")
    public Result<Map<String, Object>> insightInput(@PathVariable("batchId") long batchId) {
        return Result.ok(insightService.insightInput(batchId));
    }

    @PostMapping("/{batchId}/insight-result")
    public Result<Map<String, Object>> insightResult(@PathVariable("batchId") long batchId,
                                                     @RequestBody(required = false) Map<String, Object> body) {
        return Result.ok(insightService.insightResult(batchId, body));
    }
}
