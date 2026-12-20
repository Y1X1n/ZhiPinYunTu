package com.zhipinyuntu.company.service;

import com.zhipinyuntu.common.error.BizException;
import com.zhipinyuntu.common.mq.EventPublisher;
import com.zhipinyuntu.company.client.UserClient;
import com.zhipinyuntu.company.domain.CertStatus;
import com.zhipinyuntu.company.domain.Company;
import com.zhipinyuntu.company.domain.CompanyMember;
import com.zhipinyuntu.company.dto.CompanyMembersResponse;
import com.zhipinyuntu.company.dto.MemberItem;
import com.zhipinyuntu.company.dto.RemoveMemberResponse;
import com.zhipinyuntu.company.repository.CompanyMemberRepository;
import com.zhipinyuntu.company.repository.CompanyRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * CompanyMemberService 单测（M5_CONTRACTS §1.2）：成员列表 owner/member/无公司、
 * 邀请校验（10002 / 21001 / 30012 / 30010）、成功通知（COMPANY_MEMBER）、移除（30011）、非 owner 20003。
 */
@ExtendWith(MockitoExtension.class)
class CompanyMemberServiceTest {

    private static final long OWNER_UID = 42L;
    private static final long MEMBER_UID = 43L;
    private static final long TARGET_UID = 44L;
    private static final long COMPANY_ID = 7L;
    private static final String PHONE = "13912345678";

    @Mock
    private CompanyRepository companyRepository;
    @Mock
    private CompanyMemberRepository memberRepository;
    @Mock
    private UserClient userClient;
    @Mock
    private EventPublisher eventPublisher;

    private CompanyMemberService service;

    @BeforeEach
    void setUp() {
        service = new CompanyMemberService(companyRepository, memberRepository, userClient, eventPublisher);
    }

    private static Company company() {
        OffsetDateTime now = OffsetDateTime.now();
        return new Company(COMPANY_ID, OWNER_UID, "某某科技", "91310000XXXX", "互联网", "100-499人", "上海",
                "张江路1号", "简介", null, List.of(), CertStatus.APPROVED, null, now, now, null, now, now,
                false, null, null);
    }

    private static CompanyMember member(long userId, String phone, String nickname) {
        return new CompanyMember(1L, COMPANY_ID, userId, phone, nickname, OffsetDateTime.now());
    }

    private static UserClient.UserInfo user(long id, String role) {
        return new UserClient.UserInfo(id, "小招", PHONE, role, "ACTIVE");
    }

    // ------------------------------------------------------------------ getMembers

    @Test
    void getMembers_owner_returnsOwnerRoleAndMembersWithMaskedPhone() {
        when(companyRepository.findByOwnerUserId(OWNER_UID)).thenReturn(Optional.of(company()));
        when(memberRepository.findByCompanyId(COMPANY_ID))
                .thenReturn(List.of(member(MEMBER_UID, "13912345678", "成员甲")));

        CompanyMembersResponse response = service.getMembers(OWNER_UID);

        assertThat(response.companyId()).isEqualTo(COMPANY_ID);
        assertThat(response.ownerUserId()).isEqualTo(OWNER_UID);
        assertThat(response.myRole()).isEqualTo("OWNER");
        assertThat(response.members()).hasSize(1);
        MemberItem item = response.members().get(0);
        assertThat(item.userId()).isEqualTo(MEMBER_UID);
        assertThat(item.phone()).isEqualTo("139****5678");
        assertThat(item.nickname()).isEqualTo("成员甲");
        assertThat(item.joinedAt()).isNotNull();
    }

