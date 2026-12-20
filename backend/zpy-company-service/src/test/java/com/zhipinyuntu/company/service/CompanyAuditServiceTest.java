package com.zhipinyuntu.company.service;

import com.zhipinyuntu.common.error.BizException;
import com.zhipinyuntu.common.mq.EventPublisher;
import com.zhipinyuntu.common.result.PageResult;
import com.zhipinyuntu.common.storage.S3StorageClient;
import com.zhipinyuntu.company.domain.CertStatus;
import com.zhipinyuntu.company.domain.Company;
import com.zhipinyuntu.company.domain.CompanyAudit;
import com.zhipinyuntu.company.domain.QualFile;
import com.zhipinyuntu.company.dto.AuditDetailResponse;
import com.zhipinyuntu.company.dto.AuditListItem;
import com.zhipinyuntu.company.dto.CompanyResponse;
import com.zhipinyuntu.company.repository.CompanyAuditRepository;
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
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * CompanyAuditService 单测：审核队列默认参数/关键字转义/分页边界、审核详情预签名 URL、
 * 通过/驳回状态守卫（30005）与 Kafka 通知内容（COMPANY_AUDIT）。
 */
@ExtendWith(MockitoExtension.class)
class CompanyAuditServiceTest {

    private static final long ADMIN_UID = 1L;
    private static final long OWNER_UID = 42L;
    private static final long COMPANY_ID = 7L;

    @Mock
    private CompanyRepository companyRepository;

    @Mock
    private CompanyAuditRepository auditRepository;

    @Mock
    private S3StorageClient s3StorageClient;

    @Mock
    private EventPublisher eventPublisher;

    private CompanyAuditService service;

    @BeforeEach
    void setUp() {
        service = new CompanyAuditService(companyRepository, auditRepository, s3StorageClient, eventPublisher);
    }

    private static Company company(CertStatus status) {
        OffsetDateTime now = OffsetDateTime.now();
        return new Company(COMPANY_ID, OWNER_UID, "某某科技", "91310000XXXX", "互联网", "100-499人", "上海",
                "张江路1号", "简介", null,
                List.of(new QualFile("company/cert/a.pdf", "营业执照.pdf")), status, null,
                status == CertStatus.REVIEWING ? now : null, null, null, now, now,
                false, null, null);
    }

    @Test
    void listAudits_defaultsToReviewingPage1PageSize10() {
        when(companyRepository.countAudits("REVIEWING", null)).thenReturn(0L);

        PageResult<AuditListItem> result = service.listAudits(null, 1, 10, null);

        assertThat(result.total()).isZero();
        assertThat(result.page()).isEqualTo(1);
        assertThat(result.pageSize()).isEqualTo(10);
        assertThat(result.items()).isEmpty();
        verify(companyRepository).countAudits("REVIEWING", null);
        verify(companyRepository, never()).listAudits(anyString(), any(), anyInt(), anyLong());
    }

    @Test
    void listAudits_blankStatusFallsBackToReviewing() {
        when(companyRepository.countAudits("REVIEWING", null)).thenReturn(1L);
        AuditListItem item = new AuditListItem(COMPANY_ID, "某某科技", "91310000XXXX", "互联网", "100-499人",
                "上海", "REVIEWING", OffsetDateTime.now(), null, false);
        when(companyRepository.listAudits("REVIEWING", null, 10, 0L)).thenReturn(List.of(item));

        PageResult<AuditListItem> result = service.listAudits("  ", 0, 0, null);

        assertThat(result.page()).isEqualTo(1);
        assertThat(result.pageSize()).isEqualTo(10);
        assertThat(result.items()).containsExactly(item);
    }

    @Test
    void listAudits_keywordEscapedAndPaged() {
        when(companyRepository.countAudits("APPROVED", "%科技\\%%")).thenReturn(0L);

        PageResult<AuditListItem> result = service.listAudits("approved", 2, 5, " 科技% ");

        assertThat(result.page()).isEqualTo(2);
        assertThat(result.pageSize()).isEqualTo(5);
        verify(companyRepository).countAudits("APPROVED", "%科技\\%%");
    }

    @Test
    void listAudits_keywordUnderscoreAndBackslashEscaped() {
        assertThat(CompanyAuditService.toLikePattern("a_b\\c")).isEqualTo("%a\\_b\\\\c%");
        assertThat(CompanyAuditService.toLikePattern("  ")).isNull();
    }

    @Test
    void listAudits_pageSizeClampedTo100() {
        when(companyRepository.countAudits("REVIEWING", null)).thenReturn(0L);

        PageResult<AuditListItem> result = service.listAudits("REVIEWING", 1, 500, null);

        assertThat(result.pageSize()).isEqualTo(100);
    }

