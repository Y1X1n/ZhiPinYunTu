package com.zhipinyuntu.talent.development;

import com.zhipinyuntu.common.error.BizException;
import com.zhipinyuntu.talent.audit.TalentAuditService;
import com.zhipinyuntu.talent.auth.TalentAccessGuard;
import com.zhipinyuntu.talent.auth.TalentContext;
import com.zhipinyuntu.talent.development.DevEvidenceGate.GateResult;
import com.zhipinyuntu.talent.development.model.DevModels.EmployeeInfo;
import com.zhipinyuntu.talent.development.model.DevModels.KbPackageInfo;
import com.zhipinyuntu.talent.development.model.DevModels.ProjectInfo;
import com.zhipinyuntu.talent.development.model.DevModels.WishInfo;
import com.zhipinyuntu.talent.development.repository.DevRepository;
import com.zhipinyuntu.talent.development.repository.DevRepository.ProjectInsert;
import com.zhipinyuntu.talent.development.repository.DevRepository.WishInsert;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class DevWishServiceTest {

    private final DevRepository repository = mock(DevRepository.class);
    private final TalentAccessGuard guard = mock(TalentAccessGuard.class);
    private final TalentAuditService auditService = mock(TalentAuditService.class);
    private final DevEvidenceGate evidenceGate = mock(DevEvidenceGate.class);

    private final DevWishService service = new DevWishService(
            repository, guard, auditService, evidenceGate, DevTestFixtures.txManager());

    private final TalentContext selfCtx = DevTestFixtures.context(
            1001L, false, List.of(10L), 77L, "dev:wish_self");

    @BeforeEach
    void setUp() {
        when(guard.requireSelfEmployee()).thenReturn(77L);
        when(guard.require("dev:wish_self")).thenReturn(selfCtx);
        when(repository.maxWishVersionNo(DevTestFixtures.COMPANY_ID, 77L)).thenReturn(0);
        when(repository.insertWish(any())).thenReturn(1001L);
    }

    private static Map<String, Object> validBody() {
        return new java.util.LinkedHashMap<>(Map.of(
                "targetDirection", "投行项目负责人",
                "rotationScope", "LOCAL_ONLY",
                "preferredActions", List.of("TRAINING", "PROJECT_STRETCH")
        ));
    }

    @Test
    void submitMyWishIgnoresSpoofedEmployeeIdAndUsesBoundEmployee() {
        Map<String, Object> body = validBody();
        body.put("employeeId", 999L);
        body.put("sourceType", "MANAGER_RECORDED");
        when(repository.maxWishVersionNo(DevTestFixtures.COMPANY_ID, 77L)).thenReturn(2);

        Map<String, Object> result = service.submitMyWish(body);

        ArgumentCaptor<WishInsert> captor = ArgumentCaptor.forClass(WishInsert.class);
        verify(repository).insertWish(captor.capture());
        WishInsert inserted = captor.getValue();
        assertThat(inserted.employeeId()).isEqualTo(77L);
        assertThat(inserted.companyId()).isEqualTo(DevTestFixtures.COMPANY_ID);
        assertThat(inserted.sourceType()).isEqualTo("EMPLOYEE_SELF");
        assertThat(inserted.recordedBy()).isEqualTo(1001L);
        assertThat(inserted.versionNo()).isEqualTo(3);
        assertThat(inserted.status()).isEqualTo("SUBMITTED");
        assertThat(result.get("employeeId")).isEqualTo(77L);
        assertThat(result.get("versionNo")).isEqualTo(3);

        InOrder order = inOrder(repository);
        order.verify(repository).advisoryLock("dev-wish:77");
        order.verify(repository).insertWish(any());
    }

    @Test
    void submitMyWishDefaultsValidUntilTo180Days() {
        Map<String, Object> result = service.submitMyWish(validBody());
        assertThat(result.get("validUntil")).isEqualTo(LocalDate.now().plusDays(180).toString());
    }

    @Test
    void submitMyWishRejectsMissingBothTargetFieldsWith46002() {
        Map<String, Object> body = validBody();
        body.remove("targetDirection");
        body.put("targetPositionId", "  ");
        assertBizCode(() -> service.submitMyWish(body), 46002);
        verify(repository, never()).insertWish(any());
    }

    @Test
    void submitMyWishRejectsInvalidRotationScopeWith46002() {
        Map<String, Object> body = validBody();
        body.put("rotationScope", "ANYWHERE");
        assertBizCode(() -> service.submitMyWish(body), 46002);

        body.remove("rotationScope");
        assertBizCode(() -> service.submitMyWish(body), 46002);
    }

    @Test
    void submitMyWishRejectsEmptyOrIllegalPreferredActionsWith46002() {
        Map<String, Object> body1 = validBody();
        body1.put("preferredActions", List.of());
        assertBizCode(() -> service.submitMyWish(body1), 46002);

        Map<String, Object> body2 = validBody();
        body2.put("preferredActions", List.of("PROMOTE"));
        assertBizCode(() -> service.submitMyWish(body2), 46002);
    }

    @Test
    void submitMyWishValidatesValidUntilWindowInclusive() {
        LocalDate today = LocalDate.now();

        Map<String, Object> tooSoon = validBody();
        tooSoon.put("validUntil", today.plusDays(6).toString());
        assertBizCode(() -> service.submitMyWish(tooSoon), 46002);

        Map<String, Object> tooLate = validBody();
        tooLate.put("validUntil", today.plusDays(731).toString());
        assertBizCode(() -> service.submitMyWish(tooLate), 46002);

        Map<String, Object> lower = validBody();
        lower.put("validUntil", today.plusDays(7).toString());
        assertThat(service.submitMyWish(lower).get("validUntil")).isEqualTo(today.plusDays(7).toString());

        Map<String, Object> upper = validBody();
        upper.put("validUntil", today.plusDays(730).toString());
        assertThat(service.submitMyWish(upper).get("validUntil")).isEqualTo(today.plusDays(730).toString());
    }

    @Test
    void withdrawMyWishInsertsNewWithdrawnRowWithoutTouchingOldRow() {
        WishInfo latest = DevTestFixtures.wish(50L, 77L, 2, "SUBMITTED", "EMPLOYEE_SELF",
                LocalDate.now().plusDays(100));
        when(repository.findLatestWish(DevTestFixtures.COMPANY_ID, 77L)).thenReturn(latest);
        when(repository.maxWishVersionNo(DevTestFixtures.COMPANY_ID, 77L)).thenReturn(2);

        Map<String, Object> result = service.withdrawMyWish();

        ArgumentCaptor<WishInsert> captor = ArgumentCaptor.forClass(WishInsert.class);
        verify(repository).insertWish(captor.capture());
        WishInsert w = captor.getValue();
        assertThat(w.status()).isEqualTo("WITHDRAWN");
        assertThat(w.versionNo()).isEqualTo(3);
        assertThat(w.rotationScope()).isEqualTo(latest.rotationScope());
        assertThat(w.validUntil()).isEqualTo(latest.validUntil());
        assertThat(latest.status()).isEqualTo("SUBMITTED");
        assertThat(result.get("status")).isEqualTo("WITHDRAWN");
        assertThat(result.get("versionNo")).isEqualTo(3);
        verify(auditService).record(eq(DevTestFixtures.COMPANY_ID), eq(1001L), eq("USER"),
                eq("DEV_WISH_WITHDRAW"), eq("DEV_WISH"), any(), any(), any());
    }

    @Test
    void withdrawMyWishWithoutPriorWishThrows46002() {
        when(repository.findLatestWish(DevTestFixtures.COMPANY_ID, 77L)).thenReturn(null);
        assertBizCode(() -> service.withdrawMyWish(), 46002);
        verify(repository, never()).insertWish(any());
    }

    @Test
    void getMyWishReturnsNullCurrentWhenLatestWithdrawn() {
        WishInfo w3 = DevTestFixtures.wish(13L, 77L, 3, "WITHDRAWN", "EMPLOYEE_SELF", LocalDate.now().plusDays(50));
        WishInfo w2 = DevTestFixtures.wish(12L, 77L, 2, "SUBMITTED", "EMPLOYEE_SELF", LocalDate.now().plusDays(80));
        when(repository.findWishHistory(DevTestFixtures.COMPANY_ID, 77L)).thenReturn(List.of(w3, w2));

        Map<String, Object> data = service.getMyWish();
        assertThat(data.get("currentWish")).isNull();
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> history = (List<Map<String, Object>>) data.get("history");
        assertThat(history).hasSize(2);
        assertThat(history.get(0).get("versionNo")).isEqualTo(3);
    }

    @Test
    void getMyWishReturnsCurrentValidWishWhenLatestSubmittedAndUnexpired() {
        WishInfo w2 = DevTestFixtures.wish(12L, 77L, 2, "SUBMITTED", "EMPLOYEE_SELF", LocalDate.now().plusDays(80));
        WishInfo w1 = DevTestFixtures.wish(11L, 77L, 1, "SUBMITTED", "EMPLOYEE_SELF", LocalDate.now().plusDays(30));
        when(repository.findWishHistory(DevTestFixtures.COMPANY_ID, 77L)).thenReturn(List.of(w2, w1));

        Map<String, Object> data = service.getMyWish();
        assertThat(data.get("currentWish")).isNotNull();
        @SuppressWarnings("unchecked")
        Map<String, Object> current = (Map<String, Object>) data.get("currentWish");
        assertThat(current.get("versionNo")).isEqualTo(2);
    }

    @Test
    void managerRecordWishRequiresRecordReason10001() {
        TalentContext draftCtx = DevTestFixtures.context(1L, true, List.of(), null, "dev:draft");
        when(guard.require("dev:draft")).thenReturn(draftCtx);
        EmployeeInfo emp = DevTestFixtures.employee(5L, 10L, 50L);
        when(repository.findEmployee(DevTestFixtures.COMPANY_ID, 5L)).thenReturn(emp);

        Map<String, Object> body = validBody();
        assertBizCode(() -> service.recordEmployeeWish(5L, body), 10001);

        body.put("recordReason", "   ");
        assertBizCode(() -> service.recordEmployeeWish(5L, body), 10001);
        verify(repository, never()).insertWish(any());
    }

    @Test
    void managerRecordWishWritesManagerRecordedSourceAndChecksScope() {
        TalentContext draftCtx = DevTestFixtures.context(42L, false, List.of(10L), null, "dev:draft");
        when(guard.require("dev:draft")).thenReturn(draftCtx);
        EmployeeInfo empInScope = DevTestFixtures.employee(5L, 10L, 50L);
        when(repository.findEmployee(DevTestFixtures.COMPANY_ID, 5L)).thenReturn(empInScope);

        Map<String, Object> body = validBody();
        body.put("recordReason", "员工口头委托代录");
        Map<String, Object> result = service.recordEmployeeWish(5L, body);

        ArgumentCaptor<WishInsert> captor = ArgumentCaptor.forClass(WishInsert.class);
        verify(repository).insertWish(captor.capture());
        assertThat(captor.getValue().sourceType()).isEqualTo("MANAGER_RECORDED");
        assertThat(captor.getValue().recordedBy()).isEqualTo(42L);
        assertThat(result.get("sourceType")).isEqualTo("MANAGER_RECORDED");

        // 越权部门拦截
        EmployeeInfo outOfScopeEmp = DevTestFixtures.employee(6L, 99L, 50L);
        when(repository.findEmployee(DevTestFixtures.COMPANY_ID, 6L)).thenReturn(outOfScopeEmp);
        assertBizCode(() -> service.recordEmployeeWish(6L, body), 20003);
    }

    @Test
    void listEmployeeWishesRequiresWishViewAndScope() {
        TalentContext viewCtx = DevTestFixtures.context(42L, false, List.of(10L), null, "dev:wish_view");
        when(guard.require("dev:wish_view")).thenReturn(viewCtx);
        EmployeeInfo outOfScopeEmp = DevTestFixtures.employee(6L, 99L, 50L);
        when(repository.findEmployee(DevTestFixtures.COMPANY_ID, 6L)).thenReturn(outOfScopeEmp);
        assertBizCode(() -> service.listEmployeeWishes(6L), 20003);

        EmployeeInfo inScope = DevTestFixtures.employee(5L, 10L, 50L);
        when(repository.findEmployee(DevTestFixtures.COMPANY_ID, 5L)).thenReturn(inScope);
        when(repository.findWishHistory(DevTestFixtures.COMPANY_ID, 5L))
                .thenReturn(List.of(DevTestFixtures.wish(1L, 5L, 1, "SUBMITTED", "EMPLOYEE_SELF",
                        LocalDate.now().plusDays(30))));
        assertThat(service.listEmployeeWishes(5L)).hasSize(1);
    }

    @Test
    void addEmployeeProjectIgnoresSpoofedStatusAndReturnsRecomputedEvidenceAssessment() {
        TalentContext draftCtx = DevTestFixtures.context(1L, true, List.of(), null, "dev:draft");
        when(guard.require("dev:draft")).thenReturn(draftCtx);
        EmployeeInfo emp = DevTestFixtures.employee(3L, 10L, 50L);
        when(repository.findEmployee(DevTestFixtures.COMPANY_ID, 3L)).thenReturn(emp);
        when(repository.existsProjectCode(DevTestFixtures.COMPANY_ID, 3L, "PRJ-M-1")).thenReturn(false);
        when(repository.insertProject(any())).thenReturn(88L);
        KbPackageInfo pkg = DevTestFixtures.kbPackage();
        when(repository.findLockedKbPackage(DevTestFixtures.COMPANY_ID)).thenReturn(pkg);

        GateResult fakeGate = new GateResult("SUFFICIENT", Map.of("hasOfficialEval", true), List.of(), List.of(),
                1L, 1, 1, 1, List.of(), List.of(), null, null, List.of(), 50L, null, pkg,
                DevEvidenceGate.Thresholds.fromRuleConfig(DevTestFixtures.ruleConfig()));
        when(evidenceGate.evaluate(eq(DevTestFixtures.COMPANY_ID), eq(emp), eq(null), eq(pkg), eq(null)))
                .thenReturn(fakeGate);

        Map<String, Object> body = new java.util.LinkedHashMap<>(Map.of(
                "projectCode", "PRJ-M-1",
                "projectName", "并购尽调专项",
                "roleInProject", "现场负责人"
        ));
        body.put("sourceType", "IMPORT");
        body.put("verificationStatus", "UNVERIFIED");

        Map<String, Object> result = service.addEmployeeProject(3L, body);
        ArgumentCaptor<ProjectInsert> captor = ArgumentCaptor.forClass(ProjectInsert.class);
        verify(repository).insertProject(captor.capture());
        assertThat(captor.getValue().verifiedBy()).isEqualTo(1L);
        assertThat(result.get("sourceType")).isEqualTo("MANAGER");
        assertThat(result.get("verificationStatus")).isEqualTo("VERIFIED");
        assertThat(result.get("evidenceAssessment")).isNotNull();
    }

    private static void assertBizCode(org.assertj.core.api.ThrowableAssert.ThrowingCallable call, int expectedCode) {
        assertThatThrownBy(call)
                .isInstanceOf(BizException.class)
                .extracting(e -> ((BizException) e).getCode())
                .isEqualTo(expectedCode);
    }
}
