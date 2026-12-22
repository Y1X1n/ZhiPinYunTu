package com.zhipinyuntu.talent.orgmember;

import com.zhipinyuntu.common.auth.AuthUser;
import com.zhipinyuntu.common.auth.UserContext;
import com.zhipinyuntu.common.error.BizException;
import com.zhipinyuntu.common.error.CommonErrorCode;
import com.zhipinyuntu.talent.audit.TalentAuditService;
import com.zhipinyuntu.talent.auth.TalentAccessGuard;
import com.zhipinyuntu.talent.auth.TalentGuardRepository;
import com.zhipinyuntu.talent.auth.TalentPermissionCatalog;
import com.zhipinyuntu.talent.auth.TenantCompanyResolver;
import com.zhipinyuntu.talent.error.TalentErrorCode;
import com.zhipinyuntu.talent.seed.TenantSeedService;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

@Service
public class MeContextService {

    private final TalentAccessGuard guard;
    private final TenantCompanyResolver tenantCompanyResolver;
    private final TalentGuardRepository guardRepository;
    private final OrgMemberRepository repository;
    private final TenantSeedService tenantSeedService;
    private final TalentAuditService auditService;

    public MeContextService(TalentAccessGuard guard, TenantCompanyResolver tenantCompanyResolver,
                            TalentGuardRepository guardRepository, OrgMemberRepository repository,
                            TenantSeedService tenantSeedService, TalentAuditService auditService) {
        this.guard = guard;
        this.tenantCompanyResolver = tenantCompanyResolver;
        this.guardRepository = guardRepository;
        this.repository = repository;
        this.tenantSeedService = tenantSeedService;
        this.auditService = auditService;
    }

    public Map<String, Object> context() {
        AuthUser user = requireHr();
        TenantCompanyResolver.TenantCompanyInfo tenant = tenantCompanyResolver.resolveMine();
        if (tenant == null || tenant.companyId() <= 0) {
            throw new BizException(TalentErrorCode.TALENT_TENANT_REQUIRED);
        }
        long companyId = tenant.companyId();
        List<TalentGuardRepository.MemberRoleRow> rows =
                guardRepository.findEnabledMemberRoles(companyId, user.uid());

        if (rows.isEmpty()) {
            if (guard.isCompanyOwner()) {
                Map<String, Object> result = baseContextMap(user.uid(), companyId);
                result.put("dataScope", "NONE");
                result.put("canInitializeSelf", true);
                return result;
            }
            throw new BizException(CommonErrorCode.FORBIDDEN, "未分配人才管理业务角色");
        }

        Set<String> roles = new LinkedHashSet<>();
        Set<String> permissions = new LinkedHashSet<>();
        Set<Long> orgIds = new LinkedHashSet<>();
        boolean allCompanyScope = false;
        for (TalentGuardRepository.MemberRoleRow row : rows) {
            roles.add(row.roleCode());
            permissions.addAll(TalentPermissionCatalog.defaultPermissionsFor(row.roleCode()));
            permissions.addAll(row.extraPermissions());
            if (row.scopeOrgId() == null) {
                allCompanyScope = true;
            } else if (!allCompanyScope) {
                orgIds.addAll(guardRepository.findSubtreeOrgIds(companyId, row.scopeOrgId()));
            }
        }
        if (allCompanyScope) {
            orgIds.clear();
        }
        Long employeeId = guardRepository.findBoundEmployeeId(companyId, user.uid());
        if (employeeId == null) {
            employeeId = rows.stream().map(TalentGuardRepository.MemberRoleRow::employeeId)
                    .filter(java.util.Objects::nonNull).findFirst().orElse(null);
        }

        Map<String, Object> result = baseContextMap(user.uid(), companyId);
        result.put("orgIds", new ArrayList<>(orgIds));
        result.put("dataScope", allCompanyScope ? "ALL_COMPANY" : "ORG_TREE");
        result.put("roles", new ArrayList<>(roles));
        result.put("permissions", new ArrayList<>(permissions));
        result.put("employeeId", employeeId);
        result.put("canInitializeSelf", false);
        result.put("hasWishSelfEntry", permissions.contains(TalentPermissionCatalog.DEV_WISH_SELF));
        return result;
    }

    @Transactional
    public Map<String, Object> initializeOwner() {
        AuthUser user = requireHr();
        if (!guard.isCompanyOwner()) {
            throw new BizException(CommonErrorCode.FORBIDDEN, "仅企业创建者（owner）可初始化人才管理种子");
        }
        TenantCompanyResolver.TenantCompanyInfo tenant = tenantCompanyResolver.resolveMine();
        if (tenant == null || tenant.companyId() <= 0) {
            throw new BizException(TalentErrorCode.TALENT_TENANT_REQUIRED);
        }
        long companyId = tenant.companyId();
        repository.lockAdvisory("talent-owner-init:" + companyId);

        if (guard.hasEnabledMemberRoles(companyId)) {
            Map<String, Object> already = new LinkedHashMap<>();
            already.put("initialized", false);
            already.put("alreadyInitialized", true);
            already.put("role", "HR_MANAGER");
            return already;
        }

        try {
            repository.insertRole(companyId, user.uid(), "HR_MANAGER", null, null, "[]", true, user.uid());
        } catch (DuplicateKeyException ex) {
            Map<String, Object> already = new LinkedHashMap<>();
            already.put("initialized", false);
            already.put("alreadyInitialized", true);
            already.put("role", "HR_MANAGER");
            return already;
        }

        Map<String, Long> ids = tenantSeedService.seedTenant(companyId, user.uid());
        auditService.record(companyId, "OWNER_INITIALIZE", "TENANT_INIT", String.valueOf(companyId),
                "企业 owner 初始化 HR_MANAGER 角色与演示组织/知识/规则种子");

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("initialized", true);
        result.put("alreadyInitialized", false);
        result.put("role", "HR_MANAGER");
        if (ids != null && ids.get("kbPackageId") != null) {
            result.put("kbPackageId", ids.get("kbPackageId"));
        }
        return result;
    }

    private Map<String, Object> baseContextMap(long userId, long companyId) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("userId", userId);
        map.put("companyId", companyId);
        map.put("orgIds", List.of());
        map.put("dataScope", "NONE");
        map.put("roles", List.of());
        map.put("permissions", List.of());
        map.put("employeeId", null);
        map.put("canInitializeSelf", false);
        map.put("hasWishSelfEntry", false);
        return map;
    }

    private AuthUser requireHr() {
        AuthUser user = UserContext.require();
        if (user == null || !"HR".equals(user.role())) {
            throw new BizException(CommonErrorCode.FORBIDDEN);
        }
        return user;
    }
}
