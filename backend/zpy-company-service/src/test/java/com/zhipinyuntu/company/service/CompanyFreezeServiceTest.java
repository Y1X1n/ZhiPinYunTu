package com.zhipinyuntu.company.service;

import com.zhipinyuntu.common.error.BizException;
import com.zhipinyuntu.common.mq.EventPublisher;
import com.zhipinyuntu.company.domain.CertStatus;
import com.zhipinyuntu.company.domain.Company;
import com.zhipinyuntu.company.domain.QualFile;
import com.zhipinyuntu.company.dto.CompanyResponse;
import com.zhipinyuntu.company.error.CompanyErrorCode;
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
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * CompanyFreezeService 单测（M6_CONTRACTS §3）：冻结/解冻状态写入、幂等重复调用、不存在 30003、
 * owner 通知（COMPANY_FROZEN 含原因 / 默认「平台风控」，COMPANY_UNFROZEN）与错误码 30013 登记。
 */
@ExtendWith(MockitoExtension.class)
class CompanyFreezeServiceTest {

    private static final long OWNER_UID = 42L;
    private static final long COMPANY_ID = 7L;

    @Mock
    private CompanyRepository companyRepository;

    @Mock
    private EventPublisher eventPublisher;

    private CompanyFreezeService service;

    @BeforeEach
    void setUp() {
        service = new CompanyFreezeService(companyRepository, eventPublisher);
    }

    private static Company company(boolean frozen, String reason, OffsetDateTime frozenAt) {
        OffsetDateTime now = OffsetDateTime.now();
        return new Company(COMPANY_ID, OWNER_UID, "某某科技", "91310000XXXX", "互联网", "100-499人", "上海",
                "张江路1号", "简介", null,
                List.of(new QualFile("company/cert/a.pdf", "营业执照.pdf")), CertStatus.APPROVED, null,
                now, now, null, now, now, frozen, frozenAt, reason);
    }

    @Test
    void companyFrozenErrorCode_is30013() {
        assertThat(CompanyErrorCode.COMPANY_FROZEN.code()).isEqualTo(30013);
        assertThat(CompanyErrorCode.COMPANY_FROZEN.message()).isEqualTo("企业已被冻结，暂不可发布职位");
    }

    @Test
    void freeze_success_setsFrozenReasonAndNotifiesOwner() {
        OffsetDateTime frozenAt = OffsetDateTime.now();
        when(companyRepository.findByIdForUpdate(COMPANY_ID))
                .thenReturn(Optional.of(company(false, null, null)));
        when(companyRepository.findById(COMPANY_ID))
                .thenReturn(Optional.of(company(true, "验收测试", frozenAt)));

        CompanyResponse response = service.freeze(COMPANY_ID, " 验收测试 ");

        assertThat(response.frozen()).isTrue();
        assertThat(response.frozenReason()).isEqualTo("验收测试");
        assertThat(response.frozenAt()).isEqualTo(frozenAt);
        verify(companyRepository).markFrozen(COMPANY_ID, "验收测试");
        verify(eventPublisher).notifyUser(OWNER_UID, "COMPANY_FROZEN", "企业账号已被冻结",
                "冻结原因：验收测试");
    }

    @Test
    void freeze_blankOrMissingReason_markFrozenWithNullAndNotifyDefaultReason() {
        for (String reason : new String[]{null, "", "   "}) {
            when(companyRepository.findByIdForUpdate(COMPANY_ID))
                    .thenReturn(Optional.of(company(false, null, null)));
            when(companyRepository.findById(COMPANY_ID))
                    .thenReturn(Optional.of(company(true, null, OffsetDateTime.now())));

            CompanyResponse response = service.freeze(COMPANY_ID, reason);

            assertThat(response.frozen()).isTrue();
            assertThat(response.frozenReason()).isNull();
            verify(companyRepository).markFrozen(COMPANY_ID, null);
            verify(eventPublisher).notifyUser(OWNER_UID, "COMPANY_FROZEN", "企业账号已被冻结",
                    "冻结原因：平台风控");
            clearInvocations(companyRepository, eventPublisher);
        }
    }

    @Test
    void freeze_notFound_throws30003AndNeverNotifies() {
        when(companyRepository.findByIdForUpdate(COMPANY_ID)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.freeze(COMPANY_ID, "验收测试"))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(30003));
        verify(companyRepository, never()).markFrozen(anyLong(), anyString());
        verifyNoInteractions(eventPublisher);
    }

    @Test
    void freeze_idempotent_repeatedFreezeStillSucceedsAndNotifies() {
        when(companyRepository.findByIdForUpdate(COMPANY_ID))
                .thenReturn(Optional.of(company(true, "验收测试", OffsetDateTime.now())));
        when(companyRepository.findById(COMPANY_ID))
                .thenReturn(Optional.of(company(true, "验收测试", OffsetDateTime.now())));

        CompanyResponse first = service.freeze(COMPANY_ID, "验收测试");
        CompanyResponse second = service.freeze(COMPANY_ID, "验收测试");

        assertThat(first.frozen()).isTrue();
        assertThat(second.frozen()).isTrue();
        verify(companyRepository, times(2)).markFrozen(COMPANY_ID, "验收测试");
        verify(eventPublisher, times(2)).notifyUser(OWNER_UID, "COMPANY_FROZEN", "企业账号已被冻结",
                "冻结原因：验收测试");
    }

    @Test
    void unfreeze_success_clearsFrozenAndNotifiesOwner() {
        when(companyRepository.findByIdForUpdate(COMPANY_ID))
                .thenReturn(Optional.of(company(true, "验收测试", OffsetDateTime.now())));
        when(companyRepository.findById(COMPANY_ID))
                .thenReturn(Optional.of(company(false, null, null)));

        CompanyResponse response = service.unfreeze(COMPANY_ID);

        assertThat(response.frozen()).isFalse();
        assertThat(response.frozenReason()).isNull();
        assertThat(response.frozenAt()).isNull();
        verify(companyRepository).markUnfrozen(COMPANY_ID);
        verify(eventPublisher).notifyUser(OWNER_UID, "COMPANY_UNFROZEN", "企业账号已解冻",
                "您的企业账号已恢复正常");
    }

    @Test
    void unfreeze_notFound_throws30003AndNeverNotifies() {
        when(companyRepository.findByIdForUpdate(COMPANY_ID)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.unfreeze(COMPANY_ID))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(30003));
        verify(companyRepository, never()).markUnfrozen(anyLong());
        verifyNoInteractions(eventPublisher);
    }

    @Test
    void unfreeze_idempotent_alreadyUnfrozenStillSucceeds() {
        when(companyRepository.findByIdForUpdate(COMPANY_ID))
                .thenReturn(Optional.of(company(false, null, null)));
        when(companyRepository.findById(COMPANY_ID))
                .thenReturn(Optional.of(company(false, null, null)));

        CompanyResponse first = service.unfreeze(COMPANY_ID);
        CompanyResponse second = service.unfreeze(COMPANY_ID);

        assertThat(first.frozen()).isFalse();
        assertThat(second.frozen()).isFalse();
        verify(companyRepository, times(2)).markUnfrozen(COMPANY_ID);
        verify(eventPublisher, times(2)).notifyUser(OWNER_UID, "COMPANY_UNFROZEN", "企业账号已解冻",
                "您的企业账号已恢复正常");
    }
}
