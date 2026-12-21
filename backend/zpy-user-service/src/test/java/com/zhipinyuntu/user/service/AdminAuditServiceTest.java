package com.zhipinyuntu.user.service;

import com.zhipinyuntu.user.repository.AdminAuditRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.verify;

/**
 * AdminAuditService 单测（M8 M8-4）：record 委托 repository 写入 admin_audit_events，
 * 动作常量与契约 §1.4 列表一致。
 */
@ExtendWith(MockitoExtension.class)
class AdminAuditServiceTest {

    @Mock
    private AdminAuditRepository adminAuditRepository;

    @Test
    void record_delegatesToRepositoryWithAllFields() {
        AdminAuditService service = new AdminAuditService(adminAuditRepository);

        service.record(1L, AdminAuditService.ACTION_ADMIN_CREATED, 20L, "phone=13800001111, role=AUDITOR");

        verify(adminAuditRepository).insert(1L, "ADMIN_CREATED", 20L, "phone=13800001111, role=AUDITOR");
    }

    @Test
    void record_allowsNullTargetAndDetail() {
        AdminAuditService service = new AdminAuditService(adminAuditRepository);

        service.record(1L, AdminAuditService.ACTION_RISK_CONFIG_UPDATED, null,
                "sensitiveEnabled=true, blockOnHigh=false");

        verify(adminAuditRepository).insert(1L, "RISK_CONFIG_UPDATED", null,
                "sensitiveEnabled=true, blockOnHigh=false");
    }

    @Test
    void actionConstants_matchContract() {
        assertThat(AdminAuditService.ACTION_ADMIN_CREATED).isEqualTo("ADMIN_CREATED");
        assertThat(AdminAuditService.ACTION_ADMIN_STATUS).isEqualTo("ADMIN_STATUS");
        assertThat(AdminAuditService.ACTION_ADMIN_ROLE_CHANGED).isEqualTo("ADMIN_ROLE_CHANGED");
        assertThat(AdminAuditService.ACTION_ADMIN_PASSWORD_RESET).isEqualTo("ADMIN_PASSWORD_RESET");
        assertThat(AdminAuditService.ACTION_ROLE_CREATED).isEqualTo("ROLE_CREATED");
        assertThat(AdminAuditService.ACTION_ROLE_UPDATED).isEqualTo("ROLE_UPDATED");
        assertThat(AdminAuditService.ACTION_ROLE_DELETED).isEqualTo("ROLE_DELETED");
        assertThat(AdminAuditService.ACTION_DICT_CREATED).isEqualTo("DICT_CREATED");
        assertThat(AdminAuditService.ACTION_DICT_UPDATED).isEqualTo("DICT_UPDATED");
        assertThat(AdminAuditService.ACTION_DICT_DELETED).isEqualTo("DICT_DELETED");
        assertThat(AdminAuditService.ACTION_ANNOUNCEMENT_CREATED).isEqualTo("ANNOUNCEMENT_CREATED");
        assertThat(AdminAuditService.ACTION_ANNOUNCEMENT_UPDATED).isEqualTo("ANNOUNCEMENT_UPDATED");
        assertThat(AdminAuditService.ACTION_ANNOUNCEMENT_DELETED).isEqualTo("ANNOUNCEMENT_DELETED");
        assertThat(AdminAuditService.ACTION_RISK_CONFIG_UPDATED).isEqualTo("RISK_CONFIG_UPDATED");
        assertThat(AdminAuditService.ACTION_SENSITIVE_WORD_CREATED).isEqualTo("SENSITIVE_WORD_CREATED");
        assertThat(AdminAuditService.ACTION_SENSITIVE_WORD_UPDATED).isEqualTo("SENSITIVE_WORD_UPDATED");
        assertThat(AdminAuditService.ACTION_SENSITIVE_WORD_DELETED).isEqualTo("SENSITIVE_WORD_DELETED");
        assertThat(AdminAuditService.ACTION_SENSITIVE_WORDS_BATCH).isEqualTo("SENSITIVE_WORDS_BATCH");
    }
}
