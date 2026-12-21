package com.zhipinyuntu.user.service;

import com.zhipinyuntu.common.auth.PasswordHasher;
import com.zhipinyuntu.common.error.BizException;
import com.zhipinyuntu.common.error.CommonErrorCode;
import com.zhipinyuntu.common.result.PageResult;
import com.zhipinyuntu.user.domain.AdminPermissionCatalog;
import com.zhipinyuntu.user.domain.AdminPermissionCatalog.AdminPermissionItem;
import com.zhipinyuntu.user.domain.AdminRole;
import com.zhipinyuntu.user.domain.User;
import com.zhipinyuntu.user.domain.UserRole;
import com.zhipinyuntu.user.domain.UserStatus;
import com.zhipinyuntu.user.dto.AdminAccountItem;
import com.zhipinyuntu.user.dto.AdminMeResponse;
import com.zhipinyuntu.user.dto.AdminRoleItem;
import com.zhipinyuntu.user.dto.CreateAdminRequest;
import com.zhipinyuntu.user.dto.CreateAdminRoleRequest;
import com.zhipinyuntu.user.dto.ResetAdminPasswordRequest;
import com.zhipinyuntu.user.dto.UpdateAdminAccountRoleRequest;
import com.zhipinyuntu.user.dto.UpdateAdminRoleRequest;
import com.zhipinyuntu.user.error.UserErrorCode;
import com.zhipinyuntu.user.repository.AdminRoleRepository;
import com.zhipinyuntu.user.repository.UserRepository;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * 管理员账号与角色业务（ADM-USR-02 / ADM-USR-03，M7_CONTRACTS §1）。
 *
 * <p>角色：内置 SUPER_ADMIN 完全不可改删（21004）；AUDITOR / OPERATOR 可改名称/描述/权限但 code 不可改且不可删除；
 * 自定义角色 permissions 非空、去重、仅可取目录内 10 个权限点且不含 {@code *}；被管理员引用的角色不可删除（21005）。</p>
 *
 * <p>管理员保护：不可操作自身、不可操作 SUPER_ADMIN 账号（21006）；SUPER_ADMIN 账号仅本人可重置自己密码；
 * 同状态 / 同角色幂等返回。</p>
 *
 * @author zhipinyuntu
 */
@Service
public class AdminAccountService {

    private static final int DEFAULT_PAGE_SIZE = 10;
    private static final Pattern ROLE_CODE_PATTERN = Pattern.compile("^[A-Z][A-Z0-9_]{1,29}$");
    private static final Pattern PHONE_PATTERN = Pattern.compile("^1[3-9]\\d{9}$");
    private static final int PASSWORD_MIN = 8;
    private static final int PASSWORD_MAX = 64;
    private static final int NAME_MAX = 50;
    private static final int DESCRIPTION_MAX = 200;
    private static final int NICKNAME_MAX = 64;
    private static final Set<String> PERMISSION_CODES = Set.copyOf(AdminPermissionCatalog.PERMISSION_CODES);

    private final UserRepository userRepository;
    private final AdminRoleRepository adminRoleRepository;
    private final PasswordHasher passwordHasher;
    private final AdminAuditService adminAuditService;

    public AdminAccountService(UserRepository userRepository, AdminRoleRepository adminRoleRepository,
                               PasswordHasher passwordHasher, AdminAuditService adminAuditService) {
        this.userRepository = userRepository;
        this.adminRoleRepository = adminRoleRepository;
        this.passwordHasher = passwordHasher;
        this.adminAuditService = adminAuditService;
    }

    // ------------------------------------------------------------------ 当前管理员 / 权限点目录

