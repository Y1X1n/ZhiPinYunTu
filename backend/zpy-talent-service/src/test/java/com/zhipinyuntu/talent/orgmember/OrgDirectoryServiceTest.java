package com.zhipinyuntu.talent.orgmember;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.zhipinyuntu.common.result.PageResult;
import com.zhipinyuntu.talent.auth.TalentAccessGuard;
import com.zhipinyuntu.talent.auth.TalentContext;
import com.zhipinyuntu.talent.auth.TalentPermissionCatalog;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class OrgDirectoryServiceTest {

    @Mock OrgMemberRepository repository;
    @Mock TalentAccessGuard guard;
    @Mock ObjectMapper objectMapper;
    @InjectMocks OrgDirectoryService service;

    @Test
    @SuppressWarnings("unchecked")
    void allCompanyOrgTreeBuildsHierarchyAndEmployeeCounts() {
        when(guard.require(TalentPermissionCatalog.KB_VIEW)).thenReturn(
                new TalentContext(1L, 100L, Set.of("HR_MANAGER"), Set.of(), true, List.of(), null));
        when(repository.findOrgs(100L)).thenReturn(List.of(
                new OrgMemberRepository.OrgRow(1L, "IB", "投行部", null, 1, 10),
                new OrgMemberRepository.OrgRow(2L, "IB-MA", "并购组", 1L, 2, 11),
                new OrgMemberRepository.OrgRow(3L, "RS", "研究部", null, 1, 20)));
        when(repository.countActiveEmployeesByOrg(100L)).thenReturn(Map.of(1L, 30, 2L, 8, 3L, 22));

        List<Map<String, Object>> tree = service.orgTree();
        assertEquals(2, tree.size());
        assertEquals("IB", tree.get(0).get("orgCode"));
        assertEquals(38, tree.get(0).get("employeeCount"));
        List<Map<String, Object>> children = (List<Map<String, Object>>) tree.get(0).get("children");
        assertEquals(1, children.size());
        assertEquals(8, children.get(0).get("employeeCount"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void deptScopedTreeIncludesAncestorsWithoutLeakingOtherDepartmentsCounts() {
        when(guard.require(TalentPermissionCatalog.KB_VIEW)).thenReturn(
                new TalentContext(2L, 100L, Set.of("BIZ_MANAGER"), Set.of(), false, List.of(2L), null));
        when(repository.findOrgs(100L)).thenReturn(List.of(
                new OrgMemberRepository.OrgRow(1L, "IB", "投行部", null, 1, 10),
                new OrgMemberRepository.OrgRow(2L, "IB-MA", "并购组", 1L, 2, 11),
                new OrgMemberRepository.OrgRow(3L, "RS", "研究部", null, 1, 20)));
        when(repository.countActiveEmployeesByOrg(100L)).thenReturn(Map.of(1L, 30, 2L, 8, 3L, 22));

        List<Map<String, Object>> tree = service.orgTree();
        assertEquals(1, tree.size());
        assertEquals("IB", tree.get(0).get("orgCode"));
        assertEquals(8, tree.get(0).get("employeeCount"));
        List<Map<String, Object>> children = (List<Map<String, Object>>) tree.get(0).get("children");
        assertEquals(1, children.size());
        assertEquals("IB-MA", children.get(0).get("orgCode"));
    }

    @Test
    void positionsAndJobLevelsExposeExpectedCamelCaseFields() {
        when(guard.require(TalentPermissionCatalog.KB_VIEW)).thenReturn(
                new TalentContext(1L, 100L, Set.of(), Set.of(), true, List.of(), null));
        when(repository.findPositions(100L, "投行")).thenReturn(List.of(
                new OrgMemberRepository.PositionRow(1L, "IB-EXEC", "投行承做岗", 1L, "投行", "A", "MD", true, 2)));
        when(repository.findJobLevels(100L, "投行")).thenReturn(List.of(
                new OrgMemberRepository.JobLevelRow(10L, "投行", "VP", "副总裁", 3)));

        Map<String, Object> p = service.positions("投行").get(0);
        assertEquals("IB-EXEC", p.get("positionCode"));
        assertEquals(true, p.get("isKeyPosition"));
        assertEquals(2, p.get("minSuccessors"));
        Map<String, Object> l = service.jobLevels("投行").get(0);
        assertEquals("VP", l.get("levelCode"));
        assertEquals(3, l.get("levelRank"));
    }

    @Test
    void auditEventsReturnsPageResultAndParsedJsonObject() throws Exception {
        ObjectMapper realMapper = new ObjectMapper();
        OrgDirectoryService realService = new OrgDirectoryService(repository, guard, realMapper);
        when(guard.require(TalentPermissionCatalog.TALENT_AUDIT_VIEW)).thenReturn(
                new TalentContext(1L, 100L, Set.of("HR_MANAGER"), Set.of(), true, List.of(), null));
        when(repository.countAuditEvents(100L, "KB_PACKAGE_PUBLISH", null, null)).thenReturn(1L);
        when(repository.findAuditEvents(100L, "KB_PACKAGE_PUBLISH", null, null, 0, 20)).thenReturn(List.of(
                new OrgMemberRepository.AuditRow(1L, 1L, "USER", "KB_PACKAGE_PUBLISH", "KB_PACKAGE", "9",
                        "发布", "{\"status\":\"PUBLISHED\"}", "trace", "2026-01-01T00:00:00Z")));

        PageResult<Map<String, Object>> page = realService.auditEvents("KB_PACKAGE_PUBLISH", null, null, 1, 20);
        assertEquals(1L, page.total());
        Map<String, Object> item = page.items().get(0);
        assertInstanceOf(Map.class, item.get("beforeAfter"));
        assertEquals("PUBLISHED", ((Map<?, ?>) item.get("beforeAfter")).get("status"));
    }

    @Test
    void memberRepositoryRowMappingHelperPreservesRequiredFields() {
        var row = new OrgMemberRepository.MemberRoleRow(1L, 2L, "BIZ_MANAGER", 3L, 4L,
                List.of("inv:approve"), true, 55L, "投行部", "GJ0002", "13988000002", "李投行");
        Map<String, Object> map = OrgMemberRepository.rowToMap(row, "139****0002");
        assertEquals(1L, map.get("id"));
        assertEquals(3L, map.get("scopeOrgId"));
        assertEquals(List.of("inv:approve"), map.get("extraPermissions"));
        assertEquals(55L, map.get("version"));
    }
}
