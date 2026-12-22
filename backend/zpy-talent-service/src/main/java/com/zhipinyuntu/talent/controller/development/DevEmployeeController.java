package com.zhipinyuntu.talent.controller.development;

import com.zhipinyuntu.common.result.Result;
import com.zhipinyuntu.talent.development.DevEmployeeService;
import com.zhipinyuntu.talent.development.DevPlanService;
import com.zhipinyuntu.talent.development.DevWishService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

/**
 * 员工发展意愿与员工证据查询接口（/api/talent/dev/my/* 与 /api/talent/dev/employees/*）。
 */
@RestController
@RequestMapping("/api/talent/dev")
public class DevEmployeeController {

    private final DevWishService wishService;
    private final DevEmployeeService employeeService;
    private final DevPlanService planService;

    public DevEmployeeController(DevWishService wishService, DevEmployeeService employeeService,
                                 DevPlanService planService) {
        this.wishService = wishService;
        this.employeeService = employeeService;
        this.planService = planService;
    }

    @GetMapping("/my/wish")
    public Result<Map<String, Object>> getMyWish() {
        return Result.ok(wishService.getMyWish());
    }

    @PostMapping("/my/wish")
    public Result<Map<String, Object>> submitMyWish(@RequestBody(required = false) Map<String, Object> body) {
        return Result.ok(wishService.submitMyWish(body));
    }

    @PostMapping("/my/wish/withdraw")
    public Result<Map<String, Object>> withdrawMyWish() {
        return Result.ok(wishService.withdrawMyWish());
    }

    @GetMapping("/my/plans")
    public Result<?> getMySharedPlans() {
        return Result.ok(planService.listMySharedPlans());
    }

    @GetMapping("/employees")
    public Result<?> listDevEmployees(@RequestParam(required = false) Long orgId,
                                      @RequestParam(required = false) String keyword,
                                      @RequestParam(required = false) String evidenceLevel,
                                      @RequestParam(required = false) String status,
                                      @RequestParam(defaultValue = "1") int page,
                                      @RequestParam(defaultValue = "20") int pageSize) {
        return Result.ok(employeeService.listEmployees(orgId, keyword, evidenceLevel, status, page, pageSize));
    }

    @GetMapping("/employees/{employeeId}")
    public Result<Map<String, Object>> getDevEmployeeDetail(@PathVariable long employeeId,
                                                           @RequestParam(required = false) Long targetPositionId) {
        return Result.ok(employeeService.getEmployeeDetail(employeeId, targetPositionId));
    }

    @PostMapping("/employees/{employeeId}/projects")
    public Result<Map<String, Object>> addDevEmployeeProject(@PathVariable long employeeId,
                                                            @RequestBody(required = false) Map<String, Object> body) {
        return Result.ok(wishService.addEmployeeProject(employeeId, body));
    }

    @GetMapping("/employees/{employeeId}/wishes")
    public Result<List<Map<String, Object>>> listDevEmployeeWishes(@PathVariable long employeeId) {
        return Result.ok(wishService.listEmployeeWishes(employeeId));
    }

    @PostMapping("/employees/{employeeId}/wishes/record")
    public Result<Map<String, Object>> recordDevEmployeeWish(@PathVariable long employeeId,
                                                            @RequestBody(required = false) Map<String, Object> body) {
        return Result.ok(wishService.recordEmployeeWish(employeeId, body));
    }
}
