package com.zhipinyuntu.talent.orgmember;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.time.OffsetDateTime;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

@Repository
public class OrgMemberRepository {

    public record OrgRow(long id, String orgCode, String orgName, Long parentId, int orgLevel, int sortOrder) {
    }

    public record PositionRow(long id, String positionCode, String positionName, Long orgId, String jobFamily,
                              String minLevel, String maxLevel, boolean isKeyPosition, int minSuccessors) {
    }

    public record JobLevelRow(long id, String jobFamily, String levelCode, String levelName, int levelRank) {
    }

    public record MemberRoleRow(long id, long userId, String roleCode, Long scopeOrgId, Long employeeId,
                                List<String> extraPermissions, boolean enabled, long version,
                                String scopeOrgName, String employeeNo, String phone, String nickname) {
    }

    public record EmployeeRow(long id, Long boundUserId, long orgId, long positionId) {
    }

    public record AuditRow(long id, Long actorUserId, String actorType, String action, String targetType,
                           String targetId, String summary, String beforeAfterJson, String traceId,
                           String createdAt) {
    }

    public record MemberFilter(String keyword, String roleCode, Boolean enabled) {
    }

    private static final String MEMBER_FROM_AND_WHERE = """
             FROM talent_svc.talent_member_roles r
             LEFT JOIN talent_svc.talent_orgs o ON o.id = r.scope_org_id AND o.company_id = r.company_id
             LEFT JOIN talent_svc.talent_employees e ON e.id = r.employee_id AND e.company_id = r.company_id
             LEFT JOIN user_svc.users u ON u.id = r.user_id
             LEFT JOIN company_svc.company_members cm ON cm.company_id = r.company_id AND cm.user_id = r.user_id
             WHERE r.company_id = :companyId
               AND (cm.user_id IS NOT NULL OR EXISTS (
                    SELECT 1 FROM company_svc.companies c WHERE c.id = r.company_id AND c.owner_user_id = r.user_id))
            """;

    private static final String MEMBER_SELECT = """
            SELECT r.id, r.user_id, r.role_code, r.scope_org_id, r.employee_id,
                   r.extra_permissions::text AS extra_permissions, r.enabled, (r.xmin::text::bigint) AS row_version,
                   o.org_name AS scope_org_name, e.employee_no, COALESCE(u.phone, cm.phone) AS phone,
                   COALESCE(u.nickname, cm.nickname) AS nickname
            """;

    private final JdbcClient jdbcClient;
    private final ObjectMapper objectMapper;

    public OrgMemberRepository(JdbcClient jdbcClient, ObjectMapper objectMapper) {
        this.jdbcClient = jdbcClient;
        this.objectMapper = objectMapper;
    }

    public void lockAdvisory(String lockKey) {
        jdbcClient.sql("SELECT pg_advisory_xact_lock(hashtext(:lockKey))")
                .param("lockKey", lockKey)
                .query((rs, rowNum) -> 0)
                .single();
    }

    public List<OrgRow> findOrgs(long companyId) {
        return jdbcClient.sql("""
                        SELECT id, org_code, org_name, parent_id, org_level, sort_order
                        FROM talent_svc.talent_orgs
                        WHERE company_id = :companyId AND enabled = TRUE
                        ORDER BY sort_order, id
                        """)
                .param("companyId", companyId)
                .query((rs, rowNum) -> new OrgRow(rs.getLong("id"), rs.getString("org_code"),
                        rs.getString("org_name"), (Long) rs.getObject("parent_id"),
                        rs.getInt("org_level"), rs.getInt("sort_order")))
                .list();
    }

    public boolean orgExists(long companyId, long orgId) {
        Boolean exists = jdbcClient.sql("SELECT EXISTS (SELECT 1 FROM talent_svc.talent_orgs WHERE company_id = :companyId AND id = :id)")
                .param("companyId", companyId).param("id", orgId).query(Boolean.class).single();
        return Boolean.TRUE.equals(exists);
    }

    public Map<Long, Integer> countActiveEmployeesByOrg(long companyId) {
        Map<Long, Integer> result = new HashMap<>();
        jdbcClient.sql("""
                        SELECT org_id, COUNT(*) AS cnt FROM talent_svc.talent_employees
                        WHERE company_id = :companyId AND employment_status = 'ACTIVE'
                        GROUP BY org_id
                        """)
                .param("companyId", companyId)
                .query((rs, rowNum) -> Map.entry(rs.getLong("org_id"), rs.getInt("cnt")))
                .list()
                .forEach(e -> result.put(e.getKey(), e.getValue()));
        return result;
    }