    /**
     * 当前管理员信息（GET /api/user/admin/me）：无角色兜底 {@code permissions = ["*"]}。
     */
    @Transactional(readOnly = true)
    public AdminMeResponse me(long uid) {
        User user = userRepository.findById(uid)
                .orElseThrow(() -> new BizException(CommonErrorCode.UNAUTHENTICATED));
        AdminRole role = user.adminRoleId() == null
                ? null
                : adminRoleRepository.findById(user.adminRoleId()).orElse(null);
        if (role == null) {
            return new AdminMeResponse(user.id(), user.phone(), user.nickname(), user.status(),
                    null, null, null, false, List.of(AdminPermissionCatalog.ALL));
        }
        return new AdminMeResponse(user.id(), user.phone(), user.nickname(), user.status(),
                role.id(), role.code(), role.name(), role.builtin(), role.permissions());
    }

    /**
     * 权限点目录（GET /api/user/admin/roles/permissions）：顺序同 M7_CONTRACTS §0.1。
     */
    public List<AdminPermissionItem> listPermissions() {
        return AdminPermissionCatalog.PERMISSIONS;
    }

    // ------------------------------------------------------------------ 角色

    /**
     * 角色列表：排序 builtin DESC, id ASC；userCount=引用该角色的 ADMIN 数。
     */
    @Transactional(readOnly = true)
    public List<AdminRoleItem> listRoles() {
        List<AdminRole> roles = new ArrayList<>(adminRoleRepository.findAll());
        roles.sort(Comparator.comparing(AdminRole::builtin).reversed().thenComparingLong(AdminRole::id));
        Map<Long, Long> counts = userRepository.countByRoleGroup();
        return roles.stream()
                .map(role -> AdminRoleItem.from(role, counts.getOrDefault(role.id(), 0L)))
                .toList();
    }

