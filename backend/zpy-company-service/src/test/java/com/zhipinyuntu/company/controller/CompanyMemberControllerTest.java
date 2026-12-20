package com.zhipinyuntu.company.controller;

import com.zhipinyuntu.common.auth.AuthUser;
import com.zhipinyuntu.common.auth.UserContext;
import com.zhipinyuntu.common.error.BizException;
import com.zhipinyuntu.common.result.Result;
import com.zhipinyuntu.company.dto.AddMemberRequest;
import com.zhipinyuntu.company.dto.CompanyMembersResponse;
import com.zhipinyuntu.company.dto.RemoveMemberResponse;
import com.zhipinyuntu.company.service.CompanyMemberService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * CompanyMemberController 单测：HR 角色守卫（非 HR → 20003）、委托 service 并透传当前 uid。
 */
@ExtendWith(MockitoExtension.class)
class CompanyMemberControllerTest {

    @Mock
    private CompanyMemberService companyMemberService;

    private CompanyMemberController controller;

    @BeforeEach
    void setUp() {
        controller = new CompanyMemberController(companyMemberService);
    }

    @AfterEach
    void tearDown() {
        UserContext.clear();
    }

    @Test
    void listMembers_seeker_throws20003() {
        UserContext.set(new AuthUser(5L, "SEEKER"));

        assertThatThrownBy(() -> controller.listMembers())
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(20003));
        verifyNoInteractions(companyMemberService);
    }

    @Test
    void addMember_admin_throws20003() {
        UserContext.set(new AuthUser(1L, "ADMIN"));

        assertThatThrownBy(() -> controller.addMember(new AddMemberRequest("13912345678")))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(20003));
        verifyNoInteractions(companyMemberService);
    }

    @Test
    void removeMember_withoutLogin_throws20001() {
        assertThatThrownBy(() -> controller.removeMember(43L))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(20001));
        verifyNoInteractions(companyMemberService);
    }

    @Test
    void listMembers_hr_delegatesWithUid() {
        UserContext.set(new AuthUser(42L, "HR"));
        CompanyMembersResponse expected = new CompanyMembersResponse(7L, 42L, "OWNER", List.of());
        when(companyMemberService.getMembers(42L)).thenReturn(expected);

        Result<CompanyMembersResponse> result = controller.listMembers();

        assertThat(result.code()).isZero();
        assertThat(result.data()).isSameAs(expected);
    }

    @Test
    void addMember_hr_delegatesPhone() {
        UserContext.set(new AuthUser(42L, "HR"));
        when(companyMemberService.addMember(42L, "13912345678")).thenReturn(
                new com.zhipinyuntu.company.dto.MemberItem(44L, "139****5678", "小招", null));

        Result<?> result = controller.addMember(new AddMemberRequest("13912345678"));

        assertThat(result.code()).isZero();
        verify(companyMemberService).addMember(42L, "13912345678");
    }

    @Test
    void removeMember_hr_delegatesUserId() {
        UserContext.set(new AuthUser(42L, "HR"));
        RemoveMemberResponse expected = new RemoveMemberResponse(true, 43L);
        when(companyMemberService.removeMember(42L, 43L)).thenReturn(expected);

        Result<RemoveMemberResponse> result = controller.removeMember(43L);

        assertThat(result.code()).isZero();
        assertThat(result.data()).isSameAs(expected);
    }
}
