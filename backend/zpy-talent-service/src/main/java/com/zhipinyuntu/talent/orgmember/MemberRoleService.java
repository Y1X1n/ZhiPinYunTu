package com.zhipinyuntu.talent.orgmember;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.zhipinyuntu.common.error.BizException;
import com.zhipinyuntu.common.error.CommonErrorCode;
import com.zhipinyuntu.common.result.PageResult;
import com.zhipinyuntu.talent.audit.TalentAuditService;
import com.zhipinyuntu.talent.auth.TalentAccessGuard;
import com.zhipinyuntu.talent.auth.TalentContext;
import com.zhipinyuntu.talent.auth.TalentPermissionCatalog;
import com.zhipinyuntu.talent.error.TalentErrorCode;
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
public class MemberRoleService {

    private static final Set<String> ROLE_CODES = Set.of("HR_MANAGER", "BIZ_MANAGER", "INTERVIEWER", "REVIEWER");

    private final OrgMemberRepository repository;
    private final TalentAccessGuard guard;
    private final TalentAuditService auditService;
    private final ObjectMapper objectMapper;

    public MemberRoleService(OrgMemberRepository repository, TalentAccessGuard guard,
                             TalentAuditService auditService, ObjectMapper objectMapper) {
        this.repository = repository;
        this.guard = guard;
        this.auditService = auditService;
        this.objectMapper = objectMapper;
    }