    public List<PositionRow> findPositions(long companyId, String jobFamily) {
        String sql = """
                SELECT id, position_code, position_name, org_id, job_family, min_level, max_level,
                       is_key_position, min_successors
                FROM talent_svc.talent_positions
                WHERE company_id = :companyId AND enabled = TRUE
                  AND (CAST(:jobFamily AS VARCHAR) IS NULL OR job_family = :jobFamily)
                ORDER BY job_family, id
                """;
        return jdbcClient.sql(sql)
                .param("companyId", companyId)
                .param("jobFamily", jobFamily, Types.VARCHAR)
                .query((rs, rowNum) -> new PositionRow(rs.getLong("id"), rs.getString("position_code"),
                        rs.getString("position_name"), (Long) rs.getObject("org_id"),
                        rs.getString("job_family"), rs.getString("min_level"), rs.getString("max_level"),
                        rs.getBoolean("is_key_position"), rs.getInt("min_successors")))
                .list();
    }

    public List<JobLevelRow> findJobLevels(long companyId, String jobFamily) {
        String sql = """
                SELECT id, job_family, level_code, level_name, level_rank
                FROM talent_svc.talent_job_levels
                WHERE company_id = :companyId
                  AND (CAST(:jobFamily AS VARCHAR) IS NULL OR job_family = :jobFamily)
                ORDER BY job_family, level_rank, id
                """;
        return jdbcClient.sql(sql)
                .param("companyId", companyId)
                .param("jobFamily", jobFamily, Types.VARCHAR)
                .query((rs, rowNum) -> new JobLevelRow(rs.getLong("id"), rs.getString("job_family"),
                        rs.getString("level_code"), rs.getString("level_name"), rs.getInt("level_rank")))
                .list();
    }

    public List<MemberRoleRow> findMemberRoles(long companyId, MemberFilter filter, int offset, int limit) {
        FilterSql fs = memberFilter(companyId, filter);
        String sql = MEMBER_SELECT + fs.fromWhere() + " ORDER BY r.user_id, r.id LIMIT :limit OFFSET :offset";
        Map<String, Object> params = new HashMap<>(fs.params());
        params.put("limit", limit);
        params.put("offset", offset);
        return bind(sql, params).query(this::mapMemberRole).list();
    }

    public long countMemberRoles(long companyId, MemberFilter filter) {
        FilterSql fs = memberFilter(companyId, filter);
        return bind("SELECT COUNT(*) " + fs.fromWhere(), fs.params()).query(Long.class).single();
    }

    private record FilterSql(String fromWhere, Map<String, Object> params) {
    }

    private FilterSql memberFilter(long companyId, MemberFilter filter) {
        StringBuilder where = new StringBuilder(MEMBER_FROM_AND_WHERE);
        Map<String, Object> params = new HashMap<>();
        params.put("companyId", companyId);
        if (filter != null) {
            if (filter.keyword() != null && !filter.keyword().isBlank()) {
                where.append(" AND (CAST(r.user_id AS TEXT) LIKE :kw OR COALESCE(u.phone, cm.phone, '') LIKE :kw")
                        .append(" OR COALESCE(u.nickname, cm.nickname, '') ILIKE :kw OR COALESCE(e.employee_no, '') ILIKE :kw) ");
                params.put("kw", "%" + filter.keyword().trim() + "%");
            }
            if (filter.roleCode() != null && !filter.roleCode().isBlank()) {
                where.append(" AND r.role_code = :roleCode ");
                params.put("roleCode", filter.roleCode());
            }
            if (filter.enabled() != null) {
                where.append(" AND r.enabled = :enabled ");
                params.put("enabled", filter.enabled());
            }
        }
        return new FilterSql(where.toString(), params);
    }

    public Optional<MemberRoleRow> findRoleById(long companyId, long id, boolean forUpdate) {
        String sql = MEMBER_SELECT + MEMBER_FROM_AND_WHERE + " AND r.id = :id"
                + (forUpdate ? " FOR UPDATE OF r" : "");
        return jdbcClient.sql(sql)
                .param("companyId", companyId).param("id", id)
                .query(this::mapMemberRole).optional();
    }

    public Optional<MemberRoleRow> findRoleByNaturalKey(long companyId, long userId, String roleCode,
                                                       Long scopeOrgId, boolean forUpdate) {
        String sql = MEMBER_SELECT + MEMBER_FROM_AND_WHERE
                + " AND r.user_id = :userId AND r.role_code = :roleCode"
                + " AND r.scope_org_id IS NOT DISTINCT FROM :scopeOrgId"
                + (forUpdate ? " FOR UPDATE OF r" : "");
        return jdbcClient.sql(sql)
                .param("companyId", companyId)
                .param("userId", userId)
                .param("roleCode", roleCode)
                .param("scopeOrgId", scopeOrgId, Types.BIGINT)
                .query(this::mapMemberRole).optional();
    }

