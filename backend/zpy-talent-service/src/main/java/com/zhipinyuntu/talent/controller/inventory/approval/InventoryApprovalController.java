package com.zhipinyuntu.talent.controller.inventory.approval;

import com.zhipinyuntu.common.result.Result;
import com.zhipinyuntu.talent.inventory.approval.InventoryApprovalFlowService;
import com.zhipinyuntu.talent.inventory.approval.InventoryCalibrationService;
import com.zhipinyuntu.talent.inventory.approval.InventoryInsightService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

/**
 * 盘点校准、审批与 AI 洞察对外接口（/api/talent/inventory/batches/{batchId}/...）。
 */
@RestController
@RequestMapping("/api/talent/inventory/batches/{batchId}")
public class InventoryApprovalController {

    private final InventoryCalibrationService calibrationService;
    private final InventoryApprovalFlowService flowService;
    private final InventoryInsightService insightService;

    public InventoryApprovalController(InventoryCalibrationService calibrationService,
                                       InventoryApprovalFlowService flowService,
                                       InventoryInsightService insightService) {
        this.calibrationService = calibrationService;
        this.flowService = flowService;
        this.insightService = insightService;
    }

    @GetMapping("/calibrations")
    public Result<List<Map<String, Object>>> listCalibrations(@PathVariable("batchId") long batchId) {
        return Result.ok(calibrationService.listCalibrations(batchId));
    }

    @PutMapping("/calibrations/{employeeNo}")
    public Result<Map<String, Object>> saveCalibration(@PathVariable("batchId") long batchId,
                                                       @PathVariable("employeeNo") String employeeNo,
                                                       @RequestBody(required = false) Map<String, Object> body) {
        return Result.ok(calibrationService.saveCalibration(batchId, employeeNo, body));
    }

    @PostMapping("/submit")
    public Result<Map<String, Object>> submit(@PathVariable("batchId") long batchId,
                                              @RequestBody(required = false) Map<String, Object> body) {
        return Result.ok(flowService.submit(batchId, body));
    }

    @PostMapping("/withdraw")
    public Result<Map<String, Object>> withdraw(@PathVariable("batchId") long batchId,
                                                @RequestBody(required = false) Map<String, Object> body) {
        return Result.ok(flowService.withdraw(batchId, body));
    }

    @PostMapping("/approve")
    public Result<Map<String, Object>> approve(@PathVariable("batchId") long batchId,
                                               @RequestBody(required = false) Map<String, Object> body) {
        return Result.ok(flowService.approve(batchId, body));
    }

    @PostMapping("/reject")
    public Result<Map<String, Object>> reject(@PathVariable("batchId") long batchId,
                                              @RequestBody(required = false) Map<String, Object> body) {
        return Result.ok(flowService.reject(batchId, body));
    }

    @GetMapping("/approvals")
    public Result<List<Map<String, Object>>> listApprovals(@PathVariable("batchId") long batchId) {
        return Result.ok(flowService.listApprovals(batchId));
    }

    @PostMapping("/insights")
    public Result<Map<String, Object>> generateInsights(@PathVariable("batchId") long batchId,
                                                        @RequestBody(required = false) Map<String, Object> body) {
        return Result.ok(insightService.generate(batchId, body));
    }

    @GetMapping("/insights")
    public Result<Map<String, Object>> getInsights(@PathVariable("batchId") long batchId) {
        return Result.ok(insightService.getInsights(batchId));
    }
}