    public PageResult<Map<String, Object>> listMembers(String keyword, String roleCode, Boolean enabled,
                                                       Integer page, Integer pageSize) {
        TalentContext ctx = guard.require(TalentPermissionCatalog.TALENT_MEMBER_MANAGE);
        String normalizedRole = roleCode == null || roleCode.isBlank() ? null : roleCode.trim();
        if (normalizedRole != null && !ROLE_CODES.contains(normalizedRole)) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "roleCode 不合法");
        }
        int p = PageResult.clampPage(page == null ? 1 : page);
        int size = PageResult.clampPageSize(pageSize == null ? 20 : pageSize, 20);
        OrgMemberRepository.MemberFilter filter =
                new OrgMemberRepository.MemberFilter(keyword, normalizedRole, enabled);
        long total = repository.countMemberRoles(ctx.companyId(), filter);
        List<Map<String, Object>> items = total == 0 ? List.of()
                : repository.findMemberRoles(ctx.companyId(), filter, (p - 1) * size, size)
                .stream().map(row -> OrgMemberRepository.rowToMap(row, maskPhone(row.phone())))
                .toList();
        return PageResult.of(total, p, size, items);
    }

    @Transactional
    public Map<String, Object> createRole(Map<String, Object> body) {
        TalentContext ctx = guard.require(TalentPermissionCatalog.TALENT_MEMBER_MANAGE);
        Map<String, Object> safeBody = body == null ? Map.of() : body;
        repository.lockAdvisory("talent-member-role:" + ctx.companyId());

        Long userId = toLongOrNull(safeBody.get("userId"));
        if (userId == null || userId <= 0) {
            throw new BizException(CommonErrorCode.PARAM_MISSING, "userId 必填且必须为正整数");
        }
        String roleCode = text(safeBody.get("roleCode"));
        if (roleCode == null || roleCode.isBlank()) {
            throw new BizException(CommonErrorCode.PARAM_MISSING, "roleCode 必填");
        }
        roleCode = roleCode.trim();
        validateRoleCode(roleCode);

        if (!repository.isCompanyMember(ctx.companyId(), userId)) {
            throw new BizException(CommonErrorCode.FORBIDDEN, "目标用户不属于本企业成员或企业 owner");
        }

        Long scopeOrgId = toLongOrNull(safeBody.get("scopeOrgId"));
        Long employeeId = toLongOrNull(safeBody.get("employeeId"));
        List<String> extraPermissions = safeBody.get("extraPermissions") == null
                ? List.of() : parsePermissions(safeBody.get("extraPermissions"));
        boolean enabled = safeBody.containsKey("enabled") && safeBody.get("enabled") != null
                ? toBoolean(safeBody.get("enabled")) : true;

        validateScope(ctx.companyId(), roleCode, scopeOrgId);

        OrgMemberRepository.MemberRoleRow existing = repository.findRoleByNaturalKey(
                ctx.companyId(), userId, roleCode, scopeOrgId, true).orElse(null);
        protectLastOwnerAdmin(ctx.companyId(), existing, roleCode, enabled);

        bindEmployeeIfNeeded(ctx.companyId(), userId, employeeId);
        String extraJson = writeJson(extraPermissions);

        long roleId;
        if (existing != null) {
            int updated = repository.updateRole(ctx.companyId(), existing.id(), roleCode, scopeOrgId, employeeId,
                    extraJson, enabled, existing.version());
            if (updated != 1) {
                throw new BizException(CommonErrorCode.CONCURRENT_CONFLICT);
            }
            roleId = existing.id();
            auditService.record(ctx.companyId(), "MEMBER_ROLE_UPDATE", "MEMBER_ROLE", String.valueOf(roleId),
                    "指派/复用成员角色 " + roleCode + " userId=" + userId);
        } else {
            try {
                roleId = repository.insertRole(ctx.companyId(), userId, roleCode, scopeOrgId, employeeId,
                        extraJson, enabled, ctx.userId());
            } catch (DuplicateKeyException ex) {
                throw new BizException(CommonErrorCode.CONCURRENT_CONFLICT, "成员角色已被并发创建，请刷新重试");
            }
            auditService.record(ctx.companyId(), "MEMBER_ROLE_CREATE", "MEMBER_ROLE", String.valueOf(roleId),
                    "新增成员角色 " + roleCode + " userId=" + userId);
        }
        return toRowMap(requireRow(ctx.companyId(), roleId));
    }

    @Transactional
    public Map<String, Object> updateRole(long id, Map<String, Object> body) {
        TalentContext ctx = guard.require(TalentPermissionCatalog.TALENT_MEMBER_MANAGE);
        Map<String, Object> safeBody = body == null ? Map.of() : body;
        repository.lockAdvisory("talent-member-role:" + ctx.companyId());

        OrgMemberRepository.MemberRoleRow current = requireRow(ctx.companyId(), id);
        Long expectedVersion = expectedVersion(safeBody);
        if (expectedVersion == null) {
            throw new BizException(CommonErrorCode.PARAM_MISSING, "expectedVersion 必填");
        }
        if (expectedVersion != current.version()) {
            throw new BizException(CommonErrorCode.CONCURRENT_CONFLICT);
        }

        String roleCode = safeBody.containsKey("roleCode") ? text(safeBody.get("roleCode")) : current.roleCode();
        validateRoleCode(roleCode);
        if (safeBody.containsKey("userId") && toLongOrNull(safeBody.get("userId")) != null
                && toLongOrNull(safeBody.get("userId")) != current.userId()) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "成员角色的 userId 不可通过 PUT 修改");
        }
        Long scopeOrgId = safeBody.containsKey("scopeOrgId")
                ? toLongOrNull(safeBody.get("scopeOrgId")) : current.scopeOrgId();
        Long employeeId = safeBody.containsKey("employeeId")
                ? toLongOrNull(safeBody.get("employeeId")) : current.employeeId();
        List<String> extraPermissions = safeBody.containsKey("extraPermissions")
                && safeBody.get("extraPermissions") != null
                ? parsePermissions(safeBody.get("extraPermissions")) : current.extraPermissions();
        boolean enabled = safeBody.containsKey("enabled") && safeBody.get("enabled") != null
                ? toBoolean(safeBody.get("enabled")) : current.enabled();

        validateScope(ctx.companyId(), roleCode, scopeOrgId);
        protectLastOwnerAdmin(ctx.companyId(), current, roleCode, enabled);
        bindEmployeeIfNeeded(ctx.companyId(), current.userId(), employeeId);

        int updated = repository.updateRole(ctx.companyId(), id, roleCode, scopeOrgId, employeeId,
                writeJson(extraPermissions), enabled, expectedVersion);
        if (updated != 1) {
            throw new BizException(CommonErrorCode.CONCURRENT_CONFLICT);
        }
        auditService.record(ctx.companyId(), "MEMBER_ROLE_UPDATE", "MEMBER_ROLE", String.valueOf(id),
                "更新成员角色 " + roleCode + " enabled=" + enabled);
        return toRowMap(requireRow(ctx.companyId(), id));
    }

    @Transactional
    public Map<String, Object> deleteRole(long id, Long expectedVersion) {
        TalentContext ctx = guard.require(TalentPermissionCatalog.TALENT_MEMBER_MANAGE);
        if (expectedVersion == null) {
            throw new BizException(CommonErrorCode.PARAM_MISSING, "expectedVersion 必填");
        }
        repository.lockAdvisory("talent-member-role:" + ctx.companyId());
        OrgMemberRepository.MemberRoleRow current = requireRow(ctx.companyId(), id);
        if (expectedVersion != current.version()) {
            throw new BizException(CommonErrorCode.CONCURRENT_CONFLICT);
        }
        Map<String, Object> result = new LinkedHashMap<>();
        if (!current.enabled()) {
            result.put("removed", true);
            return result;
        }
        protectLastOwnerAdmin(ctx.companyId(), current, current.roleCode(), false);
        int updated = repository.softDeleteRole(ctx.companyId(), id, expectedVersion);
        if (updated != 1) {
            throw new BizException(CommonErrorCode.CONCURRENT_CONFLICT);
        }
        auditService.record(ctx.companyId(), "MEMBER_ROLE_DELETE", "MEMBER_ROLE", String.valueOf(id),
                "软停用成员角色 " + current.roleCode() + " id=" + id);
        result.put("removed", true);
        return result;
    }

    private void bindEmployeeIfNeeded(long companyId, long userId, Long employeeId) {
        if (employeeId == null) {
            // 保守保留既有 bound_user_id，不因角色 employeeId 置空而清空员工主档。
            return;
        }
        OrgMemberRepository.EmployeeRow employee = repository.findEmployeeForUpdate(companyId, employeeId)
                .orElseThrow(() -> new BizException(CommonErrorCode.PARAM_INVALID,
                        "employeeId 不存在或不属于本企业: " + employeeId));
        if (employee.boundUserId() != null && employee.boundUserId() != userId) {
            throw new BizException(TalentErrorCode.TALENT_EMPLOYEE_BINDING_CONFLICT,
                    "员工档案 id=" + employeeId + " 已绑定其他登录账号");
        }
        if (repository.hasOtherEmployeeBoundToUser(companyId, userId, employeeId)) {
            throw new BizException(TalentErrorCode.TALENT_EMPLOYEE_BINDING_CONFLICT,
                    "该登录账号已绑定其他员工档案，请先核对绑定关系");
        }
        if (employee.boundUserId() == null
                && repository.bindEmployee(companyId, employeeId, userId) != 1) {
            throw new BizException(TalentErrorCode.TALENT_EMPLOYEE_BINDING_CONFLICT,
                    "员工档案绑定发生并发冲突，请重试");
        }
    }

    private void protectLastOwnerAdmin(long companyId, OrgMemberRepository.MemberRoleRow current,
                                      String newRoleCode, boolean newEnabled) {
        if (current == null || !current.enabled() || !"HR_MANAGER".equals(current.roleCode())) {
            return;
        }
        if (newEnabled && "HR_MANAGER".equals(newRoleCode)) {
            return;
        }
        Long ownerUserId = repository.findOwnerUserId(companyId);
        if (ownerUserId == null || current.userId() != ownerUserId) {
            return;
        }
        long remaining = repository.countOtherOwnerHrManagerRoles(companyId, ownerUserId, current.id());
        if (remaining <= 0) {
            throw new BizException(TalentErrorCode.TALENT_LAST_ADMIN_PROTECTED,
                    "不能停用或移除最后一位企业 owner 的 HR_MANAGER 角色");
        }
    }

    private void validateScope(long companyId, String roleCode, Long scopeOrgId) {
        validateRoleCode(roleCode);
        if ("BIZ_MANAGER".equals(roleCode) && scopeOrgId == null) {
            throw new BizException(TalentErrorCode.TALENT_ROLE_SCOPE_INVALID,
                    "BIZ_MANAGER 业务管理者必须指定管辖部门 scopeOrgId");
        }
        if (scopeOrgId != null && !repository.orgExists(companyId, scopeOrgId)) {
            throw new BizException(TalentErrorCode.TALENT_ROLE_SCOPE_INVALID,
                    "scopeOrgId 不属于本企业组织: " + scopeOrgId);
        }
    }

    private void validateRoleCode(String roleCode) {
        if (roleCode == null || !ROLE_CODES.contains(roleCode)) {
            throw new BizException(CommonErrorCode.PARAM_INVALID,
                    "roleCode 仅允许 HR_MANAGER/BIZ_MANAGER/INTERVIEWER/REVIEWER");
        }
    }

    private List<String> parsePermissions(Object raw) {
        if (!(raw instanceof List<?> list)) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "extraPermissions 必须为权限编码数组");
        }
        Set<String> distinct = new LinkedHashSet<>();
        for (Object element : list) {
            if (!(element instanceof String code) || !TalentPermissionCatalog.isValidPermission(code)) {
                throw new BizException(CommonErrorCode.PARAM_INVALID,
                        "非法权限点 extraPermissions 元素: " + element + "（仅允许目录内 23 个权限点）");
            }
            distinct.add(code);
        }
        return new ArrayList<>(distinct);
    }

    private OrgMemberRepository.MemberRoleRow requireRow(long companyId, long id) {
        return repository.findRoleById(companyId, id, false)
                .orElseThrow(() -> new BizException(CommonErrorCode.PARAM_INVALID, "成员角色记录不存在: " + id));
    }

    private Map<String, Object> toRowMap(OrgMemberRepository.MemberRoleRow row) {
        return OrgMemberRepository.rowToMap(row, maskPhone(row.phone()));
    }

    static String maskPhone(String phone) {
        if (phone == null || phone.isBlank()) {
            return null;
        }
        String digits = phone.trim();
        if (digits.length() >= 11) {
            return digits.substring(0, 3) + "****" + digits.substring(digits.length() - 4);
        }
        if (digits.length() >= 7) {
            return digits.substring(0, 3) + "****" + digits.substring(digits.length() - 2);
        }
        return "******";
    }

    private String writeJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (Exception ex) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "extraPermissions 序列化失败");
        }
    }

    private static Long expectedVersion(Map<String, Object> body) {
        Object raw = body.get("expectedVersion");
        if (raw == null) {
            raw = body.get("version");
        }
        return toLongOrNull(raw);
    }

    private static Long toLongOrNull(Object raw) {
        if (raw == null) return null;
        if (raw instanceof Number n) return n.longValue();
        String text = String.valueOf(raw).trim();
        if (text.isEmpty()) return null;
        try {
            return Long.parseLong(text);
        } catch (NumberFormatException ex) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "整数参数格式错误: " + text);
        }
    }

    private static boolean toBoolean(Object raw) {
        if (raw instanceof Boolean b) return b;
        if (raw instanceof Number n) return n.intValue() != 0;
        if (raw != null) {
            String s = String.valueOf(raw).trim();
            if ("true".equalsIgnoreCase(s)) return true;
            if ("false".equalsIgnoreCase(s)) return false;
        }
        throw new BizException(CommonErrorCode.PARAM_INVALID, "布尔参数格式错误");
    }

    private static String text(Object raw) {
        return raw == null ? null : String.valueOf(raw);
    }
}
