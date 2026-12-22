package com.zhipinyuntu.talent.controller.development;

import com.zhipinyuntu.common.error.BizException;
import com.zhipinyuntu.common.result.Result;
import com.zhipinyuntu.talent.development.DevPlanService;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/**
 * 发展建议计划接口（/api/talent/dev/plans/**）。
 */
@RestController
@RequestMapping("/api/talent/dev/plans")
public class DevPlanController {

    private final DevPlanService planService;

    public DevPlanController(DevPlanService planService) {
        this.planService = planService;
    }

    @GetMapping
    public Result<?> listPlans(@RequestParam(required = false) Long employeeId,
                               @RequestParam(required = false) String status,
                               @RequestParam(defaultValue = "1") int page,
                               @RequestParam(defaultValue = "20") int pageSize) {
        return Result.ok(planService.listPlans(employeeId, status, page, pageSize));
    }

    @PostMapping
    public Result<Map<String, Object>> createPlan(
            @RequestBody(required = false) Map<String, Object> body,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey) {
        return Result.ok(planService.createPlan(body, idempotencyKey));
    }

    @GetMapping("/{id}")
    public Result<Object> getPlan(@PathVariable long id) {
        return Result.ok(planService.getPlanView(id));
    }

    @PutMapping("/{id}/draft")
    public Result<Map<String, Object>> saveDraft(@PathVariable long id,
                                                @RequestBody(required = false) Map<String, Object> body) {
        return Result.ok(planService.saveDraft(id, body));
    }

    @PostMapping("/{id}/confirm")
    public Result<Map<String, Object>> confirmPlan(@PathVariable long id,
                                                  @RequestBody(required = false) Map<String, Object> body) {
        return Result.ok(planService.confirmPlan(id, body));
    }

    @GetMapping("/{id}/revisions")
    public Result<Map<String, Object>> getRevisions(@PathVariable long id,
                                                   @RequestParam(required = false) Integer compareFrom,
                                                   @RequestParam(required = false) Integer compareTo) {
        return Result.ok(planService.getRevisions(id, compareFrom, compareTo));
    }

    @PostMapping("/{id}/revisions/{revision}/restore")
    public Result<Map<String, Object>> restoreRevision(@PathVariable long id,
                                                      @PathVariable int revision,
                                                      @RequestBody(required = false) Map<String, Object> body) {
        return Result.ok(planService.restoreRevision(id, revision, body));
    }

    @PostMapping("/{id}/communications")
    public Result<Map<String, Object>> addCommunication(@PathVariable long id,
                                                       @RequestBody(required = false) Map<String, Object> body) {
        return Result.ok(planService.addCommunication(id, body));
    }

    @GetMapping("/{id}/export")
    public ResponseEntity<?> exportPlan(@PathVariable long id) {
        try {
            byte[] bytes = planService.exportMarkdown(id);
            String filename = "development_plan_" + id + ".md";
            return ResponseEntity.ok()
                    .contentType(MediaType.parseMediaType("text/markdown;charset=UTF-8"))
                    .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"" + filename + "\"")
                    .contentLength(bytes.length)
                    .body(bytes);
        } catch (BizException ex) {
            // fetchBinary 仅在非 2xx 时读取 JSON message 作为失败原因，导出失败不返回 200 避免把错误 JSON 存成文件
            HttpStatus status = HttpStatus.BAD_REQUEST;
            if (ex.getCode() == 20003 || ex.getCode() == 46005) {
                status = HttpStatus.FORBIDDEN;
            } else if (ex.getCode() == 46001) {
                status = HttpStatus.NOT_FOUND;
            } else if (ex.getCode() == 20001) {
                status = HttpStatus.UNAUTHORIZED;
            }
            return ResponseEntity.status(status)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(Result.fail(ex.getCode(), ex.getMessage()));
        }
    }
}
