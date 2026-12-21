package com.zhipinyuntu.user.controller;

import com.zhipinyuntu.common.result.PageResult;
import com.zhipinyuntu.common.result.Result;
import com.zhipinyuntu.user.dto.AdminUserItem;
import com.zhipinyuntu.user.dto.UpdateUserStatusRequest;
import com.zhipinyuntu.user.dto.WarnUserRequest;
import com.zhipinyuntu.user.service.AdminUserService;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 管理端用户管理接口（ADM-USR-01，M3_CONTRACTS §4 {@code /api/user/admin}；M8 平台警告）。
 *
 * <p>全部要求 role=ADMIN 且拥有 {@code user:manage} 权限点（不符合 20003）；响应不含 passwordHash。</p>
 *
 * @author zhipinyuntu
 */
@RestController
@RequestMapping("/api/user/admin")
public class UserAdminController {

    private final AdminUserService adminUserService;

    public UserAdminController(AdminUserService adminUserService) {
        this.adminUserService = adminUserService;
    }

    /**
     * 用户分页列表（created_at DESC）：role / status 精确过滤（空=全部，非法 10002），
     * keyword 对 phone / nickname ILIKE；page 默认 1，pageSize 默认 10 最大 100。
     */
    @GetMapping("/users")
    public Result<PageResult<AdminUserItem>> listUsers(
            @RequestParam(value = "role", required = false) String role,
            @RequestParam(value = "keyword", required = false) String keyword,
            @RequestParam(value = "status", required = false) String status,
            @RequestParam(value = "page", required = false, defaultValue = "1") int page,
            @RequestParam(value = "pageSize", required = false, defaultValue = "10") int pageSize) {
        Roles.requireAdmin("user:manage");
        return Result.ok(adminUserService.listUsers(role, status, keyword, page, pageSize));
    }

    /**
     * 启用 / 禁用用户：body {@code {status: "ACTIVE"|"DISABLED"}}（非法 10002）；
     * 用户不存在 21001；目标 role=ADMIN → 20003；幂等（同状态再设也成功返回）；
     * 成功变更状态时写入管理端操作留痕（admin_id=当前管理员 uid）。
     */
    @PostMapping("/users/{id}/status")
    public Result<AdminUserItem> updateStatus(@PathVariable("id") long id,
                                              @Valid @RequestBody UpdateUserStatusRequest request) {
        long adminUid = Roles.requireAdmin("user:manage");
        return Result.ok(adminUserService.updateStatus(adminUid, id, request.status()));
    }

    /**
     * 平台警告用户（M8）：body {@code {reason}}（去空白 1-200，否则 10002）；
     * 目标不存在 21001；目标 role=ADMIN → 20003「不可操作管理员账号」；
     * 写 {@code admin_operations(USER_WARNED)} 并发送 {@code PLATFORM_WARNING} 站内信；成功 {@code data:null}。
     */
    @PostMapping("/users/{id}/warn")
    public Result<Void> warnUser(@PathVariable("id") long id, @RequestBody WarnUserRequest request) {
        long adminUid = Roles.requireAdmin("user:manage");
        adminUserService.warnUser(adminUid, id, request == null ? null : request.reason());
        return Result.ok();
    }
}
