package com.zhipinyuntu.user.service;

import com.zhipinyuntu.common.auth.PasswordHasher;
import com.zhipinyuntu.common.error.BizException;
import com.zhipinyuntu.common.result.PageResult;
import com.zhipinyuntu.user.domain.AdminPermissionCatalog.AdminPermissionItem;
import com.zhipinyuntu.user.domain.AdminRole;
import com.zhipinyuntu.user.domain.User;
import com.zhipinyuntu.user.dto.AdminAccountItem;
import com.zhipinyuntu.user.dto.AdminMeResponse;
import com.zhipinyuntu.user.dto.AdminRoleItem;
import com.zhipinyuntu.user.dto.CreateAdminRequest;
import com.zhipinyuntu.user.dto.CreateAdminRoleRequest;
import com.zhipinyuntu.user.dto.ResetAdminPasswordRequest;
import com.zhipinyuntu.user.dto.UpdateAdminAccountRoleRequest;
import com.zhipinyuntu.user.dto.UpdateAdminRoleRequest;
import com.zhipinyuntu.user.repository.AdminRoleRepository;
import com.zhipinyuntu.user.repository.UserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * AdminAccountService 单测（Mockito 隔离 repository / PasswordHasher）：
 * 当前管理员（无角色兜底 *）、权限点目录、角色 CRUD 与校验（10002 / 21002 / 21003 / 21004 / 21005）、
 * 管理员列表过滤、创建、状态 / 角色变更与保护（21006）、重置密码、幂等行为。
 */
@ExtendWith(MockitoExtension.class)
class AdminAccountServiceTest {

    private static final Instant T0 = Instant.parse("2026-12-21T02:00:00Z");
    private static final long OPERATOR_ID = 1L;

    @Mock
    private UserRepository userRepository;
    @Mock
    private AdminRoleRepository adminRoleRepository;
    @Mock
    private PasswordHasher passwordHasher;
    @Mock
    private AdminAuditService adminAuditService;

    private AdminAccountService service;

    @BeforeEach
    void setUp() {
        service = new AdminAccountService(userRepository, adminRoleRepository, passwordHasher, adminAuditService);
    }

    private static AdminRole role(long id, String code, String name, List<String> permissions, boolean builtin) {
        return new AdminRole(id, code, name, "描述-" + code, permissions, builtin, T0, T0);
    }

    private static User admin(long id, String phone, Long roleId, String status) {
        return new User(id, phone, "$2a$10$hash", "管理员" + id, null, "ADMIN", status, roleId,
                null, null, T0, T0.plusSeconds(60));
    }

    private static User seeker(long id) {
        return new User(id, "13900001111", "$2a$10$hash", "求职者", null, "SEEKER", "ACTIVE", null,
                null, null, T0, T0);
    }

    // ------------------------------------------------------------------ /me

    @Test
    void me_withRole_returnsRoleAndPermissions() {
        when(userRepository.findById(10L)).thenReturn(Optional.of(admin(10L, "13800000010", 2L, "ACTIVE")));
        when(adminRoleRepository.findById(2L))
                .thenReturn(Optional.of(role(2L, "AUDITOR", "审核员", List.of("dashboard:view", "audit:company"), true)));

        AdminMeResponse me = service.me(10L);

        assertThat(me.id()).isEqualTo(10L);
        assertThat(me.phone()).isEqualTo("13800000010");
        assertThat(me.nickname()).isEqualTo("管理员10");
        assertThat(me.status()).isEqualTo("ACTIVE");
        assertThat(me.roleId()).isEqualTo(2L);
        assertThat(me.roleCode()).isEqualTo("AUDITOR");
        assertThat(me.roleName()).isEqualTo("审核员");
        assertThat(me.builtin()).isTrue();
        assertThat(me.permissions()).containsExactly("dashboard:view", "audit:company");
    }

    @Test
    void me_withoutRole_isFailClosedWithEmptyPermissions() {
        when(userRepository.findById(1L)).thenReturn(Optional.of(admin(1L, "13800000000", null, "ACTIVE")));

        AdminMeResponse me = service.me(1L);

        assertThat(me.roleId()).isNull();
        assertThat(me.roleCode()).isNull();
        assertThat(me.roleName()).isNull();
        assertThat(me.builtin()).isFalse();
        // 角色缺失必须 fail-closed：绝不能兜底成 "*" 全权限（否则误删角色即变相提权）
        assertThat(me.permissions()).isEmpty();
        verifyNoInteractions(adminRoleRepository);
    }

    @Test
    void me_roleMissing_isFailClosedWithEmptyPermissions() {
        when(userRepository.findById(1L)).thenReturn(Optional.of(admin(1L, "13800000000", 99L, "ACTIVE")));
        when(adminRoleRepository.findById(99L)).thenReturn(Optional.empty());

        AdminMeResponse me = service.me(1L);

        assertThat(me.roleId()).isNull();
        assertThat(me.roleCode()).isNull();
        // 角色缺失必须 fail-closed：绝不能兜底成 "*" 全权限（否则误删角色即变相提权）
        assertThat(me.permissions()).isEmpty();
    }