    @Test
    void listAudits_invalidStatus_throws10002() {
        assertThatThrownBy(() -> service.listAudits("UNKNOWN", 1, 10, null))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(10002));
    }

    @Test
    void getAuditDetail_notFound_throws30003() {
        when(companyRepository.findById(COMPANY_ID)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.getAuditDetail(COMPANY_ID))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(30003));
    }

    @Test
    void getAuditDetail_returnsCompanyPresignedUrlsAndAudits() {
        when(companyRepository.findById(COMPANY_ID)).thenReturn(Optional.of(company(CertStatus.REVIEWING)));
        when(s3StorageClient.presignedGetUrl("company/cert/a.pdf", 600))
                .thenReturn("http://127.0.0.1:9000/zpy/company/cert/a.pdf?X-Amz-Signature=abc");
        OffsetDateTime now = OffsetDateTime.now();
        when(auditRepository.findByCompanyId(COMPANY_ID))
                .thenReturn(List.of(new CompanyAudit(3L, COMPANY_ID, "SUBMIT", null, OWNER_UID, now)));

        AuditDetailResponse detail = service.getAuditDetail(COMPANY_ID);

        assertThat(detail.company().id()).isEqualTo(COMPANY_ID);
        assertThat(detail.qualFileUrls()).hasSize(1);
        assertThat(detail.qualFileUrls().get(0).fileKey()).isEqualTo("company/cert/a.pdf");
        assertThat(detail.qualFileUrls().get(0).fileName()).isEqualTo("营业执照.pdf");
        assertThat(detail.qualFileUrls().get(0).url()).contains("X-Amz-Signature");
        assertThat(detail.audits()).hasSize(1);
        assertThat(detail.audits().get(0).action()).isEqualTo("SUBMIT");
        assertThat(detail.audits().get(0).auditorId()).isEqualTo(OWNER_UID);
    }

    @Test
    void approve_notFound_throws30003() {
        when(companyRepository.findByIdForUpdate(COMPANY_ID)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.approve(COMPANY_ID, ADMIN_UID))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(30003));
    }

    @Test
    void approve_notReviewing_throws30005() {
        for (CertStatus status : new CertStatus[]{CertStatus.DRAFT, CertStatus.APPROVED, CertStatus.REJECTED}) {
            when(companyRepository.findByIdForUpdate(COMPANY_ID)).thenReturn(Optional.of(company(status)));
            assertThatThrownBy(() -> service.approve(COMPANY_ID, ADMIN_UID))
                    .as("status %s", status)
                    .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(30005));
        }
        verify(companyRepository, never()).markApproved(anyLong(), anyLong());
        verify(eventPublisher, never()).notifyUser(anyLong(), anyString(), anyString(), anyString());
    }

    @Test
    void approve_success_updatesWritesAuditAndNotifiesOwner() {
        when(companyRepository.findByIdForUpdate(COMPANY_ID))
                .thenReturn(Optional.of(company(CertStatus.REVIEWING)));
        when(companyRepository.findById(COMPANY_ID)).thenReturn(Optional.of(company(CertStatus.APPROVED)));

        CompanyResponse response = service.approve(COMPANY_ID, ADMIN_UID);

        assertThat(response.certStatus()).isEqualTo("APPROVED");
        verify(companyRepository).markApproved(COMPANY_ID, ADMIN_UID);
        verify(auditRepository).insert(COMPANY_ID, "APPROVE", null, ADMIN_UID);
        verify(eventPublisher).notifyUser(OWNER_UID, "COMPANY_AUDIT", "企业认证通过",
                "某某科技 的企业认证已通过审核");
    }

    @Test
    void reject_blankReason_throws10002() {
        for (String reason : new String[]{null, "", "   "}) {
            assertThatThrownBy(() -> service.reject(COMPANY_ID, ADMIN_UID, reason))
                    .as("reason %s", reason)
                    .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(10002));
        }
        verify(companyRepository, never()).findByIdForUpdate(anyLong());
    }

    @Test
    void reject_notFound_throws30003() {
        when(companyRepository.findByIdForUpdate(COMPANY_ID)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.reject(COMPANY_ID, ADMIN_UID, "资质模糊"))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(30003));
    }

    @Test
    void reject_notReviewing_throws30005() {
        when(companyRepository.findByIdForUpdate(COMPANY_ID))
                .thenReturn(Optional.of(company(CertStatus.APPROVED)));

        assertThatThrownBy(() -> service.reject(COMPANY_ID, ADMIN_UID, "资质模糊"))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(30005));
        verify(companyRepository, never()).markRejected(anyLong(), anyLong(), anyString());
        verify(eventPublisher, never()).notifyUser(anyLong(), anyString(), anyString(), anyString());
    }

    @Test
    void reject_success_setsRejectedWritesAuditAndNotifiesOwner() {
        when(companyRepository.findByIdForUpdate(COMPANY_ID))
                .thenReturn(Optional.of(company(CertStatus.REVIEWING)));
        Company rejected = new Company(COMPANY_ID, OWNER_UID, "某某科技", "91310000XXXX", "互联网", "100-499人",
                "上海", "张江路1号", "简介", null,
                List.of(new QualFile("company/cert/a.pdf", "营业执照.pdf")), CertStatus.REJECTED, "资质模糊",
                OffsetDateTime.now(), OffsetDateTime.now(), ADMIN_UID, OffsetDateTime.now(), OffsetDateTime.now(),
                false, null, null);
        when(companyRepository.findById(COMPANY_ID)).thenReturn(Optional.of(rejected));

        CompanyResponse response = service.reject(COMPANY_ID, ADMIN_UID, " 资质模糊 ");

        assertThat(response.certStatus()).isEqualTo("REJECTED");
        assertThat(response.rejectReason()).isEqualTo("资质模糊");
        verify(companyRepository).markRejected(COMPANY_ID, ADMIN_UID, "资质模糊");
        verify(auditRepository).insert(COMPANY_ID, "REJECT", "资质模糊", ADMIN_UID);
        ArgumentCaptor<String> contentCaptor = ArgumentCaptor.forClass(String.class);
        verify(eventPublisher).notifyUser(eq(OWNER_UID), eq("COMPANY_AUDIT"), eq("企业认证被驳回"),
                contentCaptor.capture());
        assertThat(contentCaptor.getValue()).isEqualTo("驳回原因：资质模糊");
    }
}
