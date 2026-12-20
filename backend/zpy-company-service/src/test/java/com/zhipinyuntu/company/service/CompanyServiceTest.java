package com.zhipinyuntu.company.service;

import com.zhipinyuntu.common.error.BizException;
import com.zhipinyuntu.company.domain.CertStatus;
import com.zhipinyuntu.company.domain.Company;
import com.zhipinyuntu.company.domain.CompanyMember;
import com.zhipinyuntu.company.domain.QualFile;
import com.zhipinyuntu.company.dto.CompanyPublicResponse;
import com.zhipinyuntu.company.dto.CompanyResponse;
import com.zhipinyuntu.company.dto.UpdateCompanyRequest;
import com.zhipinyuntu.company.repository.CompanyAuditRepository;
import com.zhipinyuntu.company.repository.CompanyMemberRepository;
import com.zhipinyuntu.company.repository.CompanyRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * CompanyService 单测：资料新建/更新状态守卫、提交认证状态机与错误码分支（30002/30003/30004/30005）、
 * 企业主页仅 APPROVED 可见；M5：mine 的 owner/member/null 语义、成员调用写操作 20003。
 */
@ExtendWith(MockitoExtension.class)
class CompanyServiceTest {

    private static final long UID = 42L;
    private static final long COMPANY_ID = 7L;

    @Mock
    private CompanyRepository companyRepository;

    @Mock
    private CompanyAuditRepository auditRepository;

    @Mock
    private CompanyMemberRepository memberRepository;

    private CompanyService service;

    @BeforeEach
    void setUp() {
        service = new CompanyService(companyRepository, auditRepository, memberRepository);
    }

    private static Company company(CertStatus status, String rejectReason, List<QualFile> qualFiles) {
        return company(status, rejectReason, qualFiles, false);
    }

    private static Company company(CertStatus status, String rejectReason, List<QualFile> qualFiles,
                                   boolean frozen) {
        OffsetDateTime now = OffsetDateTime.now();
        return new Company(COMPANY_ID, UID, "某某科技", "91310000XXXX", "互联网", "100-499人", "上海",
                "张江路1号", "简介", "https://logo.example.com/a.png", qualFiles, status, rejectReason,
                status == CertStatus.REVIEWING ? now : null, null, null, now, now,
                frozen, frozen ? now : null, frozen ? "验收测试" : null);
    }

    private static UpdateCompanyRequest request(String name, String creditCode, String city,
                                                List<QualFile> qualFiles) {
        return new UpdateCompanyRequest(name, creditCode, "互联网", "100-499人", city, "张江路1号", "简介",
                null, qualFiles);
    }

    @Test
    void getMine_noCompanyAndNotMember_returnsNull() {
        when(companyRepository.findByOwnerUserId(UID)).thenReturn(Optional.empty());
        when(memberRepository.findFirstByUserId(UID)).thenReturn(Optional.empty());

        assertThat(service.getMine(UID)).isNull();
    }

    @Test
    void getMine_existingOwner_returnsResponseWithOwnerRoleAndEmptyQualFilesWhenNull() {
        when(companyRepository.findByOwnerUserId(UID)).thenReturn(Optional.of(company(CertStatus.DRAFT, null, null)));

        CompanyResponse response = service.getMine(UID);

        assertThat(response.id()).isEqualTo(COMPANY_ID);
        assertThat(response.certStatus()).isEqualTo("DRAFT");
        assertThat(response.qualFiles()).isEmpty();
        assertThat(response.myRole()).isEqualTo("OWNER");
        verify(memberRepository, never()).findFirstByUserId(anyLong());
    }

    @Test
    void getMine_member_returnsMemberCompanyWithMemberRole() {
        OffsetDateTime now = OffsetDateTime.now();
        when(companyRepository.findByOwnerUserId(UID)).thenReturn(Optional.empty());
        when(memberRepository.findFirstByUserId(UID))
                .thenReturn(Optional.of(new CompanyMember(3L, COMPANY_ID, UID, "13912345678", "小招", now)));
        when(companyRepository.findById(COMPANY_ID))
                .thenReturn(Optional.of(company(CertStatus.APPROVED, null, List.of())));

        CompanyResponse response = service.getMine(UID);

        assertThat(response).isNotNull();
        assertThat(response.id()).isEqualTo(COMPANY_ID);
        assertThat(response.ownerUserId()).isEqualTo(UID);
        assertThat(response.myRole()).isEqualTo("MEMBER");
    }