    public boolean isCompanyMember(long companyId, long userId) {
        Boolean result = jdbcClient.sql("""
                        SELECT EXISTS (SELECT 1 FROM company_svc.company_members WHERE company_id = :cid AND user_id = :uid)
                            OR EXISTS (SELECT 1 FROM company_svc.companies WHERE id = :cid AND owner_user_id = :uid)
                        """)
                .param("cid", companyId).param("uid", userId).query(Boolean.class).single();
        return Boolean.TRUE.equals(result);
    }

    public Long findOwnerUserId(long companyId) {
        return jdbcClient.sql("SELECT owner_user_id FROM company_svc.companies WHERE id = :cid")
                .param("cid", companyId).query(Long.class).optional().orElse(null);
    }

    public long insertRole(long companyId, long userId, String roleCode, Long scopeOrgId, Long employeeId,
                           String extraPermissionsJson, boolean enabled, long assignedBy) {
        String sql = """
                INSERT INTO talent_svc.talent_member_roles
                  (company_id, user_id, role_code, scope_org_id, employee_id, extra_permissions, enabled, assigned_by)
                VALUES (:companyId, :userId, :roleCode, :scopeOrgId, :employeeId,
                        CAST(:extraJson AS jsonb), :enabled, :assignedBy)
                RETURNING id
                """;
        return jdbcClient.sql(sql)
                .param("companyId", companyId)
                .param("userId", userId)
                .param("roleCode", roleCode)
                .param("scopeOrgId", scopeOrgId, Types.BIGINT)
                .param("employeeId", employeeId, Types.BIGINT)
                .param("extraJson", extraPermissionsJson)
                .param("enabled", enabled)
                .param("assignedBy", assignedBy)
                .query(Long.class).single();
    }

    public int updateRole(long companyId, long id, String roleCode, Long scopeOrgId, Long employeeId,
                          String extraPermissionsJson, boolean enabled, long expectedVersion) {
        String sql = """
                UPDATE talent_svc.talent_member_roles
                SET role_code = :roleCode, scope_org_id = :scopeOrgId, employee_id = :employeeId,
                    extra_permissions = CAST(:extraJson AS jsonb), enabled = :enabled, updated_at = now()
                WHERE company_id = :companyId AND id = :id AND (xmin::text::bigint) = :expectedVersion
                """;
        return jdbcClient.sql(sql)
                .param("roleCode", roleCode)
                .param("scopeOrgId", scopeOrgId, Types.BIGINT)
                .param("employeeId", employeeId, Types.BIGINT)
                .param("extraJson", extraPermissionsJson)
                .param("enabled", enabled)
                .param("companyId", companyId)
                .param("id", id)
                .param("expectedVersion", expectedVersion)
                .update();
    }

    public int softDeleteRole(long companyId, long id, long expectedVersion) {
        String sql = """
                UPDATE talent_svc.talent_member_roles
                SET enabled = FALSE, updated_at = now()
                WHERE company_id = :companyId AND id = :id AND enabled = TRUE AND (xmin::text::bigint) = :expectedVersion
                """;
        return jdbcClient.sql(sql)
                .param("companyId", companyId).param("id", id).param("expectedVersion", expectedVersion)
                .update();
    }

    public long countOtherOwnerHrManagerRoles(long companyId, long ownerUserId, long excludeRoleId) {
        return jdbcClient.sql("""
                        SELECT COUNT(*) FROM talent_svc.talent_member_roles
                        WHERE company_id = :companyId AND user_id = :ownerUserId AND role_code = 'HR_MANAGER'
                          AND enabled = TRUE AND id <> :excludeId
                        """)
                .param("companyId", companyId)
                .param("ownerUserId", ownerUserId)
                .param("excludeId", excludeRoleId)
                .query(Long.class).single();
    }

    public Optional<EmployeeRow> findEmployeeForUpdate(long companyId, long employeeId) {
        String sql = """
                SELECT id, bound_user_id, org_id, position_id FROM talent_svc.talent_employees
                WHERE company_id = :companyId AND id = :id FOR UPDATE
                """;
        return jdbcClient.sql(sql)
                .param("companyId", companyId).param("id", employeeId)
                .query((rs, rowNum) -> new EmployeeRow(rs.getLong("id"), (Long) rs.getObject("bound_user_id"),
                        rs.getLong("org_id"), rs.getLong("position_id")))
                .optional();
    }

    public boolean hasOtherEmployeeBoundToUser(long companyId, long userId, long excludeEmployeeId) {
        Boolean exists = jdbcClient.sql("""
                        SELECT EXISTS (SELECT 1 FROM talent_svc.talent_employees
                          WHERE company_id = :companyId AND bound_user_id = :userId AND id <> :excludeEmployeeId)
                        """)
                .param("companyId", companyId)
                .param("userId", userId)
                .param("excludeEmployeeId", excludeEmployeeId)
                .query(Boolean.class).single();
        return Boolean.TRUE.equals(exists);
    }

