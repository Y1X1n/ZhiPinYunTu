package com.zhipinyuntu.talent.inventory.approval;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.zhipinyuntu.common.error.BizException;
import com.zhipinyuntu.talent.audit.TalentAuditService;
import com.zhipinyuntu.talent.auth.TalentAccessGuard;
import com.zhipinyuntu.talent.auth.TalentContext;
import com.zhipinyuntu.talent.auth.TalentPermissionCatalog;
import com.zhipinyuntu.talent.inventory.approval.InventoryApprovalRepository.BatchInfo;
import com.zhipinyuntu.talent.inventory.approval.InventoryApprovalRepository.CalibrationInfo;
import com.zhipinyuntu.talent.inventory.approval.InventoryApprovalRepository.StagingRowInfo;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class InventoryCalibrationServiceTest {

    private final InventoryApprovalRepository repository = mock(InventoryApprovalRepository.class);
    private final TalentAccessGuard guard = mock(TalentAccessGuard.class);
    private final TalentAuditService auditService = mock(TalentAuditService.class);
    private final ObjectMapper objectMapper = new ObjectMapper();
    private final InventoryCalibrationService service =
            new InventoryCalibrationService(repository, guard, auditService, objectMapper);

    private TalentContext ctx(boolean allCompany, List<Long> orgIds) {
        return new TalentContext(7L, 1L, Set.of("HR_MANAGER"), Set.of(TalentPermissionCatalog.INV_VIEW),
                allCompany, orgIds, null);
    }

    private BatchInfo batch(String status, long version, Long scopeOrgId) {
        return new BatchInfo(10L, 1L, "INV-2026-01", "2026H2", scopeOrgId, status, 2,
                100L, "a".repeat(64), null, null, version);
    }

    private StagingRowInfo empRow(String empNo, String orgCode, String perf, String pot, String ready) {
        Map<String, Object> parsed = new java.util.LinkedHashMap<>();
        parsed.put("employee_no", empNo);
        parsed.put("display_name", "张三");
        parsed.put("org_code", orgCode);
        parsed.put("performance_rating", perf);
        parsed.put("potential_level", pot);
        if (ready != null) {
            parsed.put("readiness", ready);
        }
        return new StagingRowInfo(55L, "EMPLOYEE", empNo, "{\"employee_no\":\"" + empNo + "\"}", parsed);
    }

    private int codeOf(Throwable t) {
        return ((BizException) t).getCode();
    }

    @Test
    void listCalibrationsReturnsCamelCaseWithParsedAttachmentList() throws Exception {
        when(guard.require(TalentPermissionCatalog.INV_VIEW)).thenReturn(ctx(true, List.of()));
        when(repository.findBatch(1L, 10L)).thenReturn(Optional.of(batch("CALIBRATING", 3L, null)));
        CalibrationInfo info = new CalibrationInfo(1L, "E001", "B", "MEDIUM", null, "A", "HIGH", null,
                "EVIDENCE_SUPPLEMENT", "理由详细说明十个字以上够长度", "依据说明十个字以上满足要求",
                "[\"talent/evidence/1/a.pdf\"]", 2L, "2026-12-01", "2026-12-02", "张三", "投行部");
        when(repository.findCalibrations(10L, 2)).thenReturn(List.of(info));

        List<Map<String, Object>> out = service.listCalibrations(10L);
        assertThat(out).hasSize(1);
        Map<String, Object> row = out.get(0);
        assertThat(row.get("employeeRowKey")).isEqualTo("E001");
        assertThat(row.get("proposedPerf")).isEqualTo("A");
        assertThat(row.get("attachmentKeys")).isInstanceOf(List.class).asList().containsExactly("talent/evidence/1/a.pdf");
        assertThat(row.get("displayName")).isEqualTo("张三");
        assertThat(row.get("orgName")).isEqualTo("投行部");
        assertThat(row.get("version")).isEqualTo(2L);
    }

    @Test
    void listCalibrationsRejectsCrossOrgAccessWith20003() {
        when(guard.require(TalentPermissionCatalog.INV_VIEW)).thenReturn(ctx(false, List.of(50L)));
        when(repository.findBatch(1L, 10L)).thenReturn(Optional.of(batch("CALIBRATING", 3L, 60L)));

        assertThatThrownBy(() -> service.listCalibrations(10L))
                .isInstanceOf(BizException.class)
                .extracting(this::codeOf)
                .isEqualTo(20003);
    }

    @Test
    void listCalibrationsMissingBatchThrows45001() {
        when(guard.require(TalentPermissionCatalog.INV_VIEW)).thenReturn(ctx(true, List.of()));
        when(repository.findBatch(1L, 99L)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.listCalibrations(99L))
                .isInstanceOf(BizException.class)
                .extracting(this::codeOf)
                .isEqualTo(45001);
    }

    @Test
    void listCalibrationsAllowsNonAllCompanyWhenScopeOrgMatches() {
        when(guard.require(TalentPermissionCatalog.INV_VIEW)).thenReturn(ctx(false, List.of(50L)));
        when(repository.findBatch(1L, 10L)).thenReturn(Optional.of(batch("CALIBRATING", 3L, 50L)));
        when(repository.findCalibrations(10L, 2)).thenReturn(List.of());

        assertThat(service.listCalibrations(10L)).isEmpty();
    }

    @Test
    void saveCalibrationLockedStatusesThrow45010() {
        for (String status : List.of("PENDING_APPROVAL", "APPROVED", "ARCHIVED")) {
            when(guard.require(TalentPermissionCatalog.INV_CALIBRATE)).thenReturn(ctx(true, List.of()));
            when(repository.findBatch(1L, 10L)).thenReturn(Optional.of(batch(status, 3L, null)));

            assertThatThrownBy(() -> service.saveCalibration(10L, "E001", Map.of("proposedPerf", "A")))
                    .isInstanceOf(BizException.class)
                    .extracting(this::codeOf)
                    .isEqualTo(45010);
        }
        verify(repository, never()).upsertCalibration(eq(1L), eq(10L), eq(2), anyString(), any(), any(), any(),
                any(), any(), any(), any(), any(), any(), any(), eq(7L));
    }

    @Test
    void saveCalibrationEmployeeNotInStagingThrows10002() {
        when(guard.require(TalentPermissionCatalog.INV_CALIBRATE)).thenReturn(ctx(true, List.of()));
        when(repository.findBatch(1L, 10L)).thenReturn(Optional.of(batch("DATA_CHECKED", 3L, null)));
        when(repository.findEmployeeStagingRow(10L, 2, "NOPE")).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.saveCalibration(10L, "NOPE", Map.of("proposedPerf", "A")))
                .isInstanceOf(BizException.class)
                .satisfies(e -> {
                    assertThat(((BizException) e).getCode()).isEqualTo(10002);
                    assertThat(e.getMessage()).contains("员工工号不在当前批次底表");
                });
    }

    @Test
    void saveCalibrationNonAllCompanyCannotCalibrateOtherOrgRow() {
        when(guard.require(TalentPermissionCatalog.INV_CALIBRATE)).thenReturn(ctx(false, List.of(50L)));
        when(repository.findBatch(1L, 10L)).thenReturn(Optional.of(batch("DATA_CHECKED", 3L, 50L)));
        when(repository.findEmployeeStagingRow(10L, 2, "E001"))
                .thenReturn(Optional.of(empRow("E001", "RS", "B", "MEDIUM", null)));
        when(repository.findOrgIdByCode(1L, "RS")).thenReturn(Optional.of(60L));

        assertThatThrownBy(() -> service.saveCalibration(10L, "E001", Map.of("proposedPerf", "A")))
                .isInstanceOf(BizException.class)
                .extracting(this::codeOf)
                .isEqualTo(20003);
        verify(repository, never()).upsertCalibration(eq(1L), eq(10L), eq(2), anyString(), any(), any(), any(),
                any(), any(), any(), any(), any(), any(), any(), eq(7L));
    }

    @Test
    void saveCalibrationRejectsWhenNoEffectiveChangeWith45021() {
        when(guard.require(TalentPermissionCatalog.INV_CALIBRATE)).thenReturn(ctx(true, List.of()));
        when(repository.findBatch(1L, 10L)).thenReturn(Optional.of(batch("DATA_CHECKED", 3L, null)));
        when(repository.findEmployeeStagingRow(10L, 2, "E001"))
                .thenReturn(Optional.of(empRow("E001", "IB", "B", "HIGH", null)));

        Map<String, Object> body = new java.util.LinkedHashMap<>();
        body.put("proposedPerf", null);
        body.put("proposedPotential", null);
        body.put("proposedReadiness", null);
        body.put("reasonCode", "EVIDENCE_SUPPLEMENT");
        body.put("reasonDetail", "这是一个长度足够的校准理由说明");
        body.put("evidenceNote", "这是一个长度足够的校准依据说明");

        assertThatThrownBy(() -> service.saveCalibration(10L, "E001", body))
                .isInstanceOf(BizException.class)
                .extracting(this::codeOf)
                .isEqualTo(45021);

        // 即便显式传与 base 相同的 proposed 也视为未改动
        body.put("proposedPerf", "B");
        body.put("proposedPotential", "HIGH");
        assertThatThrownBy(() -> service.saveCalibration(10L, "E001", body))
                .isInstanceOf(BizException.class)
                .extracting(this::codeOf)
                .isEqualTo(45021);
    }

    @Test
    void saveCalibrationE2eNegativeShortDetailAndEmptyEvidenceThrows45021() {
        when(guard.require(TalentPermissionCatalog.INV_CALIBRATE)).thenReturn(ctx(true, List.of()));
        when(repository.findBatch(1L, 10L)).thenReturn(Optional.of(batch("CALIBRATING", 3L, null)));
        when(repository.findEmployeeStagingRow(10L, 2, "E001"))
                .thenReturn(Optional.of(empRow("E001", "IB", "B", "MEDIUM", null)));

        Map<String, Object> body = Map.of(
                "proposedPerf", "A", "proposedPotential", "HIGH", "proposedReadiness", "",
                "reasonDetail", "短", "evidenceNote", "");

        assertThatThrownBy(() -> service.saveCalibration(10L, "E001", body))
                .isInstanceOf(BizException.class)
                .extracting(this::codeOf)
                .isEqualTo(45021);
    }

    @Test
    void saveCalibrationInvalidReasonCodeOrShortEvidenceThrows45021() {
        when(guard.require(TalentPermissionCatalog.INV_CALIBRATE)).thenReturn(ctx(true, List.of()));
        when(repository.findBatch(1L, 10L)).thenReturn(Optional.of(batch("CALIBRATING", 3L, null)));
        when(repository.findEmployeeStagingRow(10L, 2, "E001"))
                .thenReturn(Optional.of(empRow("E001", "IB", "B", "MEDIUM", null)));

        Map<String, Object> badCode = new java.util.LinkedHashMap<>();
        badCode.put("proposedPerf", "A");
        badCode.put("reasonCode", "WHIM");
        badCode.put("reasonDetail", "这是一个长度足够的校准理由说明文字");
        badCode.put("evidenceNote", "这是一个长度足够的证据依据说明文字");
        assertThatThrownBy(() -> service.saveCalibration(10L, "E001", badCode))
                .isInstanceOf(BizException.class)
                .extracting(this::codeOf)
                .isEqualTo(45021);

        badCode.put("reasonCode", "OTHER");
        badCode.put("evidenceNote", "短依据");
        assertThatThrownBy(() -> service.saveCalibration(10L, "E001", badCode))
                .isInstanceOf(BizException.class)
                .extracting(this::codeOf)
                .isEqualTo(45021);
    }

    @Test
    void saveCalibrationRejectsInvalidAttachmentKeyWith10002() {
        when(guard.require(TalentPermissionCatalog.INV_CALIBRATE)).thenReturn(ctx(true, List.of()));
        when(repository.findBatch(1L, 10L)).thenReturn(Optional.of(batch("CALIBRATING", 3L, null)));
        when(repository.findEmployeeStagingRow(10L, 2, "E001"))
                .thenReturn(Optional.of(empRow("E001", "IB", "B", "MEDIUM", null)));

        Map<String, Object> body = new java.util.LinkedHashMap<>();
        body.put("proposedPerf", "A");
        body.put("reasonCode", "EVIDENCE_SUPPLEMENT");
        body.put("reasonDetail", "这是一个长度足够的校准理由说明文字");
        body.put("evidenceNote", "这是一个长度足够的证据依据说明文字");
        body.put("attachmentKeys", List.of("talent/evidence/../../etc/passwd"));

        assertThatThrownBy(() -> service.saveCalibration(10L, "E001", body))
                .isInstanceOf(BizException.class)
                .extracting(this::codeOf)
                .isEqualTo(10002);
        verify(repository, never()).upsertCalibration(eq(1L), eq(10L), eq(2), anyString(), any(), any(), any(),
                any(), any(), any(), any(), any(), any(), any(), eq(7L));
    }

    @Test
    void saveCalibrationUpsertsServerBaseValuesAndMovesRejectedToCalibrating() {
        when(guard.require(TalentPermissionCatalog.INV_CALIBRATE)).thenReturn(ctx(true, List.of()));
        when(repository.findBatch(1L, 10L)).thenReturn(Optional.of(batch("REJECTED", 4L, null)));
        when(repository.findEmployeeStagingRow(10L, 2, "E001"))
                .thenReturn(Optional.of(empRow("E001", "IB", "B", "HIGH", null)));
        when(repository.markBatchCalibrating(10L)).thenReturn(1);

        Map<String, Object> body = new java.util.LinkedHashMap<>();
        body.put("proposedPerf", "A");
        body.put("proposedPotential", null);
        body.put("proposedReadiness", null);
        body.put("basePerf", "S"); // 前端伪造 base 必须被服务端底表值覆盖
        body.put("reasonCode", "PROJECT_PERFORMANCE");
        body.put("reasonDetail", "结合本季度投行重点项目交付表现综合评定");
        body.put("evidenceNote", "人才盘点校准会纪要及项目结项验收报告摘要");
        body.put("attachmentKeys", List.of("talent/evidence/1/proof.pdf"));

        Map<String, Object> result = service.saveCalibration(10L, "E001", body);

        verify(repository).upsertCalibration(
                eq(1L), eq(10L), eq(2), eq("E001"),
                eq("B"), eq("HIGH"), isNull(),
                eq("A"), eq("HIGH"), isNull(),
                eq("PROJECT_PERFORMANCE"), anyString(), anyString(),
                eq("[\"talent/evidence/1/proof.pdf\"]"), eq(7L));
        verify(repository).markBatchCalibrating(10L);
        verify(auditService).record(eq(1L), eq("INV_CALIBRATED"), eq("INVENTORY_BATCH"), eq("10"), anyString());
        assertThat(result.get("basePerf")).isEqualTo("B");
        assertThat(result.get("proposedPerf")).isEqualTo("A");
        assertThat(result.get("proposedPotential")).isEqualTo("HIGH");
        assertThat(result.get("batchVersion")).isEqualTo(5L);
        assertThat(result.get("attachmentKeys")).isInstanceOf(List.class);
    }

    @Test
    void saveCalibrationDraftImportWithStagingRowAllowedAndMovesToCalibrating() {
        when(guard.require(TalentPermissionCatalog.INV_CALIBRATE)).thenReturn(ctx(true, List.of()));
        when(repository.findBatch(1L, 10L)).thenReturn(Optional.of(batch("DRAFT_IMPORT", 1L, null)));
        when(repository.findEmployeeStagingRow(10L, 2, "E001"))
                .thenReturn(Optional.of(empRow("E001", "IB", "B", "LOW", "READY_1Y")));
        when(repository.markBatchCalibrating(10L)).thenReturn(1);

        Map<String, Object> body = Map.of(
                "proposed_perf", "A", "reason_code", "DATA_CORRECTION",
                "reason_detail", "原始填报绩效等级录入有误申请勘误修正",
                "evidence_note", "部门负责人邮件确认原始评分表扫描件依据");

        Map<String, Object> result = service.saveCalibration(10L, "E001", body);
        assertThat(result.get("proposedPerf")).isEqualTo("A");
        assertThat(result.get("proposedPotential")).isEqualTo("LOW");
        assertThat(result.get("proposedReadiness")).isEqualTo("READY_1Y");
        assertThat(result.get("batchVersion")).isEqualTo(2L);
    }

    @Test
    void saveCalibrationOnAlreadyCalibratingKeepsBatchVersion() {
        when(guard.require(TalentPermissionCatalog.INV_CALIBRATE)).thenReturn(ctx(true, List.of()));
        when(repository.findBatch(1L, 10L)).thenReturn(Optional.of(batch("CALIBRATING", 6L, null)));
        when(repository.findEmployeeStagingRow(10L, 2, "E001"))
                .thenReturn(Optional.of(empRow("E001", "IB", "B", "MEDIUM", null)));

        Map<String, Object> body = Map.of(
                "proposedPotential", "HIGH", "reasonCode", "OTHER",
                "reasonDetail", "跨部门校准讨论后调整潜力等级至高档",
                "evidenceNote", "跨团队校准讨论会议纪要第5条结论记录");

        Map<String, Object> result = service.saveCalibration(10L, "E001", body);
        assertThat(result.get("batchVersion")).isEqualTo(6L);
        verify(repository, never()).markBatchCalibrating(10L);
    }
}
