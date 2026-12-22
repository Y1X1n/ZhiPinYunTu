package com.zhipinyuntu.talent.controller.orgmember;

import com.zhipinyuntu.common.result.PageResult;
import com.zhipinyuntu.common.result.Result;
import com.zhipinyuntu.talent.orgmember.OrgDirectoryService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/talent")
public class OrgDirectoryController {

    private final OrgDirectoryService orgDirectoryService;

    public OrgDirectoryController(OrgDirectoryService orgDirectoryService) {
        this.orgDirectoryService = orgDirectoryService;
    }

    @GetMapping("/orgs/tree")
    public Result<List<Map<String, Object>>> orgTree() {
        return Result.ok(orgDirectoryService.orgTree());
    }

    @GetMapping("/positions")
    public Result<List<Map<String, Object>>> positions(@RequestParam(required = false) String jobFamily) {
        return Result.ok(orgDirectoryService.positions(jobFamily));
    }

    @GetMapping("/job-levels")
    public Result<List<Map<String, Object>>> jobLevels(@RequestParam(required = false) String jobFamily) {
        return Result.ok(orgDirectoryService.jobLevels(jobFamily));
    }

    @GetMapping("/audit-events")
    public Result<PageResult<Map<String, Object>>> auditEvents(
            @RequestParam(required = false) String action,
            @RequestParam(required = false) String targetType,
            @RequestParam(required = false) String targetId,
            @RequestParam(required = false) Integer page,
            @RequestParam(required = false) Integer pageSize) {
        return Result.ok(orgDirectoryService.auditEvents(action, targetType, targetId, page, pageSize));
    }
}
