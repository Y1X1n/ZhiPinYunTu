package com.zhipinyuntu.talent.auth;

import com.zhipinyuntu.common.auth.AuthUser;
import com.zhipinyuntu.common.auth.UserContext;
import com.zhipinyuntu.common.error.BizException;
import com.zhipinyuntu.common.error.CommonErrorCode;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * 人才域权限与数据范围守卫。
 *
 * <p>绝不读取 JWT 的 {@code perms}（HR Token 的 permissions 为 null，直接调 AuthUser.hasPermission 会放行）；
 * 每次请求查 talent_member_roles，并按本次要求的具体权限点计算对应的部门范围，防止多角色跨权限串范围。</p>
 */
@Component
public class TalentAccessGuard {

    private final TalentGuardRepository repository;
    private final TenantCompanyResolver tenantCompanyResolver;

    public TalentAccessGuard(TalentGuardRepository repository, TenantCompanyResolver tenantCompanyResolver) {
        this.repository = repository;
        this.tenantCompanyResolver = tenantCompanyResolver;
    }

    /** 要求指定权限点（单权限场景优先使用本方法，部门范围严格按授予该权限的角色行计算）。 */
    public TalentContext require(String permission) {
        return buildContext(permission == null || permission.isBlank() ? null : List.of(permission));
    }

    /** 要求至少拥有任一权限点（多角色合并范围）。 */
    public TalentContext requireAny(String... permissions) {
        List<String> list = permissions == null ? List.of()
                : List.of(permissions).stream().filter(p -> p != null && !p.isBlank()).distinct().toList();
        return buildContext(list.isEmpty() ? null : list);
    }

    /** 供 /me/context 返回当前用户的合并权限与菜单信息。 */
    public TalentContext currentContext() {
        return buildContext(null);
    }

    public void requireOrg(TalentContext ctx, Long orgId) {
        if (orgId == null) {
            if (!ctx.allCompanyScope()) {
                throw new BizException(CommonErrorCode.FORBIDDEN, "超出全公司数据权限范围");
            }
            return;
        }
        if (!ctx.canAccessOrg(orgId)) {
            throw new BizException(CommonErrorCode.FORBIDDEN, "超出本部门数据权限范围");
        }
    }

    public long requireSelfEmployee() {
        TalentContext ctx = require(TalentPermissionCatalog.DEV_WISH_SELF);
        Long employeeId = ctx.employeeId();
        if (employeeId == null) {
            employeeId = repository.findBoundEmployeeId(ctx.companyId(), ctx.userId());
        }
        if (employeeId == null) {
            throw new BizException(CommonErrorCode.FORBIDDEN, "当前账号未绑定员工档案");
        }
        return employeeId;
    }

    public boolean isCompanyOwner() {
        requireHrUser();
        TenantCompanyResolver.TenantCompanyInfo info = tenantCompanyResolver.resolveMine();
        return info != null && info.isOwner();
    }

    public boolean hasEnabledMemberRoles(long companyId) {
        return repository.existsAnyMemberRole(companyId);
    }

    private TalentContext buildContext(List<String> requiredPermissions) {
        AuthUser user = requireHrUser();
        TenantCompanyResolver.TenantCompanyInfo tenant = tenantCompanyResolver.resolveMine();
        if (tenant == null || tenant.companyId() <= 0) {
            throw new BizException(com.zhipinyuntu.talent.error.TalentErrorCode.TALENT_TENANT_REQUIRED);
        }
        long companyId = tenant.companyId();
        List<TalentGuardRepository.MemberRoleRow> rows = repository.findEnabledMemberRoles(companyId, user.uid());
        if (rows.isEmpty()) {
            throw new BizException(CommonErrorCode.FORBIDDEN, "未分配人才管理业务角色");
        }

        Set<String> roles = new LinkedHashSet<>();
        Set<String> allPermissions = new LinkedHashSet<>();
        for (TalentGuardRepository.MemberRoleRow row : rows) {
            roles.add(row.roleCode());
            allPermissions.addAll(TalentPermissionCatalog.defaultPermissionsFor(row.roleCode()));
            allPermissions.addAll(row.extraPermissions());
        }

        List<String> filterPerms = requiredPermissions;
        if (filterPerms != null && filterPerms.stream().noneMatch(allPermissions::contains)) {
            throw new BizException(CommonErrorCode.FORBIDDEN, "无权限访问该功能");
        }

        boolean allCompanyScope = false;
        Set<Long> orgIds = new LinkedHashSet<>();
        for (TalentGuardRepository.MemberRoleRow row : rows) {
            Set<String> rowPerms = new LinkedHashSet<>(TalentPermissionCatalog.defaultPermissionsFor(row.roleCode()));
            rowPerms.addAll(row.extraPermissions());
            boolean grants = filterPerms == null || filterPerms.stream().anyMatch(rowPerms::contains);
            if (!grants) {
                continue;
            }
            if (row.scopeOrgId() == null) {
                allCompanyScope = true;
            } else {
                orgIds.addAll(repository.findSubtreeOrgIds(companyId, row.scopeOrgId()));
            }
        }

        Long employeeId = repository.findBoundEmployeeId(companyId, user.uid());
        return new TalentContext(user.uid(), companyId, roles, allPermissions,
                allCompanyScope, allCompanyScope ? List.of() : new ArrayList<>(orgIds), employeeId);
    }

    private AuthUser requireHrUser() {
        AuthUser user = UserContext.require();
        if (user == null || !"HR".equals(user.role())) {
            throw new BizException(CommonErrorCode.FORBIDDEN);
        }
        return user;
    }
}