    /**
     * 新建自定义角色（builtin=false）：code 非法 / name 空或超长 / permissions 空或含非法项或含 {@code *} → 10002；
     * code 重复 → 21003。
     */
    @Transactional
    public AdminRoleItem createRole(long operatorUid, CreateAdminRoleRequest request) {
        String code = request.code() == null ? "" : request.code().trim();
        if (!ROLE_CODE_PATTERN.matcher(code).matches()) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "角色编码格式不正确");
        }
        String name = requireRoleName(request.name());
        String description = normalizeDescription(request.description());
        List<String> permissions = validatePermissions(request.permissions());
        if (adminRoleRepository.findByCode(code).isPresent()) {
            throw new BizException(UserErrorCode.ADMIN_ROLE_CODE_EXISTS);
        }
        AdminRole created;
        try {
            created = adminRoleRepository.insert(code, name, description, permissions);
        } catch (DuplicateKeyException ex) {
            throw new BizException(UserErrorCode.ADMIN_ROLE_CODE_EXISTS);
        }
        adminAuditService.record(operatorUid, AdminAuditService.ACTION_ROLE_CREATED, created.id(),
                "code=" + created.code() + ", name=" + created.name());
        return AdminRoleItem.from(created, 0L);
    }

    /**
     * 修改角色（部分更新，code 不可改）：不存在 21002；SUPER_ADMIN → 21004；权限校验同新建。
     */
    @Transactional
    public AdminRoleItem updateRole(long operatorUid, long id, UpdateAdminRoleRequest request) {
        AdminRole role = adminRoleRepository.findById(id)
                .orElseThrow(() -> new BizException(UserErrorCode.ADMIN_ROLE_NOT_FOUND));
        if (role.isSuperAdmin()) {
            throw new BizException(UserErrorCode.ADMIN_ROLE_BUILTIN);
        }
        String name = request.name() != null ? requireRoleName(request.name()) : role.name();
        String description = request.description() != null
                ? normalizeDescription(request.description())
                : role.description();
        List<String> permissions = request.permissions() != null
                ? validatePermissions(request.permissions())
                : role.permissions();
        AdminRole updated = adminRoleRepository.update(id, name, description, permissions)
                .orElseThrow(() -> new BizException(UserErrorCode.ADMIN_ROLE_NOT_FOUND));
        adminAuditService.record(operatorUid, AdminAuditService.ACTION_ROLE_UPDATED, id,
                "code=" + updated.code() + ", name=" + updated.name());
        return AdminRoleItem.from(updated, userRepository.countByRole(id));
    }

    /**
     * 删除角色：不存在 21002；builtin → 21004；仍有管理员引用 → 21005。
     */
    @Transactional
    public void deleteRole(long operatorUid, long id) {
        AdminRole role = adminRoleRepository.findById(id)
                .orElseThrow(() -> new BizException(UserErrorCode.ADMIN_ROLE_NOT_FOUND));
        if (role.builtin()) {
            throw new BizException(UserErrorCode.ADMIN_ROLE_BUILTIN);
        }
        if (userRepository.countByRole(id) > 0) {
            throw new BizException(UserErrorCode.ADMIN_ROLE_IN_USE);
        }
        try {
            adminRoleRepository.delete(id);
        } catch (DataIntegrityViolationException ex) {
            // 并发下刚被绑定管理员：外键约束兜底
            throw new BizException(UserErrorCode.ADMIN_ROLE_IN_USE);
        }
        adminAuditService.record(operatorUid, AdminAuditService.ACTION_ROLE_DELETED, id,
                "code=" + role.code() + ", name=" + role.name());
    }

    // ------------------------------------------------------------------ 管理员账号

    /**
     * 管理员分页列表（仅 role=ADMIN；created_at DESC, id DESC）：status / roleId 非法值 10002；
     * keyword 对 phone / nickname ILIKE；pageSize 默认 10 最大 100。
     */
    @Transactional(readOnly = true)
    public PageResult<AdminAccountItem> listAdmins(String keyword, String statusParam, Long roleIdParam,
                                                   int pageParam, int pageSizeParam) {
        String status = normalizeStatusFilter(statusParam);
        Long roleId = normalizeRoleIdFilter(roleIdParam);
        String keywordPattern = AdminUserService.toLikePattern(keyword);
        int page = PageResult.clampPage(pageParam);
        int pageSize = PageResult.clampPageSize(pageSizeParam, DEFAULT_PAGE_SIZE);

        long total = userRepository.countAdmins(status, roleId, keywordPattern);
        if (total == 0) {
            return PageResult.of(0, page, pageSize, List.of());
        }
        Map<Long, AdminRole> roleMap = roleMap();
        List<AdminAccountItem> items = userRepository
                .findAdmins(status, roleId, keywordPattern, pageSize, (long) (page - 1) * pageSize)
                .stream()
                .map(user -> AdminAccountItem.from(user, roleMap.get(user.adminRoleId())))
                .toList();
        return PageResult.of(total, page, pageSize, items);
    }

    /**
     * 新建管理员：手机号 / 密码 / 昵称 / roleId 校验 10002；角色不存在 21002；手机号已存在 20006；
     * 创建 role=ADMIN、status=ACTIVE 并绑定角色。
     */
    @Transactional
    public AdminAccountItem createAdmin(long operatorUid, CreateAdminRequest request) {
        String phone = request.phone() == null ? "" : request.phone().trim();
        if (!PHONE_PATTERN.matcher(phone).matches()) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "手机号格式不正确");
        }
        String password = request.password();
        if (password == null || password.length() < PASSWORD_MIN || password.length() > PASSWORD_MAX) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "密码长度需为 8-64 位");
        }
        String nickname = normalizeNickname(request.nickname());
        if (request.roleId() == null) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "角色不能为空");
        }
        AdminRole role = adminRoleRepository.findById(request.roleId())
                .orElseThrow(() -> new BizException(UserErrorCode.ADMIN_ROLE_NOT_FOUND));
        if (userRepository.existsByPhone(phone)) {
            throw new BizException(CommonErrorCode.PHONE_ALREADY_REGISTERED);
        }
        long id;
        try {
            id = userRepository.insert(phone, passwordHasher.hash(password), nickname, null,
                    UserRole.ADMIN.name(), UserStatus.ACTIVE.name(), role.id());
        } catch (DuplicateKeyException ex) {
            throw new BizException(CommonErrorCode.PHONE_ALREADY_REGISTERED);
        }
        User created = userRepository.findById(id)
                .orElseThrow(() -> new BizException(CommonErrorCode.INTERNAL_ERROR));
        adminAuditService.record(operatorUid, AdminAuditService.ACTION_ADMIN_CREATED, id,
                "phone=" + phone + ", role=" + role.code());
        return AdminAccountItem.from(created, role);
    }

    /**
     * 修改管理员状态：目标不存在或非 ADMIN → 21001；自身 / SUPER_ADMIN 账号 → 21006；同状态幂等返回。
     */
    @Transactional
    public AdminAccountItem updateAdminStatus(long operatorUid, long targetId, String statusParam) {
        String status = requireStatus(statusParam);
        User target = requireAdminTarget(targetId);
        if (target.id() == operatorUid) {
            throw new BizException(UserErrorCode.ADMIN_ACCOUNT_PROTECTED);
        }
        AdminRole currentRole = findRole(target.adminRoleId());
        if (isSuperAdmin(currentRole)) {
            throw new BizException(UserErrorCode.ADMIN_ACCOUNT_PROTECTED);
        }
        if (status.equals(target.status())) {
            return AdminAccountItem.from(target, currentRole);
        }
        userRepository.updateStatus(targetId, status);
        adminAuditService.record(operatorUid, AdminAuditService.ACTION_ADMIN_STATUS, targetId,
                "status: " + target.status() + " → " + status);
        User updated = userRepository.findById(targetId)
                .orElseThrow(() -> new BizException(UserErrorCode.USER_NOT_FOUND));
        return AdminAccountItem.from(updated, currentRole);
    }

    /**
     * 修改管理员角色：目标不存在或非 ADMIN → 21001；角色不存在 21002；自身 / SUPER_ADMIN 账号 → 21006；
     * 与当前角色相同幂等返回。
     */
    @Transactional
    public AdminAccountItem updateAdminRole(long operatorUid, long targetId,
                                            UpdateAdminAccountRoleRequest request) {
        if (request.roleId() == null) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "角色不能为空");
        }
        User target = requireAdminTarget(targetId);
        AdminRole newRole = adminRoleRepository.findById(request.roleId())
                .orElseThrow(() -> new BizException(UserErrorCode.ADMIN_ROLE_NOT_FOUND));
        if (target.id() == operatorUid) {
            throw new BizException(UserErrorCode.ADMIN_ACCOUNT_PROTECTED);
        }
        AdminRole currentRole = findRole(target.adminRoleId());
        if (isSuperAdmin(currentRole)) {
            throw new BizException(UserErrorCode.ADMIN_ACCOUNT_PROTECTED);
        }
        if (target.adminRoleId() != null && newRole.id() == target.adminRoleId()) {
            return AdminAccountItem.from(target, newRole);
        }
        userRepository.updateAdminRole(targetId, newRole.id());
        adminAuditService.record(operatorUid, AdminAuditService.ACTION_ADMIN_ROLE_CHANGED, targetId,
                "role: " + (currentRole == null ? "NONE" : currentRole.code()) + " → " + newRole.code());
        User updated = userRepository.findById(targetId)
                .orElseThrow(() -> new BizException(UserErrorCode.USER_NOT_FOUND));
        return AdminAccountItem.from(updated, newRole);
    }

    /**
     * 重置管理员密码：新密码 8-64 位（10002）；目标不存在或非 ADMIN → 21001；
     * SUPER_ADMIN 账号仅本人可重置自己密码，其他管理员重置它 → 21006。
     */
    @Transactional
    public void resetPassword(long operatorUid, long targetId, ResetAdminPasswordRequest request) {
        String newPassword = request.newPassword();
        if (newPassword == null || newPassword.length() < PASSWORD_MIN || newPassword.length() > PASSWORD_MAX) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "新密码长度需为 8-64 位");
        }
        User target = requireAdminTarget(targetId);
        if (target.id() != operatorUid && isSuperAdmin(findRole(target.adminRoleId()))) {
            throw new BizException(UserErrorCode.ADMIN_ACCOUNT_PROTECTED);
        }
        userRepository.updatePasswordHash(targetId, passwordHasher.hash(newPassword));
        adminAuditService.record(operatorUid, AdminAuditService.ACTION_ADMIN_PASSWORD_RESET, targetId, null);
    }

    // ------------------------------------------------------------------ helpers

    private User requireAdminTarget(long targetId) {
        User target = userRepository.findById(targetId)
                .orElseThrow(() -> new BizException(UserErrorCode.USER_NOT_FOUND));
        if (!UserRole.ADMIN.name().equals(target.role())) {
            throw new BizException(UserErrorCode.USER_NOT_FOUND);
        }
        return target;
    }

    private AdminRole findRole(Long roleId) {
        return roleId == null ? null : adminRoleRepository.findById(roleId).orElse(null);
    }

    private Map<Long, AdminRole> roleMap() {
        Map<Long, AdminRole> map = new java.util.HashMap<>();
        for (AdminRole role : adminRoleRepository.findAll()) {
            map.put(role.id(), role);
        }
        return map;
    }

    private static boolean isSuperAdmin(AdminRole role) {
        return role != null && role.isSuperAdmin();
    }

    private static String requireRoleName(String value) {
        String name = value == null ? "" : value.trim();
        if (name.isEmpty() || name.length() > NAME_MAX) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "角色名称长度需为 1-50 个字符");
        }
        return name;
    }

    private static String normalizeDescription(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        if (trimmed.isEmpty()) {
            return null;
        }
        if (trimmed.length() > DESCRIPTION_MAX) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "角色描述不超过 200 个字符");
        }
        return trimmed;
    }

    /**
     * 自定义角色权限校验：非空、去重（保留顺序）、仅可取目录内 10 个权限点，不允许 {@code *}。
     */
    private static List<String> validatePermissions(List<String> permissions) {
        if (permissions == null || permissions.isEmpty()) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "权限不能为空");
        }
        Set<String> deduped = new LinkedHashSet<>();
        for (String permission : permissions) {
            if (permission == null || permission.isBlank()) {
                throw new BizException(CommonErrorCode.PARAM_INVALID, "包含无效的权限点");
            }
            String code = permission.trim();
            if (AdminPermissionCatalog.ALL.equals(code)) {
                throw new BizException(CommonErrorCode.PARAM_INVALID, "自定义角色不允许通配权限");
            }
            if (!PERMISSION_CODES.contains(code)) {
                throw new BizException(CommonErrorCode.PARAM_INVALID, "包含无效的权限点");
            }
            deduped.add(code);
        }
        return List.copyOf(deduped);
    }

    private static String normalizeNickname(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        if (trimmed.length() > NICKNAME_MAX) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "昵称不超过 64 个字符");
        }
        return trimmed.isEmpty() ? null : trimmed;
    }

    private static String normalizeStatusFilter(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        String trimmed = value.trim();
        if (!UserStatus.ACTIVE.name().equals(trimmed) && !UserStatus.DISABLED.name().equals(trimmed)) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "状态参数仅支持 ACTIVE / DISABLED");
        }
        return trimmed;
    }

    private static Long normalizeRoleIdFilter(Long roleId) {
        if (roleId == null) {
            return null;
        }
        if (roleId <= 0) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "角色参数不正确");
        }
        return roleId;
    }

    private static String requireStatus(String value) {
        if (value == null || value.isBlank()) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "状态不能为空");
        }
        String trimmed = value.trim();
        if (!UserStatus.ACTIVE.name().equals(trimmed) && !UserStatus.DISABLED.name().equals(trimmed)) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "状态仅支持 ACTIVE 或 DISABLED");
        }
        return trimmed;
    }
}