    @Test
    void me_userMissing_throws20001() {
        when(userRepository.findById(404L)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.me(404L))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(20001));
    }

    @Test
    void listPermissions_returnsTenCatalogEntriesInOrder() {
        List<AdminPermissionItem> permissions = service.listPermissions();

        assertThat(permissions).hasSize(10);
        assertThat(permissions).extracting(AdminPermissionItem::code).containsExactly(
                "dashboard:view", "analytics:view", "audit:company", "review:content", "report:handle",
                "fair:manage", "user:manage", "admin:manage", "log:view", "system:manage");
        assertThat(permissions.get(0)).isEqualTo(new AdminPermissionItem("dashboard:view", "数据总览", "总览"));
        assertThat(permissions.get(9)).isEqualTo(new AdminPermissionItem("system:manage", "系统配置", "用户与系统"));
    }

    // ------------------------------------------------------------------ 角色列表

    @Test
    void listRoles_sortedBuiltinFirstWithUserCounts() {
        AdminRole superAdmin = role(1L, "SUPER_ADMIN", "超级管理员", List.of("*"), true);
        AdminRole auditor = role(2L, "AUDITOR", "审核员", List.of("dashboard:view"), true);
        AdminRole custom = role(5L, "CUSTOM", "自定义", List.of("log:view"), false);
        when(adminRoleRepository.findAll()).thenReturn(List.of(custom, auditor, superAdmin));
        when(userRepository.countByRoleGroup()).thenReturn(Map.of(1L, 1L, 2L, 3L));

        List<AdminRoleItem> roles = service.listRoles();

        assertThat(roles).extracting(AdminRoleItem::id).containsExactly(1L, 2L, 5L);
        assertThat(roles).extracting(AdminRoleItem::userCount).containsExactly(1L, 3L, 0L);
        assertThat(roles).extracting(AdminRoleItem::builtin).containsExactly(true, true, false);
        assertThat(roles.get(0).permissions()).containsExactly("*");
    }

    // ------------------------------------------------------------------ 角色：新建

    @Test
    void createRole_success_trimsAndDedupesPermissions() {
        CreateAdminRoleRequest request = new CreateAdminRoleRequest(
                " CUSTOM_ROLE ", " 自定义角色 ", " 描述 ", List.of("user:manage", "user:manage", "log:view"));
        when(adminRoleRepository.findByCode("CUSTOM_ROLE")).thenReturn(Optional.empty());
        AdminRole created = new AdminRole(5L, "CUSTOM_ROLE", "自定义角色", "描述",
                List.of("user:manage", "log:view"), false, T0, T0);
        when(adminRoleRepository.insert("CUSTOM_ROLE", "自定义角色", "描述",
                List.of("user:manage", "log:view"))).thenReturn(created);

        AdminRoleItem item = service.createRole(OPERATOR_ID, request);

        assertThat(item.id()).isEqualTo(5L);
        assertThat(item.code()).isEqualTo("CUSTOM_ROLE");
        assertThat(item.name()).isEqualTo("自定义角色");
        assertThat(item.permissions()).containsExactly("user:manage", "log:view");
        assertThat(item.builtin()).isFalse();
        assertThat(item.userCount()).isZero();
    }

    @Test
    void createRole_blankDescription_normalizedToNull() {
        when(adminRoleRepository.findByCode("CUSTOM")).thenReturn(Optional.empty());
        when(adminRoleRepository.insert("CUSTOM", "自定义", null, List.of("log:view")))
                .thenReturn(new AdminRole(5L, "CUSTOM", "自定义", null, List.of("log:view"), false, T0, T0));

        AdminRoleItem item = service.createRole(OPERATOR_ID, 
                new CreateAdminRoleRequest("CUSTOM", "自定义", "   ", List.of("log:view")));

        assertThat(item.description()).isNull();
    }

    @Test
    void createRole_invalidCode_throws10002() {
        for (String code : new String[]{null, "", "lower", "A", "1ABC", "A-B", "A B", "A".repeat(31)}) {
            assertThatThrownBy(() -> service.createRole(OPERATOR_ID, 
                    new CreateAdminRoleRequest(code, "名称", null, List.of("log:view"))))
                    .as("code %s", code)
                    .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(10002));
        }
        verifyNoInteractions(adminRoleRepository);
    }

    @Test
    void createRole_invalidNameOrDescription_throws10002() {
        for (String name : new String[]{null, "", "   ", "名".repeat(51)}) {
            assertThatThrownBy(() -> service.createRole(OPERATOR_ID, 
                    new CreateAdminRoleRequest("CUSTOM", name, null, List.of("log:view"))))
                    .as("name %s", name)
                    .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(10002));
        }
        assertThatThrownBy(() -> service.createRole(OPERATOR_ID, 
                new CreateAdminRoleRequest("CUSTOM", "名称", "描".repeat(201), List.of("log:view"))))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(10002));
        verifyNoInteractions(adminRoleRepository);
    }

    @Test
    void createRole_invalidPermissions_throws10002() {
        List<List<String>> invalid = List.of(
                List.of(),
                List.of("*"),
                List.of("unknown:perm"),
                List.of("user:manage", "*"),
                List.of("user:manage", "bad code"));
        for (List<String> permissions : invalid) {
            assertThatThrownBy(() -> service.createRole(OPERATOR_ID, 
                    new CreateAdminRoleRequest("CUSTOM", "名称", null, permissions)))
                    .as("permissions %s", permissions)
                    .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(10002));
        }
        assertThatThrownBy(() -> service.createRole(OPERATOR_ID, new CreateAdminRoleRequest("CUSTOM", "名称", null, null)))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(10002));
        verifyNoInteractions(adminRoleRepository);
    }

    @Test
    void createRole_duplicateCode_throws21003() {
        when(adminRoleRepository.findByCode("CUSTOM")).thenReturn(Optional.of(role(5L, "CUSTOM", "已有", List.of("log:view"), false)));

        assertThatThrownBy(() -> service.createRole(OPERATOR_ID, 
                new CreateAdminRoleRequest("CUSTOM", "名称", null, List.of("log:view"))))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(21003));
        verify(adminRoleRepository, never()).insert(anyString(), anyString(), any(), any());
    }

    // ------------------------------------------------------------------ 角色：修改 / 删除

    @Test
    void updateRole_partialNameOnly_keepsOtherFields() {
        AdminRole existing = new AdminRole(4L, "OPS", "旧名称", "旧描述", List.of("log:view"), false, T0, T0);
        AdminRole updated = new AdminRole(4L, "OPS", "新名称", "旧描述", List.of("log:view"), false, T0, T0);
        when(adminRoleRepository.findById(4L)).thenReturn(Optional.of(existing));
        when(adminRoleRepository.update(4L, "新名称", "旧描述", List.of("log:view"))).thenReturn(Optional.of(updated));
        when(userRepository.countByRole(4L)).thenReturn(2L);

        AdminRoleItem item = service.updateRole(OPERATOR_ID, 4L, new UpdateAdminRoleRequest(" 新名称 ", null, null));

        assertThat(item.name()).isEqualTo("新名称");
        assertThat(item.description()).isEqualTo("旧描述");
        assertThat(item.permissions()).containsExactly("log:view");
        assertThat(item.userCount()).isEqualTo(2L);
    }

    @Test
    void updateRole_descriptionEmpty_clearsDescription() {
        AdminRole existing = new AdminRole(4L, "OPS", "运营", "旧描述", List.of("log:view"), false, T0, T0);
        when(adminRoleRepository.findById(4L)).thenReturn(Optional.of(existing));
        when(adminRoleRepository.update(4L, "运营", null, List.of("log:view")))
                .thenReturn(Optional.of(new AdminRole(4L, "OPS", "运营", null, List.of("log:view"), false, T0, T0)));
        when(userRepository.countByRole(4L)).thenReturn(0L);

        AdminRoleItem item = service.updateRole(OPERATOR_ID, 4L, new UpdateAdminRoleRequest(null, "  ", null));

        assertThat(item.description()).isNull();
    }

    @Test
    void updateRole_superAdmin_throws21004() {
        when(adminRoleRepository.findById(1L))
                .thenReturn(Optional.of(role(1L, "SUPER_ADMIN", "超级管理员", List.of("*"), true)));

        assertThatThrownBy(() -> service.updateRole(OPERATOR_ID, 1L, new UpdateAdminRoleRequest("改名", null, null)))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(21004));
        verify(adminRoleRepository, never()).update(anyLong(), anyString(), any(), any());
    }

    @Test
    void updateRole_notFound_throws21002() {
        when(adminRoleRepository.findById(99L)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.updateRole(OPERATOR_ID, 99L, new UpdateAdminRoleRequest("名称", null, null)))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(21002));
    }

    @Test
    void updateRole_invalidPermissions_throws10002() {
        when(adminRoleRepository.findById(4L))
                .thenReturn(Optional.of(role(4L, "OPS", "运营", List.of("log:view"), false)));

        assertThatThrownBy(() -> service.updateRole(OPERATOR_ID, 4L, new UpdateAdminRoleRequest(null, null, List.of("*"))))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(10002));
        assertThatThrownBy(() -> service.updateRole(OPERATOR_ID, 4L, new UpdateAdminRoleRequest(null, null, List.of())))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(10002));
        verify(adminRoleRepository, never()).update(anyLong(), anyString(), any(), any());
    }

    @Test
    void deleteRole_builtin_throws21004() {
        when(adminRoleRepository.findById(2L))
                .thenReturn(Optional.of(role(2L, "AUDITOR", "审核员", List.of("dashboard:view"), true)));

        assertThatThrownBy(() -> service.deleteRole(OPERATOR_ID, 2L))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(21004));
        verify(adminRoleRepository, never()).delete(anyLong());
    }

    @Test
    void deleteRole_inUse_throws21005() {
        when(adminRoleRepository.findById(4L))
                .thenReturn(Optional.of(role(4L, "OPS", "运营", List.of("log:view"), false)));
        when(userRepository.countByRole(4L)).thenReturn(1L);

        assertThatThrownBy(() -> service.deleteRole(OPERATOR_ID, 4L))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(21005));
        verify(adminRoleRepository, never()).delete(anyLong());
    }

    @Test
    void deleteRole_notFound_throws21002() {
        when(adminRoleRepository.findById(99L)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.deleteRole(OPERATOR_ID, 99L))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(21002));
    }

    @Test
    void deleteRole_success_deletes() {
        when(adminRoleRepository.findById(4L))
                .thenReturn(Optional.of(role(4L, "OPS", "运营", List.of("log:view"), false)));
        when(userRepository.countByRole(4L)).thenReturn(0L);

        service.deleteRole(OPERATOR_ID, 4L);

        verify(adminRoleRepository).delete(4L);
    }

    // ------------------------------------------------------------------ 管理员列表

    @Test
    void listAdmins_passesFiltersAndMapsRole() {
        User admin = admin(10L, "13800000010", 2L, "ACTIVE");
        when(userRepository.countAdmins("ACTIVE", 2L, "%138%")).thenReturn(11L);
        when(userRepository.findAdmins("ACTIVE", 2L, "%138%", 5, 5L)).thenReturn(List.of(admin));
        when(adminRoleRepository.findAll())
                .thenReturn(List.of(role(2L, "AUDITOR", "审核员", List.of("dashboard:view"), true)));

        PageResult<AdminAccountItem> result = service.listAdmins(" 138 ", "ACTIVE", 2L, 2, 5);

        assertThat(result.total()).isEqualTo(11L);
        assertThat(result.page()).isEqualTo(2);
        assertThat(result.pageSize()).isEqualTo(5);
        AdminAccountItem item = result.items().get(0);
        assertThat(item.id()).isEqualTo(10L);
        assertThat(item.phone()).isEqualTo("13800000010");
        assertThat(item.status()).isEqualTo("ACTIVE");
        assertThat(item.roleId()).isEqualTo(2L);
        assertThat(item.roleCode()).isEqualTo("AUDITOR");
        assertThat(item.roleName()).isEqualTo("审核员");
        assertThat(item.builtin()).isTrue();
    }

    @Test
    void listAdmins_blankFiltersAndEmptyResult_skipsListQueryAndClampsPagination() {
        when(userRepository.countAdmins(null, null, null)).thenReturn(0L);

        PageResult<AdminAccountItem> result = service.listAdmins("  ", " ", null, 0, 500);

        assertThat(result.total()).isZero();
        assertThat(result.page()).isEqualTo(1);
        assertThat(result.pageSize()).isEqualTo(100);
        assertThat(result.items()).isEmpty();
        verify(userRepository, never()).findAdmins(any(), any(), any(), anyInt(), anyLong());
    }

    @Test
    void listAdmins_invalidStatusOrRoleId_throws10002() {
        assertThatThrownBy(() -> service.listAdmins(null, "LOCKED", null, 1, 10))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(10002));
        assertThatThrownBy(() -> service.listAdmins(null, null, 0L, 1, 10))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(10002));
        assertThatThrownBy(() -> service.listAdmins(null, null, -5L, 1, 10))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(10002));
        verifyNoInteractions(userRepository, adminRoleRepository);
    }

    // ------------------------------------------------------------------ 创建管理员

    @Test
    void createAdmin_success_returnsItemWithoutPassword() {
        CreateAdminRequest request = new CreateAdminRequest(" 13800001111 ", " 小王 ", "Passw0rd!", 2L);
        AdminRole role = role(2L, "AUDITOR", "审核员", List.of("dashboard:view"), true);
        when(adminRoleRepository.findById(2L)).thenReturn(Optional.of(role));
        when(userRepository.existsByPhone("13800001111")).thenReturn(false);
        when(passwordHasher.hash("Passw0rd!")).thenReturn("$2a$10$new-hash");
        when(userRepository.insert("13800001111", "$2a$10$new-hash", "小王", null, "ADMIN", "ACTIVE", 2L))
                .thenReturn(20L);
        when(userRepository.findById(20L)).thenReturn(Optional.of(admin(20L, "13800001111", 2L, "ACTIVE")));

        AdminAccountItem item = service.createAdmin(OPERATOR_ID, request);

        assertThat(item.id()).isEqualTo(20L);
        assertThat(item.phone()).isEqualTo("13800001111");
        assertThat(item.status()).isEqualTo("ACTIVE");
        assertThat(item.roleId()).isEqualTo(2L);
        assertThat(item.roleCode()).isEqualTo("AUDITOR");
        assertThat(item.builtin()).isTrue();
        // AdminAccountItem 结构上不含 password / passwordHash 字段
        assertThat(AdminAccountItem.class.getRecordComponents())
                .noneMatch(component -> component.getName().toLowerCase().contains("password"));
    }

    @Test
    void createAdmin_invalidFields_throw10002() {
        assertThatThrownBy(() -> service.createAdmin(OPERATOR_ID, new CreateAdminRequest("12345", "小王", "Passw0rd!", 2L)))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(10002));
        assertThatThrownBy(() -> service.createAdmin(OPERATOR_ID, new CreateAdminRequest(null, "小王", "Passw0rd!", 2L)))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(10002));
        assertThatThrownBy(() -> service.createAdmin(OPERATOR_ID, new CreateAdminRequest("13800001111", "小王", "short", 2L)))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(10002));
        assertThatThrownBy(() -> service.createAdmin(OPERATOR_ID, new CreateAdminRequest("13800001111", "小王", "p".repeat(65), 2L)))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(10002));
        assertThatThrownBy(() -> service.createAdmin(OPERATOR_ID, new CreateAdminRequest("13800001111", "小王", "密".repeat(25), 2L)))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(10002));
        assertThatThrownBy(() -> service.createAdmin(OPERATOR_ID, new CreateAdminRequest("13800001111", "名".repeat(65), "Passw0rd!", 2L)))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(10002));
        assertThatThrownBy(() -> service.createAdmin(OPERATOR_ID, new CreateAdminRequest("13800001111", "小王", "Passw0rd!", null)))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(10002));
        verifyNoInteractions(userRepository, adminRoleRepository, passwordHasher);
    }

    @Test
    void createAdmin_roleMissing_throws21002() {
        when(adminRoleRepository.findById(9L)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.createAdmin(OPERATOR_ID, new CreateAdminRequest("13800001111", null, "Passw0rd!", 9L)))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(21002));
        verify(userRepository, never()).insert(anyString(), anyString(), any(), any(), anyString(), anyString(), any());
    }

    @Test
    void createAdmin_phoneExists_throws20006() {
        when(adminRoleRepository.findById(2L)).thenReturn(Optional.of(role(2L, "AUDITOR", "审核员", List.of("log:view"), true)));
        when(userRepository.existsByPhone("13800001111")).thenReturn(true);

        assertThatThrownBy(() -> service.createAdmin(OPERATOR_ID, new CreateAdminRequest("13800001111", null, "Passw0rd!", 2L)))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(20006));
        verify(userRepository, never()).insert(anyString(), anyString(), any(), any(), anyString(), anyString(), any());
    }

    // ------------------------------------------------------------------ 状态变更

    @Test
    void updateAdminStatus_self_throws21006() {
        when(userRepository.findById(OPERATOR_ID)).thenReturn(Optional.of(admin(OPERATOR_ID, "13800000000", 2L, "ACTIVE")));

        assertThatThrownBy(() -> service.updateAdminStatus(OPERATOR_ID, OPERATOR_ID, "DISABLED"))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(21006));
        verify(userRepository, never()).updateStatus(anyLong(), anyString());
    }

    @Test
    void updateAdminStatus_superAdminTarget_throws21006() {
        when(userRepository.findById(5L)).thenReturn(Optional.of(admin(5L, "13800000005", 1L, "ACTIVE")));
        when(adminRoleRepository.findById(1L))
                .thenReturn(Optional.of(role(1L, "SUPER_ADMIN", "超级管理员", List.of("*"), true)));

        assertThatThrownBy(() -> service.updateAdminStatus(OPERATOR_ID, 5L, "DISABLED"))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(21006));
        verify(userRepository, never()).updateStatus(anyLong(), anyString());
    }

    @Test
    void updateAdminStatus_sameStatus_isIdempotent() {
        AdminRole auditor = role(2L, "AUDITOR", "审核员", List.of("dashboard:view"), true);
        when(userRepository.findById(5L)).thenReturn(Optional.of(admin(5L, "13800000005", 2L, "ACTIVE")));
        when(adminRoleRepository.findById(2L)).thenReturn(Optional.of(auditor));

        AdminAccountItem item = service.updateAdminStatus(OPERATOR_ID, 5L, "ACTIVE");

        assertThat(item.id()).isEqualTo(5L);
        assertThat(item.status()).isEqualTo("ACTIVE");
        assertThat(item.roleCode()).isEqualTo("AUDITOR");
        verify(userRepository, never()).updateStatus(anyLong(), anyString());
    }

    @Test
    void updateAdminStatus_changesStatusAndReturnsUpdatedItem() {
        AdminRole auditor = role(2L, "AUDITOR", "审核员", List.of("dashboard:view"), true);
        when(userRepository.findById(5L))
                .thenReturn(Optional.of(admin(5L, "13800000005", 2L, "ACTIVE")))
                .thenReturn(Optional.of(admin(5L, "13800000005", 2L, "DISABLED")));
        when(adminRoleRepository.findById(2L)).thenReturn(Optional.of(auditor));

        AdminAccountItem item = service.updateAdminStatus(OPERATOR_ID, 5L, "DISABLED");

        assertThat(item.status()).isEqualTo("DISABLED");
        verify(userRepository).updateStatus(5L, "DISABLED");
    }

    @Test
    void updateAdminStatus_targetNotFoundOrNotAdmin_throws21001() {
        when(userRepository.findById(99L)).thenReturn(Optional.empty());
        when(userRepository.findById(11L)).thenReturn(Optional.of(seeker(11L)));

        assertThatThrownBy(() -> service.updateAdminStatus(OPERATOR_ID, 99L, "DISABLED"))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(21001));
        assertThatThrownBy(() -> service.updateAdminStatus(OPERATOR_ID, 11L, "DISABLED"))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(21001));
    }

    @Test
    void updateAdminStatus_invalidStatus_throws10002() {
        assertThatThrownBy(() -> service.updateAdminStatus(OPERATOR_ID, 5L, "BANNED"))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(10002));
        assertThatThrownBy(() -> service.updateAdminStatus(OPERATOR_ID, 5L, null))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(10002));
        verifyNoInteractions(userRepository, adminRoleRepository);
    }

    // ------------------------------------------------------------------ 角色变更

    @Test
    void updateAdminRole_self_throws21006() {
        AdminRole custom = role(3L, "CUSTOM", "自定义", List.of("log:view"), false);
        when(userRepository.findById(OPERATOR_ID)).thenReturn(Optional.of(admin(OPERATOR_ID, "13800000000", 2L, "ACTIVE")));
        when(adminRoleRepository.findById(3L)).thenReturn(Optional.of(custom));

        assertThatThrownBy(() -> service.updateAdminRole(OPERATOR_ID, OPERATOR_ID, new UpdateAdminAccountRoleRequest(3L)))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(21006));
        verify(userRepository, never()).updateAdminRole(anyLong(), any());
    }

    @Test
    void updateAdminRole_superAdminTarget_throws21006() {
        AdminRole superAdmin = role(1L, "SUPER_ADMIN", "超级管理员", List.of("*"), true);
        AdminRole custom = role(3L, "CUSTOM", "自定义", List.of("log:view"), false);
        when(userRepository.findById(5L)).thenReturn(Optional.of(admin(5L, "13800000005", 1L, "ACTIVE")));
        when(adminRoleRepository.findById(3L)).thenReturn(Optional.of(custom));
        when(adminRoleRepository.findById(1L)).thenReturn(Optional.of(superAdmin));

        assertThatThrownBy(() -> service.updateAdminRole(OPERATOR_ID, 5L, new UpdateAdminAccountRoleRequest(3L)))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(21006));
        verify(userRepository, never()).updateAdminRole(anyLong(), any());
    }

    @Test
    void updateAdminRole_roleMissing_throws21002() {
        when(userRepository.findById(5L)).thenReturn(Optional.of(admin(5L, "13800000005", 2L, "ACTIVE")));
        when(adminRoleRepository.findById(99L)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.updateAdminRole(OPERATOR_ID, 5L, new UpdateAdminAccountRoleRequest(99L)))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(21002));
    }

    @Test
    void updateAdminRole_sameRole_isIdempotent() {
        AdminRole auditor = role(2L, "AUDITOR", "审核员", List.of("dashboard:view"), true);
        when(userRepository.findById(5L)).thenReturn(Optional.of(admin(5L, "13800000005", 2L, "ACTIVE")));
        when(adminRoleRepository.findById(2L)).thenReturn(Optional.of(auditor));

        AdminAccountItem item = service.updateAdminRole(OPERATOR_ID, 5L, new UpdateAdminAccountRoleRequest(2L));

        assertThat(item.roleId()).isEqualTo(2L);
        verify(userRepository, never()).updateAdminRole(anyLong(), any());
    }

    @Test
    void updateAdminRole_success_updatesAndReturnsItem() {
        AdminRole auditor = role(2L, "AUDITOR", "审核员", List.of("dashboard:view"), true);
        AdminRole custom = role(3L, "CUSTOM", "自定义", List.of("log:view"), false);
        when(userRepository.findById(5L))
                .thenReturn(Optional.of(admin(5L, "13800000005", 2L, "ACTIVE")))
                .thenReturn(Optional.of(admin(5L, "13800000005", 3L, "ACTIVE")));
        when(adminRoleRepository.findById(3L)).thenReturn(Optional.of(custom));
        when(adminRoleRepository.findById(2L)).thenReturn(Optional.of(auditor));

        AdminAccountItem item = service.updateAdminRole(OPERATOR_ID, 5L, new UpdateAdminAccountRoleRequest(3L));

        assertThat(item.roleId()).isEqualTo(3L);
        assertThat(item.roleCode()).isEqualTo("CUSTOM");
        assertThat(item.builtin()).isFalse();
        verify(userRepository).updateAdminRole(5L, 3L);
    }

    @Test
    void updateAdminRole_invalidInputs_throwExpectedCodes() {
        assertThatThrownBy(() -> service.updateAdminRole(OPERATOR_ID, 5L, new UpdateAdminAccountRoleRequest(null)))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(10002));
        when(userRepository.findById(99L)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.updateAdminRole(OPERATOR_ID, 99L, new UpdateAdminAccountRoleRequest(3L)))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(21001));
        when(userRepository.findById(11L)).thenReturn(Optional.of(seeker(11L)));
        assertThatThrownBy(() -> service.updateAdminRole(OPERATOR_ID, 11L, new UpdateAdminAccountRoleRequest(3L)))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(21001));
    }

    // ------------------------------------------------------------------ 重置密码

    @Test
    void resetPassword_invalidPassword_throws10002() {
        for (String pwd : new String[]{null, "", "1234567", "p".repeat(65), "密".repeat(25)}) {
            assertThatThrownBy(() -> service.resetPassword(OPERATOR_ID, 5L, new ResetAdminPasswordRequest(pwd)))
                    .as("password %s", pwd)
                    .isInstanceOfSatisfying(BizException.class, ex -> {
                        assertThat(ex.getCode()).isEqualTo(10002);
                        assertThat(ex.getMessage()).isEqualTo("密码长度需为 8-64 位");
                    });
        }
        verifyNoInteractions(userRepository, adminRoleRepository, passwordHasher);
    }

    @Test
    void resetPassword_targetNotFoundOrNotAdmin_throws21001() {
        when(userRepository.findById(99L)).thenReturn(Optional.empty());
        when(userRepository.findById(11L)).thenReturn(Optional.of(seeker(11L)));

        assertThatThrownBy(() -> service.resetPassword(OPERATOR_ID, 99L, new ResetAdminPasswordRequest("NewPass123")))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(21001));
        assertThatThrownBy(() -> service.resetPassword(OPERATOR_ID, 11L, new ResetAdminPasswordRequest("NewPass123")))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(21001));
    }

    @Test
    void resetPassword_otherSuperAdmin_throws21006() {
        when(userRepository.findById(1L)).thenReturn(Optional.of(admin(1L, "13800000000", 1L, "ACTIVE")));
        when(adminRoleRepository.findById(1L))
                .thenReturn(Optional.of(role(1L, "SUPER_ADMIN", "超级管理员", List.of("*"), true)));

        assertThatThrownBy(() -> service.resetPassword(2L, 1L, new ResetAdminPasswordRequest("NewPass123")))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(21006));
        verify(userRepository, never()).updatePasswordHash(anyLong(), anyString());
    }

    @Test
    void resetPassword_superAdminSelf_allowed() {
        when(userRepository.findById(1L)).thenReturn(Optional.of(admin(1L, "13800000000", 1L, "ACTIVE")));
        when(passwordHasher.hash("NewPass123")).thenReturn("$2a$10$new-hash");

        service.resetPassword(1L, 1L, new ResetAdminPasswordRequest("NewPass123"));

        verify(userRepository).updatePasswordHash(1L, "$2a$10$new-hash");
    }

    @Test
    void resetPassword_normalAdmin_updatesHash() {
        when(userRepository.findById(5L)).thenReturn(Optional.of(admin(5L, "13800000005", 2L, "ACTIVE")));
        when(adminRoleRepository.findById(2L))
                .thenReturn(Optional.of(role(2L, "AUDITOR", "审核员", List.of("dashboard:view"), true)));
        when(passwordHasher.hash("NewPass123")).thenReturn("$2a$10$new-hash");

        service.resetPassword(OPERATOR_ID, 5L, new ResetAdminPasswordRequest("NewPass123"));

        verify(userRepository).updatePasswordHash(5L, "$2a$10$new-hash");
    }

    @Test
    void resetPassword_selfNonSuperAdmin_allowed() {
        when(userRepository.findById(2L)).thenReturn(Optional.of(admin(2L, "13800000002", 2L, "ACTIVE")));
        when(passwordHasher.hash("NewPass123")).thenReturn("$2a$10$new-hash");

        // operator 与 target 都是 2L 时不查询角色，直接更新
        service.resetPassword(2L, 2L, new ResetAdminPasswordRequest("NewPass123"));

        verify(userRepository).updatePasswordHash(2L, "$2a$10$new-hash");
        verifyNoInteractions(adminRoleRepository);
    }

    // ------------------------------------------------------------------ 管理审计（M8 M8-4）

    @Test
    void audit_createRole_recordsRoleCreated() {
        when(adminRoleRepository.findByCode("CUSTOM_ROLE")).thenReturn(Optional.empty());
        AdminRole created = new AdminRole(5L, "CUSTOM_ROLE", "自定义角色", "描述",
                List.of("user:manage", "log:view"), false, T0, T0);
        when(adminRoleRepository.insert("CUSTOM_ROLE", "自定义角色", "描述",
                List.of("user:manage", "log:view"))).thenReturn(created);

        service.createRole(OPERATOR_ID, new CreateAdminRoleRequest(
                "CUSTOM_ROLE", "自定义角色", "描述", List.of("user:manage", "log:view")));

        verify(adminAuditService).record(OPERATOR_ID, AdminAuditService.ACTION_ROLE_CREATED, 5L,
                "code=CUSTOM_ROLE, name=自定义角色");
    }

    @Test
    void audit_updateRole_recordsRoleUpdated() {
        AdminRole existing = new AdminRole(4L, "OPS", "旧名称", "旧描述", List.of("log:view"), false, T0, T0);
        AdminRole updated = new AdminRole(4L, "OPS", "新名称", "旧描述", List.of("log:view"), false, T0, T0);
        when(adminRoleRepository.findById(4L)).thenReturn(Optional.of(existing));
        when(adminRoleRepository.update(4L, "新名称", "旧描述", List.of("log:view"))).thenReturn(Optional.of(updated));
        when(userRepository.countByRole(4L)).thenReturn(2L);

        service.updateRole(OPERATOR_ID, 4L, new UpdateAdminRoleRequest("新名称", null, null));

        verify(adminAuditService).record(OPERATOR_ID, AdminAuditService.ACTION_ROLE_UPDATED, 4L,
                "code=OPS, name=新名称");
    }

    @Test
    void audit_deleteRole_recordsRoleDeleted() {
        when(adminRoleRepository.findById(4L))
                .thenReturn(Optional.of(role(4L, "OPS", "运营", List.of("log:view"), false)));
        when(userRepository.countByRole(4L)).thenReturn(0L);

        service.deleteRole(OPERATOR_ID, 4L);

        verify(adminAuditService).record(OPERATOR_ID, AdminAuditService.ACTION_ROLE_DELETED, 4L,
                "code=OPS, name=运营");
    }

    @Test
    void audit_createAdmin_recordsAdminCreatedWithPhoneAndRoleCode() {
        AdminRole role = role(2L, "AUDITOR", "审核员", List.of("dashboard:view"), true);
        when(adminRoleRepository.findById(2L)).thenReturn(Optional.of(role));
        when(userRepository.existsByPhone("13800001111")).thenReturn(false);
        when(passwordHasher.hash("Passw0rd!")).thenReturn("$2a$10$new-hash");
        when(userRepository.insert("13800001111", "$2a$10$new-hash", "小王", null, "ADMIN", "ACTIVE", 2L))
                .thenReturn(20L);
        when(userRepository.findById(20L)).thenReturn(Optional.of(admin(20L, "13800001111", 2L, "ACTIVE")));

        service.createAdmin(OPERATOR_ID, new CreateAdminRequest("13800001111", "小王", "Passw0rd!", 2L));

        verify(adminAuditService).record(OPERATOR_ID, AdminAuditService.ACTION_ADMIN_CREATED, 20L,
                "phone=13800001111, role=AUDITOR");
    }

    @Test
    void audit_updateAdminStatus_recordsStatusTransition() {
        AdminRole auditor = role(2L, "AUDITOR", "审核员", List.of("dashboard:view"), true);
        when(userRepository.findById(5L))
                .thenReturn(Optional.of(admin(5L, "13800000005", 2L, "ACTIVE")))
                .thenReturn(Optional.of(admin(5L, "13800000005", 2L, "DISABLED")));
        when(adminRoleRepository.findById(2L)).thenReturn(Optional.of(auditor));

        service.updateAdminStatus(OPERATOR_ID, 5L, "DISABLED");

        verify(adminAuditService).record(OPERATOR_ID, AdminAuditService.ACTION_ADMIN_STATUS, 5L,
                "status: ACTIVE → DISABLED");
    }

    @Test
    void audit_updateAdminStatus_idempotent_doesNotRecord() {
        AdminRole auditor = role(2L, "AUDITOR", "审核员", List.of("dashboard:view"), true);
        when(userRepository.findById(5L)).thenReturn(Optional.of(admin(5L, "13800000005", 2L, "ACTIVE")));
        when(adminRoleRepository.findById(2L)).thenReturn(Optional.of(auditor));

        service.updateAdminStatus(OPERATOR_ID, 5L, "ACTIVE");

        verifyNoInteractions(adminAuditService);
    }

    @Test
    void audit_updateAdminRole_recordsOldAndNewRoleCode() {
        AdminRole auditor = role(2L, "AUDITOR", "审核员", List.of("dashboard:view"), true);
        AdminRole custom = role(3L, "CUSTOM", "自定义", List.of("log:view"), false);
        when(userRepository.findById(5L))
                .thenReturn(Optional.of(admin(5L, "13800000005", 2L, "ACTIVE")))
                .thenReturn(Optional.of(admin(5L, "13800000005", 3L, "ACTIVE")));
        when(adminRoleRepository.findById(3L)).thenReturn(Optional.of(custom));
        when(adminRoleRepository.findById(2L)).thenReturn(Optional.of(auditor));

        service.updateAdminRole(OPERATOR_ID, 5L, new UpdateAdminAccountRoleRequest(3L));

        verify(adminAuditService).record(OPERATOR_ID, AdminAuditService.ACTION_ADMIN_ROLE_CHANGED, 5L,
                "role: AUDITOR → CUSTOM");
    }

    @Test
    void audit_updateAdminRole_sameRole_doesNotRecord() {
        AdminRole auditor = role(2L, "AUDITOR", "审核员", List.of("dashboard:view"), true);
        when(userRepository.findById(5L)).thenReturn(Optional.of(admin(5L, "13800000005", 2L, "ACTIVE")));
        when(adminRoleRepository.findById(2L)).thenReturn(Optional.of(auditor));

        service.updateAdminRole(OPERATOR_ID, 5L, new UpdateAdminAccountRoleRequest(2L));

        verifyNoInteractions(adminAuditService);
    }

    @Test
    void audit_resetPassword_recordsAdminPasswordReset() {
        when(userRepository.findById(5L)).thenReturn(Optional.of(admin(5L, "13800000005", 2L, "ACTIVE")));
        when(adminRoleRepository.findById(2L))
                .thenReturn(Optional.of(role(2L, "AUDITOR", "审核员", List.of("dashboard:view"), true)));
        when(passwordHasher.hash("NewPass123")).thenReturn("$2a$10$new-hash");

        service.resetPassword(OPERATOR_ID, 5L, new ResetAdminPasswordRequest("NewPass123"));

        verify(adminAuditService).record(OPERATOR_ID, AdminAuditService.ACTION_ADMIN_PASSWORD_RESET, 5L, null);
    }
}
