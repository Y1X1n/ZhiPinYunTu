package com.zhipinyuntu.talent.auth;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.util.List;

@Repository
public class TalentGuardRepository {

    public record MemberRoleRow(long id, String roleCode, Long scopeOrgId, Long employeeId, List<String> extraPermissions) {
    }

    private static final String ROLE_COLUMNS = "id, role_code, scope_org_id, employee_id, extra_permissions::text AS extra_permissions";

    private final JdbcClient jdbcClient;
    private final ObjectMapper objectMapper;

    public TalentGuardRepository(JdbcClient jdbcClient, ObjectMapper objectMapper) {
        this.jdbcClient = jdbcClient;
        this.objectMapper = objectMapper;
    }

    public List<MemberRoleRow> findEnabledMemberRoles(long companyId, long userId) {
        return jdbcClient.sql("SELECT " + ROLE_COLUMNS + " FROM talent_svc.talent_member_roles "
                        + "WHERE company_id = :companyId AND user_id = :userId AND enabled = TRUE ORDER BY id")
                .param("companyId", companyId)
                .param("userId", userId)
                .query((rs, rowNum) -> new MemberRoleRow(
                        rs.getLong("id"),
                        rs.getString("role_code"),
                        (Long) rs.getObject("scope_org_id"),
                        (Long) rs.getObject("employee_id"),
                        parseStringList(rs.getString("extra_permissions"))))
                .list();
    }

    public List<Long> findSubtreeOrgIds(long companyId, long rootOrgId) {
        return jdbcClient.sql("""
                        WITH RECURSIVE subtree AS (
                          SELECT id FROM talent_svc.talent_orgs WHERE company_id = :companyId AND id = :rootOrgId
                          UNION ALL
                          SELECT o.id FROM talent_svc.talent_orgs o
                          JOIN subtree s ON o.parent_id = s.id
                          WHERE o.company_id = :companyId
                        )
                        SELECT id FROM subtree ORDER BY id
                        """)
                .param("companyId", companyId)
                .param("rootOrgId", rootOrgId)
                .query(Long.class)
                .list();
    }

    public Long findBoundEmployeeId(long companyId, long userId) {
        return jdbcClient.sql("""
                        SELECT e.id FROM talent_svc.talent_employees e
                        WHERE e.company_id = :companyId AND e.bound_user_id = :userId
                        LIMIT 1
                        """)
                .param("companyId", companyId)
                .param("userId", userId)
                .query(Long.class)
                .optional()
                .orElseGet(() -> jdbcClient.sql("""
                                SELECT e.id FROM talent_svc.talent_employees e
                                JOIN talent_svc.talent_member_roles r ON r.employee_id = e.id
                                WHERE r.company_id = :companyId AND r.user_id = :userId AND r.enabled = TRUE
                                  AND (e.bound_user_id IS NULL OR e.bound_user_id = :userId)
                                ORDER BY e.id LIMIT 1
                                """)
                        .param("companyId", companyId)
                        .param("userId", userId)
                        .query(Long.class)
                        .optional()
                        .orElse(null));
    }

    public boolean existsAnyMemberRole(long companyId) {
        Boolean exists = jdbcClient.sql("SELECT EXISTS (SELECT 1 FROM talent_svc.talent_member_roles WHERE company_id = :companyId)")
                .param("companyId", companyId)
                .query(Boolean.class)
                .single();
        return Boolean.TRUE.equals(exists);
    }

    private List<String> parseStringList(String json) {
        if (json == null || json.isBlank()) {
            return List.of();
        }
        try {
            List<String> values = objectMapper.readValue(json, new TypeReference<List<String>>() { });
            return values == null ? List.of() : values.stream().filter(TalentPermissionCatalog::isValidPermission).toList();
        } catch (Exception ex) {
            return List.of();
        }
    }
}