    @Test
    void getMembers_member_returnsMemberRole() {
        when(companyRepository.findByOwnerUserId(MEMBER_UID)).thenReturn(Optional.empty());
        when(memberRepository.findFirstByUserId(MEMBER_UID))
                .thenReturn(Optional.of(member(MEMBER_UID, PHONE, "成员甲")));
        when(companyRepository.findById(COMPANY_ID)).thenReturn(Optional.of(company()));
        when(memberRepository.findByCompanyId(COMPANY_ID)).thenReturn(List.of(member(MEMBER_UID, PHONE, "成员甲")));

        CompanyMembersResponse response = service.getMembers(MEMBER_UID);

        assertThat(response.companyId()).isEqualTo(COMPANY_ID);
        assertThat(response.ownerUserId()).isEqualTo(OWNER_UID);
        assertThat(response.myRole()).isEqualTo("MEMBER");
        assertThat(response.members()).extracting(MemberItem::userId).containsExactly(MEMBER_UID);
    }

    @Test
    void getMembers_excludesOwnerRowIfPresent() {
        when(companyRepository.findByOwnerUserId(OWNER_UID)).thenReturn(Optional.of(company()));
        when(memberRepository.findByCompanyId(COMPANY_ID))
                .thenReturn(List.of(member(OWNER_UID, PHONE, "主账号"), member(MEMBER_UID, "13800001111", "成员甲")));

        CompanyMembersResponse response = service.getMembers(OWNER_UID);

        assertThat(response.members()).extracting(MemberItem::userId).containsExactly(MEMBER_UID);
    }

