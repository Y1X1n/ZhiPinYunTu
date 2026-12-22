package com.zhipinyuntu.talent.orgmember;

import com.zhipinyuntu.common.auth.AuthUser;
import com.zhipinyuntu.common.auth.UserContext;
import com.zhipinyuntu.common.error.BizException;
import com.zhipinyuntu.talent.audit.TalentAuditService;
import com.zhipinyuntu.talent.auth.TalentAccessGuard;
import com.zhipinyuntu.talent.auth.TalentGuardRepository;
import com.zhipinyuntu.talent.auth.TalentPermissionCatalog;
import com.zhipinyuntu.talent.auth.TenantCompanyResolver;
import com.zhipinyuntu.talent.seed.TenantSeedService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class MeContextServiceTest {

    @Mock TalentAccessGuard guard;
    @Mock TenantCompanyResolver tenantCompanyResolver;
    @Mock TalentGuardRepository guardRepository;
    @Mock OrgMemberRepository repository;
    @Mock TenantSeedService tenantSeedService;
    @Mock TalentAuditService auditService;
    @InjectMocks MeContextService service;

    @AfterEach
    void clear() {
        UserContext.clear();
    }

    private void login(long uid, String role) {
        UserContext.set(new AuthUser(uid, role));
    }

    @Test
    void ownerWithoutRoleGetsCanInitializeTrue() {
        login(11L, "HR");
        when(tenantCompanyResolver.resolveMine()).thenReturn(new TenantCompanyResolver.TenantCompanyInfo(7L, "OWNER"));
        when(guardRepository.findEnabledMemberRoles(7L, 11L)).thenReturn(List.of());
        when(guard.isCompanyOwner()).thenReturn(true);

        Map<String, Object> data = service.context();
        assertEquals(11L, data.get("userId"));
        assertEquals(7L, data.get("companyId"));
        assertEquals(true, data.get("canInitializeSelf"));
        assertEquals("NONE", data.get("dataScope"));
        assertEquals(List.of(), data.get("roles"));
    }

    @Test
    void nonOwnerWithoutRoleThrows20003Never20001() {
        login(12L, "HR");
        when(tenantCompanyResolver.resolveMine()).thenReturn(new TenantCompanyResolver.TenantCompanyInfo(7L, "MEMBER"));
        when(guardRepository.findEnabledMemberRoles(7L, 12L)).thenReturn(List.of());
        when(guard.isCompanyOwner()).thenReturn(false);

        BizException ex = assertThrows(BizException.class, () -> service.context());
        assertEquals(20003, ex.getCode());
        assertEquals("未分配人才管理业务角色", ex.getMessage());
    }

    @Test
    void missingTenantThrows43001() {
        login(11L, "HR");
        when(tenantCompanyResolver.resolveMine()).thenReturn(null);
        BizException ex = assertThrows(BizException.class, () -> service.context());
        assertEquals(43001, ex.getCode());
    }

    @Test
    void nonHrThrows20003AndUnauthenticatedThrows20001() {
        login(11L, "SEEKER");
        BizException nonHr = assertThrows(BizException.class, () -> service.context());
        assertEquals(20003, nonHr.getCode());

        UserContext.clear();
        BizException unauth = assertThrows(BizException.class, () -> service.context());
        assertEquals(20001, unauth.getCode());
    }

    @Test
    void enabledRolesMergePermissionsAndSubtreeOrgIds() {
        login(11L, "HR");
        when(tenantCompanyResolver.resolveMine()).thenReturn(new TenantCompanyResolver.TenantCompanyInfo(7L, "MEMBER"));
        when(guardRepository.findEnabledMemberRoles(7L, 11L)).thenReturn(List.of(
                new TalentGuardRepository.MemberRoleRow(1L, "BIZ_MANAGER", 20L, 33L, List.of("inv:approve")),
                new TalentGuardRepository.MemberRoleRow(2L, "INTERVIEWER", null, null, List.of())));
        when(guardRepository.findSubtreeOrgIds(7L, 20L)).thenReturn(List.of(20L, 21L));
        when(guardRepository.findBoundEmployeeId(7L, 11L)).thenReturn(33L);

        Map<String, Object> data = service.context();
        assertEquals(false, data.get("canInitializeSelf"));
        assertEquals("ALL_COMPANY", data.get("dataScope"));
        assertEquals(List.of(), data.get("orgIds"));
        assertTrue(((List<?>) data.get("permissions")).contains("inv:approve"));
        assertTrue(((List<?>) data.get("roles")).contains("BIZ_MANAGER"));
        assertEquals(33L, data.get("employeeId"));
    }

    @Test
    void deptScopedRoleReturnsSubtreeOrgIds() {
        login(11L, "HR");
        when(tenantCompanyResolver.resolveMine()).thenReturn(new TenantCompanyResolver.TenantCompanyInfo(7L, "MEMBER"));
        when(guardRepository.findEnabledMemberRoles(7L, 11L)).thenReturn(List.of(
                new TalentGuardRepository.MemberRoleRow(1L, "BIZ_MANAGER", 20L, 33L, List.of())));
        when(guardRepository.findSubtreeOrgIds(7L, 20L)).thenReturn(List.of(20L, 21L));
        when(guardRepository.findBoundEmployeeId(7L, 11L)).thenReturn(33L);

        Map<String, Object> data = service.context();
        assertEquals("ORG_TREE", data.get("dataScope"));
        assertEquals(List.of(20L, 21L), data.get("orgIds"));
    }

    @Test
    void initializeOwnerRejectsNonOwner() {
        login(12L, "HR");
        when(guard.isCompanyOwner()).thenReturn(false);
        BizException ex = assertThrows(BizException.class, () -> service.initializeOwner());
        assertEquals(20003, ex.getCode());
        verifyNoInteractions(tenantSeedService, auditService);
        verify(repository, never()).insertRole(anyLong(), anyLong(), anyString(), any(), any(), anyString(), anyBoolean(), anyLong());
    }

    @Test
    void initializeOwnerIdempotentWhenRolesAlreadyExist() {
        login(11L, "HR");
        when(guard.isCompanyOwner()).thenReturn(true);
        when(tenantCompanyResolver.resolveMine()).thenReturn(new TenantCompanyResolver.TenantCompanyInfo(7L, "OWNER"));
        when(guard.hasEnabledMemberRoles(7L)).thenReturn(true);

        Map<String, Object> result = service.initializeOwner();
        assertEquals(false, result.get("initialized"));
        assertEquals(true, result.get("alreadyInitialized"));
        assertEquals("HR_MANAGER", result.get("role"));
        verifyNoInteractions(tenantSeedService, auditService);
    }

    @Test
    void initializeOwnerInsertsRoleSeedsAndAudits() {
        login(11L, "HR");
        when(guard.isCompanyOwner()).thenReturn(true);
        when(tenantCompanyResolver.resolveMine()).thenReturn(new TenantCompanyResolver.TenantCompanyInfo(7L, "OWNER"));
        when(guard.hasEnabledMemberRoles(7L)).thenReturn(false);
        when(tenantSeedService.seedTenant(7L, 11L)).thenReturn(Map.of("kbPackageId", 99L));

        Map<String, Object> result = service.initializeOwner();
        assertEquals(true, result.get("initialized"));
        assertEquals(false, result.get("alreadyInitialized"));
        assertEquals("HR_MANAGER", result.get("role"));
        verify(repository).insertRole(7L, 11L, "HR_MANAGER", null, null, "[]", true, 11L);
        verify(tenantSeedService).seedTenant(7L, 11L);
        verify(auditService).record(eq(7L), eq("OWNER_INITIALIZE"), eq("TENANT_INIT"), eq("7"), anyString());
    }
}
