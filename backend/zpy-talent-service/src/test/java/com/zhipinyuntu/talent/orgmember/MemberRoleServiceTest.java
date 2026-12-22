package com.zhipinyuntu.talent.orgmember;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.zhipinyuntu.common.error.BizException;
import com.zhipinyuntu.talent.audit.TalentAuditService;
import com.zhipinyuntu.talent.auth.TalentAccessGuard;
import com.zhipinyuntu.talent.auth.TalentContext;
import com.zhipinyuntu.talent.auth.TalentPermissionCatalog;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class MemberRoleServiceTest {

    @Mock OrgMemberRepository repository;
    @Mock TalentAccessGuard guard;
    @Mock TalentAuditService auditService;
    MemberRoleService service;

    @BeforeEach
    void setup() {
        service = new MemberRoleService(repository, guard, auditService, new ObjectMapper());
        TalentContext ctx = new TalentContext(9L, 100L, Set.of("HR_MANAGER"),
                Set.of(TalentPermissionCatalog.TALENT_MEMBER_MANAGE), true, List.of(), 1L);
        lenient().when(guard.require(TalentPermissionCatalog.TALENT_MEMBER_MANAGE)).thenReturn(ctx);
    }

    private OrgMemberRepository.MemberRoleRow row(long id, long userId, String roleCode, Long scopeOrgId,
                                                  Long employeeId, List<String> extra, boolean enabled, long version) {
        return new OrgMemberRepository.MemberRoleRow(id, userId, roleCode, scopeOrgId, employeeId, extra,
                enabled, version, "部门", "GJ0002", "13988000002", "李投行");
    }

    private void stubMember(long userId) {
        when(repository.isCompanyMember(100L, userId)).thenReturn(true);
    }

    @Test
    void bizManagerRequiresScopeOrgId43103() {
        stubMember(20L);
        BizException ex = assertThrows(BizException.class, () -> service.createRole(Map.of(
                "userId", 20L, "roleCode", "BIZ_MANAGER")));
        assertEquals(43103, ex.getCode());
    }

    @Test
    void scopeOrgMustBelongToTenant43103() {
        stubMember(20L);
        when(repository.orgExists(100L, 999L)).thenReturn(false);
        BizException ex = assertThrows(BizException.class, () -> service.createRole(Map.of(
                "userId", 20L, "roleCode", "BIZ_MANAGER", "scopeOrgId", 999L)));
        assertEquals(43103, ex.getCode());
    }

    @Test
    void extraPermissionsOutside23CatalogRejected10002() {
        stubMember(20L);
        BizException ex = assertThrows(BizException.class, () -> service.createRole(Map.of(
                "userId", 20L, "roleCode", "REVIEWER", "extraPermissions", List.of("admin:root"))));
        assertEquals(10002, ex.getCode());
    }

    @Test
    void crossCompanyTargetUserRejected() {
        when(repository.isCompanyMember(100L, 20L)).thenReturn(false);
        BizException ex = assertThrows(BizException.class, () -> service.createRole(Map.of(
                "userId", 20L, "roleCode", "INTERVIEWER")));
        assertEquals(20003, ex.getCode());
    }

    @Test
    void employeeBoundToOtherAccountThrows43104() {
        stubMember(20L);
        when(repository.orgExists(100L, 5L)).thenReturn(true);
        when(repository.findEmployeeForUpdate(100L, 50L)).thenReturn(
                java.util.Optional.of(new OrgMemberRepository.EmployeeRow(50L, 99L, 5L, 10L)));
        BizException ex = assertThrows(BizException.class, () -> service.createRole(Map.of(
                "userId", 20L, "roleCode", "INTERVIEWER", "scopeOrgId", 5L, "employeeId", 50L)));
        assertEquals(43104, ex.getCode());
        verify(repository, never()).insertRole(anyLong(), anyLong(), anyString(), any(), any(), anyString(), anyBoolean(), anyLong());
    }

    @Test
    void accountAlreadyBoundToAnotherEmployeeRejected43104() {
        stubMember(20L);
        when(repository.findEmployeeForUpdate(100L, 50L)).thenReturn(
                java.util.Optional.of(new OrgMemberRepository.EmployeeRow(50L, null, 5L, 10L)));
        when(repository.hasOtherEmployeeBoundToUser(100L, 20L, 50L)).thenReturn(true);
        BizException ex = assertThrows(BizException.class, () -> service.createRole(Map.of(
                "userId", 20L, "roleCode", "INTERVIEWER", "employeeId", 50L)));
        assertEquals(43104, ex.getCode());
    }

    @Test
    void unboundEmployeeSyncedToBoundUserIdOnCreate() {
        stubMember(20L);
        when(repository.findEmployeeForUpdate(100L, 50L)).thenReturn(
                java.util.Optional.of(new OrgMemberRepository.EmployeeRow(50L, null, 5L, 10L)));
        when(repository.hasOtherEmployeeBoundToUser(100L, 20L, 50L)).thenReturn(false);
        when(repository.bindEmployee(100L, 50L, 20L)).thenReturn(1);
        when(repository.insertRole(eq(100L), eq(20L), eq("INTERVIEWER"), isNull(), eq(50L), anyString(), eq(true), eq(9L)))
                .thenReturn(77L);
        var saved = row(77L, 20L, "INTERVIEWER", null, 50L, List.of(), true, 700L);
        when(repository.findRoleById(100L, 77L, false)).thenReturn(java.util.Optional.of(saved));

        Map<String, Object> result = service.createRole(Map.of(
                "userId", 20L, "roleCode", "INTERVIEWER", "employeeId", 50L));
        assertEquals("139****0002", result.get("phoneMasked"));
        assertEquals(50L, result.get("employeeId"));
        verify(repository).bindEmployee(100L, 50L, 20L);
        verify(auditService).record(eq(100L), eq("MEMBER_ROLE_CREATE"), anyString(), eq("77"), anyString());
    }

    @Test
    void createReusesOwnerInitializationRowInsteadOfConflicting() {
        stubMember(9L);
        var existing = row(5L, 9L, "HR_MANAGER", null, null, List.of(), true, 100L);
        when(repository.findRoleByNaturalKey(100L, 9L, "HR_MANAGER", null, true))
                .thenReturn(java.util.Optional.of(existing));
        when(repository.updateRole(eq(100L), eq(5L), eq("HR_MANAGER"), isNull(), isNull(), anyString(), eq(true), eq(100L)))
                .thenReturn(1);
        var updated = row(5L, 9L, "HR_MANAGER", null, null, List.of("inv:approve"), true, 101L);
        when(repository.findRoleById(100L, 5L, false)).thenReturn(java.util.Optional.of(updated));

        Map<String, Object> result = service.createRole(Map.of("userId", 9L, "roleCode", "HR_MANAGER",
                "extraPermissions", List.of("inv:approve")));
        assertEquals(List.of("inv:approve"), result.get("extraPermissions"));
        verify(repository, never()).insertRole(anyLong(), anyLong(), anyString(), any(), any(), anyString(), anyBoolean(), anyLong());
    }

    @Test
    void lastOwnerHrManagerDisableRejected43105() {
        var current = row(5L, 9L, "HR_MANAGER", null, null, List.of(), true, 100L);
        when(repository.findRoleById(100L, 5L, false)).thenReturn(java.util.Optional.of(current));
        when(repository.findOwnerUserId(100L)).thenReturn(9L);
        when(repository.countOtherOwnerHrManagerRoles(100L, 9L, 5L)).thenReturn(0L);

        BizException ex = assertThrows(BizException.class, () -> service.updateRole(5L, Map.of(
                "enabled", false, "expectedVersion", 100L)));
        assertEquals(43105, ex.getCode());
        verify(repository, never()).updateRole(anyLong(), anyLong(), anyString(), any(), any(), anyString(), anyBoolean(), anyLong());
    }

    @Test
    void lastOwnerHrManagerDeleteRejected43105() {
        var current = row(5L, 9L, "HR_MANAGER", null, null, List.of(), true, 100L);
        when(repository.findRoleById(100L, 5L, false)).thenReturn(java.util.Optional.of(current));
        when(repository.findOwnerUserId(100L)).thenReturn(9L);
        when(repository.countOtherOwnerHrManagerRoles(100L, 9L, 5L)).thenReturn(0L);

        BizException ex = assertThrows(BizException.class, () -> service.deleteRole(5L, 100L));
        assertEquals(43105, ex.getCode());
        verify(repository, never()).softDeleteRole(anyLong(), anyLong(), anyLong());
    }

    @Test
    void updateVersionMismatchThrows40004() {
        var current = row(5L, 20L, "INTERVIEWER", null, null, List.of(), true, 100L);
        when(repository.findRoleById(100L, 5L, false)).thenReturn(java.util.Optional.of(current));
        BizException ex = assertThrows(BizException.class, () -> service.updateRole(5L, Map.of(
                "enabled", false, "expectedVersion", 99L)));
        assertEquals(40004, ex.getCode());
    }

    @Test
    void updateEmployeeNullConservativelyKeepsExistingBindingAndSucceeds() {
        var current = row(5L, 20L, "INTERVIEWER", null, 50L, List.of(), true, 100L);
        when(repository.findRoleById(100L, 5L, false)).thenReturn(java.util.Optional.of(current));
        when(repository.updateRole(eq(100L), eq(5L), eq("INTERVIEWER"), isNull(), isNull(), anyString(), eq(true), eq(100L)))
                .thenReturn(1);
        Map<String, Object> body = new java.util.HashMap<>();
        body.put("employeeId", null);
        body.put("expectedVersion", 100L);
        Map<String, Object> updated = service.updateRole(5L, body);
        assertNotNull(updated);

        // 显式把角色 employeeId 置空：不清 bound_user_id
        var current2 = row(5L, 20L, "INTERVIEWER", null, null, List.of(), true, 101L);
        when(repository.findRoleById(100L, 5L, false)).thenReturn(java.util.Optional.of(current2));
        when(repository.updateRole(eq(100L), eq(5L), eq("INTERVIEWER"), isNull(), isNull(), anyString(), eq(true), eq(101L)))
                .thenReturn(1);
        service.updateRole(5L, Map.of("employeeId", "", "expectedVersion", 101L));
        verify(repository, never()).findEmployeeForUpdate(anyLong(), anyLong());
    }

    @Test
    void deleteSoftDisablesAndReturnsRemoved() {
        var current = row(5L, 20L, "REVIEWER", null, null, List.of(), true, 100L);
        when(repository.findRoleById(100L, 5L, false)).thenReturn(java.util.Optional.of(current));
        when(repository.softDeleteRole(100L, 5L, 100L)).thenReturn(1);
        Map<String, Object> result = service.deleteRole(5L, 100L);
        assertEquals(true, result.get("removed"));
        verify(auditService).record(eq(100L), eq("MEMBER_ROLE_DELETE"), eq("MEMBER_ROLE"), eq("5"), anyString());
    }

    @Test
    void listMembersMasksPhoneAndReturnsPageResult() {
        when(repository.countMemberRoles(eq(100L), any())).thenReturn(1L);
        when(repository.findMemberRoles(eq(100L), any(), eq(0), eq(20))).thenReturn(
                List.of(row(5L, 20L, "REVIEWER", null, null, List.of(), true, 100L)));
        PageResultCheck(service.listMembers(null, null, null, 1, 20));
    }

    private void PageResultCheck(com.zhipinyuntu.common.result.PageResult<Map<String, Object>> page) {
        assertEquals(1L, page.total());
        assertEquals("139****0002", page.items().get(0).get("phoneMasked"));
        assertEquals("李投行", page.items().get(0).get("nickname"));
    }
}