    @Test
    void getMembers_noCompany_throws30003() {
        when(companyRepository.findByOwnerUserId(OWNER_UID)).thenReturn(Optional.empty());
        when(memberRepository.findFirstByUserId(OWNER_UID)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.getMembers(OWNER_UID))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(30003));
    }

    // ------------------------------------------------------------------ addMember

    @Test
    void addMember_success_insertsNotifiesAndReturnsMaskedMember() {
        when(companyRepository.findByOwnerUserId(OWNER_UID)).thenReturn(Optional.of(company()));
        when(userClient.findByPhone(PHONE)).thenReturn(Optional.of(user(TARGET_UID, "HR")));
        when(memberRepository.existsByCompanyIdAndUserId(COMPANY_ID, TARGET_UID)).thenReturn(false);
        when(memberRepository.insert(COMPANY_ID, TARGET_UID, PHONE, "小招"))
                .thenReturn(member(TARGET_UID, PHONE, "小招"));

        MemberItem item = service.addMember(OWNER_UID, " " + PHONE + " ");

        assertThat(item.userId()).isEqualTo(TARGET_UID);
        assertThat(item.phone()).isEqualTo("139****5678");
        assertThat(item.nickname()).isEqualTo("小招");
        assertThat(item.joinedAt()).isNotNull();
        verify(memberRepository).insert(COMPANY_ID, TARGET_UID, PHONE, "小招");
        verify(eventPublisher).notifyUser(TARGET_UID, "COMPANY_MEMBER", "已加入企业",
                "您已被加入《某某科技》招聘团队");
    }

    @Test
    void addMember_invalidPhone_throws10002BeforeAnyQuery() {
        for (String phone : new String[]{null, "", "12345", "1391234567", "139123456789", "23912345678"}) {
            assertThatThrownBy(() -> service.addMember(OWNER_UID, phone))
                    .as("phone %s", phone)
                    .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(10002));
        }
        verifyNoInteractions(companyRepository, memberRepository, userClient, eventPublisher);
    }

    @Test
    void addMember_userNotFound_throws21001() {
        when(companyRepository.findByOwnerUserId(OWNER_UID)).thenReturn(Optional.of(company()));
        when(userClient.findByPhone(PHONE)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.addMember(OWNER_UID, PHONE))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(21001));
        verify(memberRepository, never()).insert(anyLong(), anyLong(), anyString(), anyString());
        verifyNoInteractions(eventPublisher);
    }

    @Test
    void addMember_targetSeeker_throws30012() {
        when(companyRepository.findByOwnerUserId(OWNER_UID)).thenReturn(Optional.of(company()));
        when(userClient.findByPhone(PHONE)).thenReturn(Optional.of(user(TARGET_UID, "SEEKER")));

        assertThatThrownBy(() -> service.addMember(OWNER_UID, PHONE))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(30012));
        verify(memberRepository, never()).insert(anyLong(), anyLong(), anyString(), anyString());
        verifyNoInteractions(eventPublisher);
    }

    @Test
    void addMember_targetIsOwner_throws30010() {
        when(companyRepository.findByOwnerUserId(OWNER_UID)).thenReturn(Optional.of(company()));
        when(userClient.findByPhone(PHONE)).thenReturn(Optional.of(user(OWNER_UID, "HR")));

        assertThatThrownBy(() -> service.addMember(OWNER_UID, PHONE))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(30010));
        verify(memberRepository, never()).insert(anyLong(), anyLong(), anyString(), anyString());
        verifyNoInteractions(eventPublisher);
    }

    @Test
    void addMember_alreadyMember_throws30010() {
        when(companyRepository.findByOwnerUserId(OWNER_UID)).thenReturn(Optional.of(company()));
        when(userClient.findByPhone(PHONE)).thenReturn(Optional.of(user(TARGET_UID, "HR")));
        when(memberRepository.existsByCompanyIdAndUserId(COMPANY_ID, TARGET_UID)).thenReturn(true);

        assertThatThrownBy(() -> service.addMember(OWNER_UID, PHONE))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(30010));
        verify(memberRepository, never()).insert(anyLong(), anyLong(), anyString(), anyString());
        verifyNoInteractions(eventPublisher);
    }

    @Test
    void addMember_callerIsMemberOnly_throws20003() {
        when(companyRepository.findByOwnerUserId(MEMBER_UID)).thenReturn(Optional.empty());
        when(memberRepository.existsByUserId(MEMBER_UID)).thenReturn(true);

        assertThatThrownBy(() -> service.addMember(MEMBER_UID, PHONE))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(20003));
        verifyNoInteractions(userClient, eventPublisher);
    }

    @Test
    void addMember_callerHasNoCompany_throws30003() {
        when(companyRepository.findByOwnerUserId(OWNER_UID)).thenReturn(Optional.empty());
        when(memberRepository.existsByUserId(OWNER_UID)).thenReturn(false);

        assertThatThrownBy(() -> service.addMember(OWNER_UID, PHONE))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(30003));
        verifyNoInteractions(userClient, eventPublisher);
    }

    // ------------------------------------------------------------------ removeMember

    @Test
    void removeMember_success_returnsRemovedTrue() {
        when(companyRepository.findByOwnerUserId(OWNER_UID)).thenReturn(Optional.of(company()));
        when(memberRepository.deleteByCompanyIdAndUserId(COMPANY_ID, MEMBER_UID)).thenReturn(1);

        RemoveMemberResponse response = service.removeMember(OWNER_UID, MEMBER_UID);

        assertThat(response.removed()).isTrue();
        assertThat(response.userId()).isEqualTo(MEMBER_UID);
    }

    @Test
    void removeMember_notFound_throws30011() {
        when(companyRepository.findByOwnerUserId(OWNER_UID)).thenReturn(Optional.of(company()));
        when(memberRepository.deleteByCompanyIdAndUserId(COMPANY_ID, 999L)).thenReturn(0);

        assertThatThrownBy(() -> service.removeMember(OWNER_UID, 999L))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(30011));
    }

    @Test
    void removeMember_callerIsMemberOnly_throws20003() {
        when(companyRepository.findByOwnerUserId(MEMBER_UID)).thenReturn(Optional.empty());
        when(memberRepository.existsByUserId(MEMBER_UID)).thenReturn(true);

        assertThatThrownBy(() -> service.removeMember(MEMBER_UID, TARGET_UID))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(20003));
        verify(memberRepository, never()).deleteByCompanyIdAndUserId(anyLong(), anyLong());
    }

    @Test
    void maskPhone_keepsFirst3AndLast4() {
        assertThat(CompanyMemberService.maskPhone("13912345678")).isEqualTo("139****5678");
        assertThat(CompanyMemberService.maskPhone("  13800001111 ")).isEqualTo("138****1111");
        assertThat(CompanyMemberService.maskPhone(null)).isNull();
        assertThat(CompanyMemberService.maskPhone("12345")).isEqualTo("****");
    }
}
