package com.zhipinyuntu.talent.controller.orgmember;

import com.zhipinyuntu.common.result.PageResult;
import com.zhipinyuntu.common.result.Result;
import com.zhipinyuntu.talent.orgmember.MemberRoleService;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

@RestController
@RequestMapping("/api/talent/members")
public class MemberRoleController {

    private final MemberRoleService memberRoleService;

    public MemberRoleController(MemberRoleService memberRoleService) {
        this.memberRoleService = memberRoleService;
    }

    @GetMapping
    public Result<PageResult<Map<String, Object>>> listMembers(
            @RequestParam(required = false) String keyword,
            @RequestParam(required = false) String roleCode,
            @RequestParam(required = false) Boolean enabled,
            @RequestParam(required = false) Integer page,
            @RequestParam(required = false) Integer pageSize) {
        return Result.ok(memberRoleService.listMembers(keyword, roleCode, enabled, page, pageSize));
    }

    @PostMapping("/roles")
    public Result<Map<String, Object>> createRole(@RequestBody(required = false) Map<String, Object> body) {
        return Result.ok(memberRoleService.createRole(body));
    }

    @PutMapping("/roles/{id}")
    public Result<Map<String, Object>> updateRole(@PathVariable long id,
                                                 @RequestBody(required = false) Map<String, Object> body) {
        return Result.ok(memberRoleService.updateRole(id, body));
    }

    @DeleteMapping("/roles/{id}")
    public Result<Map<String, Object>> deleteRole(@PathVariable long id,
                                                 @RequestParam(required = false) Long expectedVersion,
                                                 @RequestParam(required = false) Long version) {
        Long effective = expectedVersion != null ? expectedVersion : version;
        return Result.ok(memberRoleService.deleteRole(id, effective));
    }
}
