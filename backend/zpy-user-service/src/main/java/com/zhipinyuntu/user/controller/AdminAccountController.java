package com.zhipinyuntu.user.controller;

import com.zhipinyuntu.common.auth.AuthUser;
import com.zhipinyuntu.common.result.PageResult;
import com.zhipinyuntu.common.result.Result;
import com.zhipinyuntu.user.domain.AdminPermissionCatalog.AdminPermissionItem;
import com.zhipinyuntu.user.dto.AdminAccountItem;
import com.zhipinyuntu.user.dto.AdminMeResponse;
import com.zhipinyuntu.user.dto.AdminRoleItem;
import com.zhipinyuntu.user.dto.CreateAdminRequest;
import com.zhipinyuntu.user.dto.CreateAdminRoleRequest;
import com.zhipinyuntu.user.dto.ResetAdminPasswordRequest;
import com.zhipinyuntu.user.dto.UpdateAdminAccountRoleRequest;
import com.zhipinyuntu.user.dto.UpdateAdminRoleRequest;
import com.zhipinyuntu.user.dto.UpdateAdminStatusRequest;
import com.zhipinyuntu.user.service.AdminAccountService;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 管理员账号与角色接口（ADM-USR-02 / ADM-USR-03，M7_CONTRACTS §1.2 基础路径 {@code /api/user/admin}）。
 *
 * <p>除 {@code GET /me}（任意 ADMIN）外，全部要求 {@code admin:manage} 权限点（不符合 20003）。</p>
 *
 * @author zhipinyuntu
 */
@RestController
@RequestMapping("/api/user/admin")
public class AdminAccountController {

    private static final String PERM_ADMIN_MANAGE = "admin:manage";

    private final AdminAccountService adminAccountService;

    public AdminAccountController(AdminAccountService adminAccountService) {
        this.adminAccountService = adminAccountService;
    }

    /**
     * 当前管理员信息：任何 ADMIN 可访问（不校验权限点）；无角色兜底 {@code permissions:["*"]}。
     */
    @GetMapping("/me")
    public Result<AdminMeResponse> me() {
        AuthUser user = Roles.requireAdminUser();
        return Result.ok(adminAccountService.me(user.uid()));
    }

    /**
     * 权限点目录：10 个模块级权限点（顺序同 M7_CONTRACTS §0.1）。
     */
    @GetMapping("/roles/permissions")
    public Result<List<AdminPermissionItem>> listPermissions() {
        Roles.requireAdmin(PERM_ADMIN_MANAGE);
        return Result.ok(adminAccountService.listPermissions());
    }

    /**
     * 角色列表：排序 builtin DESC, id ASC；含 userCount。
     */
    @GetMapping("/roles")
    public Result<List<AdminRoleItem>> listRoles() {
        Roles.requireAdmin(PERM_ADMIN_MANAGE);
        return Result.ok(adminAccountService.listRoles());
    }

    /**
     * 新建自定义角色：body {@code {code, name, description?, permissions}}。
     */
    @PostMapping("/roles")
    public Result<AdminRoleItem> createRole(@RequestBody CreateAdminRoleRequest request) {
        long operatorUid = Roles.requireAdmin(PERM_ADMIN_MANAGE);
        return Result.ok(adminAccountService.createRole(operatorUid, request));
    }

    /**
     * 修改角色（部分更新，code 不可改）：不存在 21002；SUPER_ADMIN → 21004。
     */
    @PutMapping("/roles/{id}")
    public Result<AdminRoleItem> updateRole(@PathVariable("id") long id,
                                            @RequestBody UpdateAdminRoleRequest request) {
        long operatorUid = Roles.requireAdmin(PERM_ADMIN_MANAGE);
        return Result.ok(adminAccountService.updateRole(operatorUid, id, request));
    }

    /**
     * 删除角色：不存在 21002；builtin → 21004；有管理员引用 → 21005。
     */
    @DeleteMapping("/roles/{id}")
    public Result<Void> deleteRole(@PathVariable("id") long id) {
        long operatorUid = Roles.requireAdmin(PERM_ADMIN_MANAGE);
        adminAccountService.deleteRole(operatorUid, id);
        return Result.ok();
    }

    /**
     * 管理员分页列表（仅 role=ADMIN；created_at DESC, id DESC）：keyword 对 phone / nickname ILIKE。
     */
    @GetMapping("/admins")
    public Result<PageResult<AdminAccountItem>> listAdmins(
            @RequestParam(value = "keyword", required = false) String keyword,
            @RequestParam(value = "status", required = false) String status,
            @RequestParam(value = "roleId", required = false) Long roleId,
            @RequestParam(value = "page", required = false, defaultValue = "1") int page,
            @RequestParam(value = "pageSize", required = false, defaultValue = "10") int pageSize) {
        Roles.requireAdmin(PERM_ADMIN_MANAGE);
        return Result.ok(adminAccountService.listAdmins(keyword, status, roleId, page, pageSize));
    }

    /**
     * 新建管理员：body {@code {phone, nickname?, password, roleId}}；返回不含 passwordHash 的管理员条目。
     */
    @PostMapping("/admins")
    public Result<AdminAccountItem> createAdmin(@RequestBody CreateAdminRequest request) {
        long operatorUid = Roles.requireAdmin(PERM_ADMIN_MANAGE);
        return Result.ok(adminAccountService.createAdmin(operatorUid, request));
    }

    /**
     * 修改管理员状态：body {@code {status: "ACTIVE"|"DISABLED"}}；自身 / SUPER_ADMIN 账号 → 21006。
     */
    @PostMapping("/admins/{id}/status")
    public Result<AdminAccountItem> updateAdminStatus(@PathVariable("id") long id,
                                                      @RequestBody UpdateAdminStatusRequest request) {
        long operatorUid = Roles.requireAdmin(PERM_ADMIN_MANAGE);
        return Result.ok(adminAccountService.updateAdminStatus(operatorUid, id, request.status()));
    }

    /**
     * 修改管理员角色：body {@code {roleId}}；自身 / SUPER_ADMIN 账号 → 21006。
     */
    @PostMapping("/admins/{id}/role")
    public Result<AdminAccountItem> updateAdminRole(@PathVariable("id") long id,
                                                    @RequestBody UpdateAdminAccountRoleRequest request) {
        long operatorUid = Roles.requireAdmin(PERM_ADMIN_MANAGE);
        return Result.ok(adminAccountService.updateAdminRole(operatorUid, id, request));
    }

    /**
     * 重置管理员密码：body {@code {newPassword}}；SUPER_ADMIN 账号仅本人可重置自己密码（否则 21006）。
     */
    @PostMapping("/admins/{id}/reset-password")
    public Result<Void> resetPassword(@PathVariable("id") long id,
                                      @RequestBody ResetAdminPasswordRequest request) {
        long operatorUid = Roles.requireAdmin(PERM_ADMIN_MANAGE);
        adminAccountService.resetPassword(operatorUid, id, request);
        return Result.ok();
    }
}
