package com.zhipinyuntu.talent.auth;

import com.zhipinyuntu.common.auth.AuthUser;
import com.zhipinyuntu.common.auth.UserContext;
import com.zhipinyuntu.common.error.BizException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class TalentAccessGuardTest {

    private final TalentGuardRepository repository = mock(TalentGuardRepository.class);
    private final TenantCompanyResolver resolver = mock(TenantCompanyResolver.class);
    private final TalentAccessGuard guard = new TalentAccessGuard(repository, resolver);

    @AfterEach
    void tearDown() {
        UserContext.clear();
    }

    private void loginHr(long uid) {
        UserContext.set(new AuthUser(uid, "HR", null));
        when(resolver.resolveMine()).thenReturn(new TenantCompanyResolver.TenantCompanyInfo(100L, "MEMBER"));
    }

    @Test
    void nullJwtPermissionsNeverBypassDatabaseRoles() {
        loginHr(1L);
        when(repository.findEnabledMemberRoles(100L, 1L)).thenReturn(List.of());
        assertThatThrownBy(() -> guard.require(TalentPermissionCatalog.INV_VIEW))
                .isInstanceOf(BizException.class)
                .extracting(e -> ((BizException) e).getCode())
                .isEqualTo(20003);
    }

    @Test
    void nonHrRoleIsForbiddenWith20003Not20001() {
        UserContext.set(new AuthUser(2L, "ADMIN", List.of("*")));
        assertThatThrownBy(() -> guard.require(TalentPermissionCatalog.INV_VIEW))
                .isInstanceOf(BizException.class)
                .extracting(e -> ((BizException) e).getCode())
                .isEqualTo(20003);
        verify(resolver, never()).resolveMine();
    }

    @Test
    void missingTenantThrows43001() {
        UserContext.set(new AuthUser(1L, "HR", null));
        when(resolver.resolveMine()).thenReturn(null);
        assertThatThrownBy(() -> guard.require(TalentPermissionCatalog.INV_VIEW))
                .isInstanceOf(BizException.class)
                .extracting(e -> ((BizException) e).getCode())
                .isEqualTo(43001);
    }

    @Test
    void interviewerCannotViewInventoryByDefault() {
        loginHr(1L);
        when(repository.findEnabledMemberRoles(100L, 1L)).thenReturn(List.of(
                new TalentGuardRepository.MemberRoleRow(1L, "INTERVIEWER", null, null, List.of())));
        assertThatThrownBy(() -> guard.require(TalentPermissionCatalog.INV_VIEW))
                .isInstanceOf(BizException.class)
                .extracting(e -> ((BizException) e).getCode())
                .isEqualTo(20003);
    }

    @Test
    void multiRoleScopesAreComputedPerPermissionNotUnionedAcrossRoles() {
        loginHr(10L);
        // 角色 A：INTERVIEWER（全公司 scope=null，但无 inv:view）；角色 B：BIZ_MANAGER（scope=5，有 inv:view）
        when(repository.findEnabledMemberRoles(100L, 10L)).thenReturn(List.of(
                new TalentGuardRepository.MemberRoleRow(1L, "INTERVIEWER", null, null, List.of()),
                new TalentGuardRepository.MemberRoleRow(2L, "BIZ_MANAGER", 5L, null, List.of())));
        when(repository.findSubtreeOrgIds(100L, 5L)).thenReturn(List.of(5L, 51L, 52L));

        TalentContext viewCtx = guard.require(TalentPermissionCatalog.INV_VIEW);
        assertThat(viewCtx.allCompanyScope()).isFalse();
        assertThat(viewCtx.orgIds()).containsExactlyInAnyOrder(5L, 51L, 52L);
        assertThat(viewCtx.canAccessOrg(99L)).isFalse();

        // coach:practice 两个角色都有，含 INTERVIEWER 的 scope=null -> 全公司范围
        TalentContext practiceCtx = guard.require(TalentPermissionCatalog.COACH_PRACTICE);
        assertThat(practiceCtx.allCompanyScope()).isTrue();
    }

    @Test
    void extraPermissionsGrantApproveAndScopeMatchesThatRow() {
        loginHr(11L);
        when(repository.findEnabledMemberRoles(100L, 11L)).thenReturn(List.of(
                new TalentGuardRepository.MemberRoleRow(1L, "BIZ_MANAGER", 5L, null, List.of("inv:approve"))));
        when(repository.findSubtreeOrgIds(100L, 5L)).thenReturn(List.of(5L));
        TalentContext ctx = guard.require(TalentPermissionCatalog.INV_APPROVE);
        assertThat(ctx.hasPermission(TalentPermissionCatalog.INV_APPROVE)).isTrue();
        assertThat(ctx.allCompanyScope()).isFalse();
        assertThat(ctx.orgIds()).containsExactly(5L);
    }

    @Test
    void requireOrgBlocksOutOfScopeAndNullOrgWhenScoped() {
        loginHr(10L);
        when(repository.findEnabledMemberRoles(100L, 10L)).thenReturn(List.of(
                new TalentGuardRepository.MemberRoleRow(2L, "BIZ_MANAGER", 5L, null, List.of())));
        when(repository.findSubtreeOrgIds(100L, 5L)).thenReturn(List.of(5L, 51L));
        TalentContext ctx = guard.require(TalentPermissionCatalog.INV_VIEW);
        guard.requireOrg(ctx, 51L);
        assertThatThrownBy(() -> guard.requireOrg(ctx, 99L)).isInstanceOf(BizException.class);
        assertThatThrownBy(() -> guard.requireOrg(ctx, null)).isInstanceOf(BizException.class);
    }

    @Test
    void selfEmployeeRequiresBoundEmployee() {
        loginHr(20L);
        when(repository.findEnabledMemberRoles(100L, 20L)).thenReturn(List.of(
                new TalentGuardRepository.MemberRoleRow(1L, "INTERVIEWER", null, null, List.of())));
        when(repository.findBoundEmployeeId(100L, 20L)).thenReturn(null);
        assertThatThrownBy(() -> guard.requireSelfEmployee())
                .isInstanceOf(BizException.class)
                .extracting(e -> ((BizException) e).getCode())
                .isEqualTo(20003);

        when(repository.findBoundEmployeeId(100L, 20L)).thenReturn(77L);
        assertThat(guard.requireSelfEmployee()).isEqualTo(77L);
    }

    @Test
    void permissionCatalogContainsExactly23UniqueCodes() {
        assertThat(TalentPermissionCatalog.PERMISSION_CODES).hasSize(23).doesNotHaveDuplicates();
    }
}