    public int bindEmployee(long companyId, long employeeId, long userId) {
        return jdbcClient.sql("""
                        UPDATE talent_svc.talent_employees
                        SET bound_user_id = :userId, updated_at = now()
                        WHERE company_id = :companyId AND id = :employeeId
                          AND (bound_user_id IS NULL OR bound_user_id = :userId)
                        """)
                .param("companyId", companyId).param("employeeId", employeeId).param("userId", userId)
                .update();
    }

    public List<AuditRow> findAuditEvents(long companyId, String action, String targetType, String targetId,
                                         int offset, int limit) {
        AuditFilterSql fs = auditFilter(companyId, action, targetType, targetId);
        Map<String, Object> params = new HashMap<>(fs.params());
        params.put("limit", limit);
        params.put("offset", offset);
        String sql = """
                SELECT id, actor_user_id, actor_type, action, target_type, target_id, summary,
                       before_after::text AS before_after, trace_id, created_at
                FROM talent_svc.talent_audit_events
                """ + fs.where() + " ORDER BY created_at DESC, id DESC LIMIT :limit OFFSET :offset";
        return bind(sql, params).query(this::mapAudit).list();
    }

    public long countAuditEvents(long companyId, String action, String targetType, String targetId) {
        AuditFilterSql fs = auditFilter(companyId, action, targetType, targetId);
        return bind("SELECT COUNT(*) FROM talent_svc.talent_audit_events" + fs.where(), fs.params())
                .query(Long.class).single();
    }

    private record AuditFilterSql(String where, Map<String, Object> params) {
    }

    private AuditFilterSql auditFilter(long companyId, String action, String targetType, String targetId) {
        StringBuilder where = new StringBuilder(" WHERE company_id = :companyId ");
        Map<String, Object> params = new HashMap<>();
        params.put("companyId", companyId);
        if (action != null && !action.isBlank()) {
            where.append(" AND action = :action ");
            params.put("action", action.trim());
        }
        if (targetType != null && !targetType.isBlank()) {
            where.append(" AND target_type = :targetType ");
            params.put("targetType", targetType.trim());
        }
        if (targetId != null && !targetId.isBlank()) {
            where.append(" AND target_id = :targetId ");
            params.put("targetId", targetId.trim());
        }
        return new AuditFilterSql(where.toString(), params);
    }

    private JdbcClient.StatementSpec bind(String sql, Map<String, Object> params) {
        JdbcClient.StatementSpec spec = jdbcClient.sql(sql);
        for (Map.Entry<String, Object> entry : params.entrySet()) {
            spec = spec.param(entry.getKey(), entry.getValue());
        }
        return spec;
    }

    private MemberRoleRow mapMemberRole(ResultSet rs, int rowNum) throws SQLException {
        return new MemberRoleRow(rs.getLong("id"), rs.getLong("user_id"), rs.getString("role_code"),
                (Long) rs.getObject("scope_org_id"), (Long) rs.getObject("employee_id"),
                parseStringList(rs.getString("extra_permissions")), rs.getBoolean("enabled"),
                rs.getLong("row_version"), rs.getString("scope_org_name"), rs.getString("employee_no"),
                rs.getString("phone"), rs.getString("nickname"));
    }

    private AuditRow mapAudit(ResultSet rs, int rowNum) throws SQLException {
        OffsetDateTime created = rs.getObject("created_at", OffsetDateTime.class);
        return new AuditRow(rs.getLong("id"), (Long) rs.getObject("actor_user_id"), rs.getString("actor_type"),
                rs.getString("action"), rs.getString("target_type"), rs.getString("target_id"),
                rs.getString("summary"), rs.getString("before_after"), rs.getString("trace_id"),
                created == null ? null : created.toString());
    }

    private List<String> parseStringList(String json) {
        if (json == null || json.isBlank()) return List.of();
        try {
            List<String> list = objectMapper.readValue(json, new TypeReference<List<String>>() { });
            return list == null ? List.of() : list;
        } catch (Exception ex) {
            return List.of();
        }
    }

    public static Map<String, Object> rowToMap(MemberRoleRow row, String maskedPhone) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("id", row.id());
        map.put("userId", row.userId());
        map.put("phoneMasked", maskedPhone);
        map.put("nickname", row.nickname());
        map.put("roleCode", row.roleCode());
        map.put("scopeOrgId", row.scopeOrgId());
        map.put("scopeOrgName", row.scopeOrgName());
        map.put("employeeId", row.employeeId());
        map.put("employeeNo", row.employeeNo());
        map.put("extraPermissions", row.extraPermissions());
        map.put("enabled", row.enabled());
        map.put("version", row.version());
        return map;
    }
}