    @Test
    void getMine_memberButCompanyMissing_returnsNull() {
        OffsetDateTime now = OffsetDateTime.now();
        when(companyRepository.findByOwnerUserId(UID)).thenReturn(Optional.empty());
        when(memberRepository.findFirstByUserId(UID))
                .thenReturn(Optional.of(new CompanyMember(3L, COMPANY_ID, UID, "13912345678", "小招", now)));
        when(companyRepository.findById(COMPANY_ID)).thenReturn(Optional.empty());

        assertThat(service.getMine(UID)).isNull();
    }

    @Test
    void saveMine_memberOnly_throws20003AndNeverInserts() {
        when(companyRepository.findByOwnerUserIdForUpdate(UID)).thenReturn(Optional.empty());
        when(memberRepository.existsByUserId(UID)).thenReturn(true);

        assertThatThrownBy(() -> service.saveMine(UID, request("某某科技", "91310000XXXX", "上海", null)))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(20003));
        verify(companyRepository, never()).insert(anyLong(), any(), any(), any(), any(), any(), any(), any(),
                any(), any(), any());
    }

    @Test
    void saveMine_noCompany_createsDraft() {
        UpdateCompanyRequest req = request(" 某某科技 ", "91310000XXXX", "上海",
                List.of(new QualFile("company/cert/a.pdf", "营业执照.pdf")));
        when(companyRepository.findByOwnerUserIdForUpdate(UID)).thenReturn(Optional.empty());
        when(companyRepository.insert(eq(UID), eq("某某科技"), eq("91310000XXXX"), eq("互联网"), eq("100-499人"),
                eq("上海"), eq("张江路1号"), eq("简介"), isNull(), any(), eq("DRAFT"))).thenReturn(COMPANY_ID);
        when(companyRepository.findById(COMPANY_ID)).thenReturn(Optional.of(company(CertStatus.DRAFT, null,
                req.qualFiles())));

        CompanyResponse response = service.saveMine(UID, req);

        assertThat(response.certStatus()).isEqualTo("DRAFT");
        assertThat(response.name()).isEqualTo("某某科技");
        verify(companyRepository).insert(eq(UID), eq("某某科技"), eq("91310000XXXX"), eq("互联网"), eq("100-499人"),
                eq("上海"), eq("张江路1号"), eq("简介"), isNull(),
                eq(List.of(new QualFile("company/cert/a.pdf", "营业执照.pdf"))), eq("DRAFT"));
    }

    @Test
    void saveMine_reviewing_throws30005() {
        when(companyRepository.findByOwnerUserIdForUpdate(UID))
                .thenReturn(Optional.of(company(CertStatus.REVIEWING, null, List.of())));
        UpdateCompanyRequest req = request("某某科技", "91310000XXXX", "上海", List.of());

        assertThatThrownBy(() -> service.saveMine(UID, req))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(30005));
        verify(companyRepository, never()).updateProfile(anyLong(), any(), any(), any(), any(), any(), any(), any(),
                any(), any());
    }

    @Test
    void saveMine_approved_throws30005() {
        when(companyRepository.findByOwnerUserIdForUpdate(UID))
                .thenReturn(Optional.of(company(CertStatus.APPROVED, null, List.of())));

        assertThatThrownBy(() -> service.saveMine(UID, request("某某科技", "91310000XXXX", "上海", null)))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(30005));
    }

    @Test
    void saveMine_rejected_allowsUpdate_andKeepsLogoAndQualFilesWhenOmitted() {
        List<QualFile> existingFiles = List.of(new QualFile("company/cert/old.pdf", "旧执照.pdf"));
        Company existing = company(CertStatus.REJECTED, "资质模糊", existingFiles);
        when(companyRepository.findByOwnerUserIdForUpdate(UID)).thenReturn(Optional.of(existing));
        UpdateCompanyRequest req = new UpdateCompanyRequest("新名称", "91310000YYYY", "互联网", "100-499人",
                "上海", "新地址", "新简介", null, null);
        Company updated = new Company(COMPANY_ID, UID, "新名称", "91310000YYYY", "互联网", "100-499人", "上海",
                "新地址", "新简介", existing.logoUrl(), existingFiles, CertStatus.REJECTED, "资质模糊",
                null, null, null, existing.createdAt(), existing.updatedAt(), false, null, null);
        when(companyRepository.findById(COMPANY_ID)).thenReturn(Optional.of(updated));

        CompanyResponse response = service.saveMine(UID, req);

        assertThat(response.name()).isEqualTo("新名称");
        verify(companyRepository).updateProfile(COMPANY_ID, "新名称", "91310000YYYY", "互联网", "100-499人",
                "上海", "新地址", "新简介", existing.logoUrl(), existingFiles);
    }

    @Test
    void saveMine_invalidQualFileKey_throws10002() {
        UpdateCompanyRequest req = request("某某科技", "91310000XXXX", "上海",
                List.of(new QualFile(" ", "x.pdf")));

        assertThatThrownBy(() -> service.saveMine(UID, req))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(10002));
        verify(companyRepository, never()).findByOwnerUserIdForUpdate(anyLong());
    }

    @Test
    void submitMine_noCompany_throws30003() {
        when(companyRepository.findByOwnerUserIdForUpdate(UID)).thenReturn(Optional.empty());
        when(memberRepository.existsByUserId(UID)).thenReturn(false);

        assertThatThrownBy(() -> service.submitMine(UID))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(30003));
    }

    @Test
    void submitMine_memberOnly_throws20003() {
        when(companyRepository.findByOwnerUserIdForUpdate(UID)).thenReturn(Optional.empty());
        when(memberRepository.existsByUserId(UID)).thenReturn(true);

        assertThatThrownBy(() -> service.submitMine(UID))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(20003));
        verify(companyRepository, never()).markSubmitted(anyLong());
    }

    @Test
    void submitMine_reviewing_throws30002() {
        when(companyRepository.findByOwnerUserIdForUpdate(UID))
                .thenReturn(Optional.of(company(CertStatus.REVIEWING, null, List.of(new QualFile("k", "f")))));

        assertThatThrownBy(() -> service.submitMine(UID))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(30002));
        verify(companyRepository, never()).markSubmitted(anyLong());
    }

    @Test
    void submitMine_approved_throws30005() {
        when(companyRepository.findByOwnerUserIdForUpdate(UID))
                .thenReturn(Optional.of(company(CertStatus.APPROVED, null, List.of(new QualFile("k", "f")))));

        assertThatThrownBy(() -> service.submitMine(UID))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(30005));
        verify(companyRepository, never()).markSubmitted(anyLong());
    }

    @Test
    void submitMine_missingCreditCode_throws30004() {
        Company incomplete = new Company(COMPANY_ID, UID, "某某科技", " ", "互联网", "100-499人", "上海",
                "张江路1号", "简介", null, List.of(new QualFile("k", "f")), CertStatus.DRAFT, null,
                null, null, null, OffsetDateTime.now(), OffsetDateTime.now(), false, null, null);
        when(companyRepository.findByOwnerUserIdForUpdate(UID)).thenReturn(Optional.of(incomplete));

        assertThatThrownBy(() -> service.submitMine(UID))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(30004));
        verify(companyRepository, never()).markSubmitted(anyLong());
    }

    @Test
    void submitMine_emptyQualFiles_throws30004() {
        when(companyRepository.findByOwnerUserIdForUpdate(UID))
                .thenReturn(Optional.of(company(CertStatus.DRAFT, null, List.of())));

        assertThatThrownBy(() -> service.submitMine(UID))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(30004));
    }

    @Test
    void submitMine_missingCity_throws30004() {
        Company incomplete = new Company(COMPANY_ID, UID, "某某科技", "91310000XXXX", "互联网", "100-499人", null,
                "张江路1号", "简介", null, List.of(new QualFile("k", "f")), CertStatus.DRAFT, null,
                null, null, null, OffsetDateTime.now(), OffsetDateTime.now(), false, null, null);
        when(companyRepository.findByOwnerUserIdForUpdate(UID)).thenReturn(Optional.of(incomplete));

        assertThatThrownBy(() -> service.submitMine(UID))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(30004));
    }

    @Test
    void submitMine_success_setsReviewing_clearsRejectReason_andWritesSubmitAudit() {
        Company rejected = company(CertStatus.REJECTED, "资质模糊", List.of(new QualFile("company/cert/a.pdf", "a.pdf")));
        when(companyRepository.findByOwnerUserIdForUpdate(UID)).thenReturn(Optional.of(rejected));
        Company reviewing = new Company(COMPANY_ID, UID, rejected.name(), rejected.creditCode(), rejected.industry(),
                rejected.scale(), rejected.city(), rejected.address(), rejected.description(), rejected.logoUrl(),
                rejected.qualFiles(), CertStatus.REVIEWING, null, OffsetDateTime.now(), null, null,
                rejected.createdAt(), OffsetDateTime.now(), false, null, null);
        when(companyRepository.findById(COMPANY_ID)).thenReturn(Optional.of(reviewing));

        CompanyResponse response = service.submitMine(UID);

        assertThat(response.certStatus()).isEqualTo("REVIEWING");
        assertThat(response.rejectReason()).isNull();
        assertThat(response.submittedAt()).isNotNull();
        verify(companyRepository).markSubmitted(COMPANY_ID);
        verify(auditRepository).insert(COMPANY_ID, "SUBMIT", null, UID);
    }

    @Test
    void getPublicCompany_notFound_throws30003() {
        when(companyRepository.findById(999L)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.getPublicCompany(999L))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(30003));
    }

    @Test
    void getPublicCompany_notApproved_throws30003() {
        for (CertStatus status : new CertStatus[]{CertStatus.DRAFT, CertStatus.REVIEWING, CertStatus.REJECTED}) {
            when(companyRepository.findById(COMPANY_ID))
                    .thenReturn(Optional.of(company(status, null, List.of())));
            assertThatThrownBy(() -> service.getPublicCompany(COMPANY_ID))
                    .as("status %s", status)
                    .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(30003));
        }
    }

    @Test
    void getPublicCompany_frozen_throws30003() {
        when(companyRepository.findById(COMPANY_ID))
                .thenReturn(Optional.of(company(CertStatus.APPROVED, null, List.of(), true)));

        assertThatThrownBy(() -> service.getPublicCompany(COMPANY_ID))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(30003));
    }

    @Test
    void getMine_frozen_returnsFrozenFields() {
        when(companyRepository.findByOwnerUserId(UID))
                .thenReturn(Optional.of(company(CertStatus.APPROVED, null, List.of(), true)));

        CompanyResponse response = service.getMine(UID);

        assertThat(response.frozen()).isTrue();
        assertThat(response.frozenReason()).isEqualTo("验收测试");
        assertThat(response.frozenAt()).isNotNull();
    }

    @Test
    void getPublicCompany_approved_returnsPublicFields() {
        when(companyRepository.findById(COMPANY_ID)).thenReturn(Optional.of(company(CertStatus.APPROVED, null, null)));

        CompanyPublicResponse response = service.getPublicCompany(COMPANY_ID);

        assertThat(response.id()).isEqualTo(COMPANY_ID);
        assertThat(response.name()).isEqualTo("某某科技");
        assertThat(response.industry()).isEqualTo("互联网");
        assertThat(response.scale()).isEqualTo("100-499人");
        assertThat(response.city()).isEqualTo("上海");
        assertThat(response.address()).isEqualTo("张江路1号");
        assertThat(response.description()).isEqualTo("简介");
        assertThat(response.logoUrl()).isEqualTo("https://logo.example.com/a.png");
    }
}
