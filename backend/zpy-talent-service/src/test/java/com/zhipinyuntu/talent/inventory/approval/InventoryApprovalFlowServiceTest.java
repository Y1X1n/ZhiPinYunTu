package com.zhipinyuntu.talent.inventory.approval;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.zhipinyuntu.common.error.BizException;
import com.zhipinyuntu.common.mq.EventPublisher;
import com.zhipinyuntu.talent.audit.TalentAuditService;
import com.zhipinyuntu.talent.auth.TalentAccessGuard;
import com.zhipinyuntu.talent.auth.TalentContext;
import com.zhipinyuntu.talent.auth.TalentPermissionCatalog;
import com.zhipinyuntu.talent.inventory.approval.InventoryApprovalRepository.ApprovalRow;
import com.zhipinyuntu.talent.inventory.approval.InventoryApprovalRepository.BatchInfo;
import com.zhipinyuntu.talent.inventory.approval.InventoryApprovalRepository.CalibrationInfo;
import com.zhipinyuntu.talent.inventory.approval.InventoryApprovalRepository.IssueStats;
import com.zhipinyuntu.talent.inventory.approval.InventoryApprovalRepository.PositionRef;
import com.zhipinyuntu.talent.inventory.approval.InventoryApprovalRepository.StagingRowInfo;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class InventoryApprovalFlowServiceTest {

    private static final String HASH64 = "s".repeat(64);

    private final InventoryApprovalRepository repository = mock(InventoryApprovalRepository.class);
    private final TalentAccessGuard guard = mock(TalentAccessGuard.class);
    private final TalentAuditService auditService = mock(TalentAuditService.class);
    private final EventPublisher eventPublisher = mock(EventPublisher.class);
    private final ObjectMapper objectMapper = new ObjectMapper();
    private final InventoryApprovalFlowService service =
            new InventoryApprovalFlowService(repository, guard, auditService, eventPublisher, objectMapper);

    private TalentContext ctx(long userId, String... roles) {
        return new TalentContext(userId, 1L, Set.of(roles), Set.of(), true, List.of(), null);
    }

    private BatchInfo batch(String status, long version, Long submittedBy, String submitHash) {
        return new BatchInfo(10L, 1L, "INV-2026-01", "2026H2", null, status, 1,
                100L, "d".repeat(64), submittedBy, submitHash, version);
    }

    private StagingRowInfo staging(long id, String type, String key, Map<String, Object> parsed) {
        return new StagingRowInfo(id, type, key, "{\"k\":\"" + key + "\"}", parsed);
    }

    private int codeOf(Throwable t) {
        return ((BizException) t).getCode();
    }

    @Test
    void submitThrows45020WhenOpenBlockerEvenWithStaleExpectedVersion() {
        when(guard.require(TalentPermissionCatalog.INV_SUBMIT)).thenReturn(ctx(7L, "HR_MANAGER"));
        when(repository.findBatch(1L, 10L)).thenReturn(Optional.of(batch("DATA_CHECKED", 5L, null, null)));
        when(repository.issueStats(10L, 1)).thenReturn(new IssueStats(120L, 3L, 0L, 3L));

        assertThatThrownBy(() -> service.submit(10L, Map.of("expectedVersion", 1L)))
                .isInstanceOf(BizException.class)
                .satisfies(e -> {
                    assertThat(((BizException) e).getCode()).isEqualTo(45020);
                    assertThat(e.getMessage()).contains("阻断 3 个");
                });
        verify(repository, never()).casSubmitBatch(eq(10L), eq(5L), eq(7L), anyString());
    }

    @Test
    void submitThrows45020WhenOpenWarningNotAcknowledged() {
        when(guard.require(TalentPermissionCatalog.INV_SUBMIT)).thenReturn(ctx(7L, "HR_MANAGER"));
        when(repository.findBatch(1L, 10L)).thenReturn(Optional.of(batch("CALIBRATING", 5L, null, null)));
        when(repository.issueStats(10L, 1)).thenReturn(new IssueStats(120L, 0L, 4L, 4L));

        assertThatThrownBy(() -> service.submit(10L, Map.of("expectedVersion", 5L)))
                .isInstanceOf(BizException.class)
                .satisfies(e -> {
                    assertThat(((BizException) e).getCode()).isEqualTo(45020);
                    assertThat(e.getMessage()).contains("未确认提示 4 个");
                });
    }

    @Test
    void submitThrows45020WhenEmployeeRowsEmpty() {
        when(guard.require(TalentPermissionCatalog.INV_SUBMIT)).thenReturn(ctx(7L, "HR_MANAGER"));
        when(repository.findBatch(1L, 10L)).thenReturn(Optional.of(batch("DRAFT_IMPORT", 0L, null, null)));
        when(repository.issueStats(10L, 1)).thenReturn(new IssueStats(0L, 0L, 0L, 0L));

        assertThatThrownBy(() -> service.submit(10L, Map.of()))
                .isInstanceOf(BizException.class)
                .extracting(this::codeOf)
                .isEqualTo(45020);
    }

    @Test
    void submitThrows45010WhenBatchAlreadyPendingOrApproved() {
        when(guard.require(TalentPermissionCatalog.INV_SUBMIT)).thenReturn(ctx(7L, "HR_MANAGER"));
        for (String st : List.of("PENDING_APPROVAL", "APPROVED", "ARCHIVED")) {
            when(repository.findBatch(1L, 10L)).thenReturn(Optional.of(batch(st, 5L, 7L, HASH64)));
            assertThatThrownBy(() -> service.submit(10L, Map.of("expectedVersion", 5L)))
                    .isInstanceOf(BizException.class)
                    .extracting(this::codeOf)
                    .isEqualTo(45010);
        }
    }

    @Test
    void submitCleanDataThrows40004OnVersionMismatch() {
        when(guard.require(TalentPermissionCatalog.INV_SUBMIT)).thenReturn(ctx(7L, "HR_MANAGER"));
        when(repository.findBatch(1L, 10L)).thenReturn(Optional.of(batch("CALIBRATING", 5L, null, null)));
        when(repository.issueStats(10L, 1)).thenReturn(new IssueStats(120L, 0L, 0L, 0L));

        assertThatThrownBy(() -> service.submit(10L, Map.of("expectedVersion", 3L)))
                .isInstanceOf(BizException.class)
                .extracting(this::codeOf)
                .isEqualTo(40004);
    }

    @Test
    void submitSuccessWritesHashApprovalFlowAuditAndNotifiesApprovers() {
        when(guard.require(TalentPermissionCatalog.INV_SUBMIT)).thenReturn(ctx(7L, "HR_MANAGER"));
        when(repository.findBatch(1L, 10L)).thenReturn(Optional.of(batch("CALIBRATING", 5L, null, null)));
        when(repository.issueStats(10L, 1)).thenReturn(new IssueStats(120L, 0L, 0L, 2L));
        when(repository.findCalibrations(10L, 1)).thenReturn(List.of(
                new CalibrationInfo(1L, "E001", "B", "HIGH", null, "A", "HIGH", null,
                        "EVIDENCE_SUPPLEMENT", "详细校准理由十个字以上满足", "充分依据说明十个字以上满足",
                        "[]", 1L, null, null, "张三", "投行")));
        when(repository.casSubmitBatch(eq(10L), eq(5L), eq(7L), anyString())).thenReturn(1);
        when(repository.findApproverUserIds(1L, 7L)).thenReturn(List.of(8L, 7L));

        Map<String, Object> out = service.submit(10L, Map.of("expectedVersion", 5L, "comment", "申请审批"));

        assertThat(out.get("status")).isEqualTo("PENDING_APPROVAL");
        assertThat(out.get("version")).isEqualTo(6L);
        assertThat((String) out.get("submitSnapshotHash")).hasSize(64);
        verify(repository).insertApproval(eq(1L), eq(10L), eq(1), eq("SUBMIT"),
                eq("CALIBRATING"), eq("PENDING_APPROVAL"), eq(7L), eq("[\"HR_MANAGER\"]"), eq("申请审批"), anyString());
        verify(auditService).record(eq(1L), eq("INV_SUBMITTED"), eq("INVENTORY_BATCH"), eq("10"), anyString());
        verify(eventPublisher, times(1)).notifyUser(eq(8L), eq("SYSTEM"), anyString(), anyString());
    }

    @Test
    void submitCasFailureThrows40004() {
        when(guard.require(TalentPermissionCatalog.INV_SUBMIT)).thenReturn(ctx(7L, "HR_MANAGER"));
        when(repository.findBatch(1L, 10L)).thenReturn(Optional.of(batch("CALIBRATING", 5L, null, null)));
        when(repository.issueStats(10L, 1)).thenReturn(new IssueStats(120L, 0L, 0L, 0L));
        when(repository.findCalibrations(10L, 1)).thenReturn(List.of());
        when(repository.casSubmitBatch(eq(10L), eq(5L), eq(7L), anyString())).thenReturn(0);

        assertThatThrownBy(() -> service.submit(10L, Map.of("expectedVersion", 5L)))
                .isInstanceOf(BizException.class)
                .extracting(this::codeOf)
                .isEqualTo(40004);
        verify(repository, never()).insertApproval(eq(1L), eq(10L), eq(1), anyString(), anyString(),
                anyString(), eq(7L), anyString(), any(), anyString());
    }

    @Test
    void withdrawBySubmitterSucceeds() {
        when(guard.require(TalentPermissionCatalog.INV_SUBMIT)).thenReturn(ctx(7L, "BIZ_MANAGER"));
        when(repository.findBatch(1L, 10L)).thenReturn(Optional.of(batch("PENDING_APPROVAL", 6L, 7L, HASH64)));
        when(repository.casWithdrawBatch(10L, 6L)).thenReturn(1);

        Map<String, Object> out = service.withdraw(10L, Map.of("comment", "补充材料后重提"));
        assertThat(out.get("status")).isEqualTo("CALIBRATING");
        assertThat(out.get("version")).isEqualTo(7L);
        verify(repository).insertApproval(eq(1L), eq(10L), eq(1), eq("WITHDRAW"),
                eq("PENDING_APPROVAL"), eq("CALIBRATING"), eq(7L), anyString(), eq("补充材料后重提"), eq(HASH64));
    }

    @Test
    void withdrawByNonSubmitterNonHrManagerForbidden() {
        when(guard.require(TalentPermissionCatalog.INV_SUBMIT)).thenReturn(ctx(8L, "BIZ_MANAGER"));
        when(repository.findBatch(1L, 10L)).thenReturn(Optional.of(batch("PENDING_APPROVAL", 6L, 7L, HASH64)));

        assertThatThrownBy(() -> service.withdraw(10L, Map.of()))
                .isInstanceOf(BizException.class)
                .extracting(this::codeOf)
                .isEqualTo(20003);
    }

    @Test
    void withdrawNonPendingThrows45010() {
        when(guard.require(TalentPermissionCatalog.INV_SUBMIT)).thenReturn(ctx(7L, "HR_MANAGER"));
        when(repository.findBatch(1L, 10L)).thenReturn(Optional.of(batch("CALIBRATING", 6L, 7L, HASH64)));

        assertThatThrownBy(() -> service.withdraw(10L, Map.of()))
                .isInstanceOf(BizException.class)
                .extracting(this::codeOf)
                .isEqualTo(45010);
    }

    @Test
    void withdrawByHrManagerRoleAllowedEvenIfNotSubmitter() {
        when(guard.require(TalentPermissionCatalog.INV_SUBMIT)).thenReturn(ctx(8L, "HR_MANAGER"));
        when(repository.findBatch(1L, 10L)).thenReturn(Optional.of(batch("PENDING_APPROVAL", 6L, 7L, HASH64)));
        when(repository.casWithdrawBatch(10L, 6L)).thenReturn(1);

        assertThat(service.withdraw(10L, Map.of()).get("status")).isEqualTo("CALIBRATING");
    }

    @Test
    void approveSelfApprovalThrows45022EvenWithApprovePermission() {
        when(guard.require(TalentPermissionCatalog.INV_APPROVE)).thenReturn(ctx(7L, "HR_MANAGER"));
        when(repository.findBatchForUpdate(1L, 10L)).thenReturn(Optional.of(batch("PENDING_APPROVAL", 6L, 7L, HASH64)));

        assertThatThrownBy(() -> service.approve(10L, Map.of("expectedVersion", 6L, "submitSnapshotHash", HASH64)))
                .isInstanceOf(BizException.class)
                .extracting(this::codeOf)
                .isEqualTo(45022);
        verify(repository, never()).insertOfficialEvaluation(anyLong(), anyLong(), anyLong(), anyInt(),
                anyString(), anyString(), anyString(), any(), anyString(), any(), anyLong(), any());
    }

    @Test
    void approveSnapshotHashMismatchThrows45025() {
        when(guard.require(TalentPermissionCatalog.INV_APPROVE)).thenReturn(ctx(8L, "REVIEWER"));
        when(repository.findBatchForUpdate(1L, 10L)).thenReturn(Optional.of(batch("PENDING_APPROVAL", 6L, 7L, HASH64)));

        assertThatThrownBy(() -> service.approve(10L,
                Map.of("expectedVersion", 6L, "submitSnapshotHash", "x".repeat(64))))
                .isInstanceOf(BizException.class)
                .extracting(this::codeOf)
                .isEqualTo(45025);
    }

    @Test
    void approveExpectedVersionMismatchThrows40004() {
        when(guard.require(TalentPermissionCatalog.INV_APPROVE)).thenReturn(ctx(8L, "REVIEWER"));
        when(repository.findBatchForUpdate(1L, 10L)).thenReturn(Optional.of(batch("PENDING_APPROVAL", 6L, 7L, HASH64)));

        assertThatThrownBy(() -> service.approve(10L, Map.of("expectedVersion", 5L)))
                .isInstanceOf(BizException.class)
                .extracting(this::codeOf)
                .isEqualTo(40004);
    }

    @Test
    void approveNonPendingNonApprovedThrows45010() {
        when(guard.require(TalentPermissionCatalog.INV_APPROVE)).thenReturn(ctx(8L, "REVIEWER"));
        when(repository.findBatchForUpdate(1L, 10L)).thenReturn(Optional.of(batch("REJECTED", 6L, 7L, HASH64)));

        assertThatThrownBy(() -> service.approve(10L, Map.of()))
                .isInstanceOf(BizException.class)
                .extracting(this::codeOf)
                .isEqualTo(45010);
    }

    @Test
    void approveAlreadyApprovedIdempotentReturnsWithoutNewInserts() {
        when(guard.require(TalentPermissionCatalog.INV_APPROVE)).thenReturn(ctx(8L, "REVIEWER"));
        when(repository.findBatchForUpdate(1L, 10L)).thenReturn(Optional.of(batch("APPROVED", 7L, 7L, HASH64)));
        when(repository.countOfficialEvaluations(10L)).thenReturn(120L);

        Map<String, Object> out = service.approve(10L, Map.of("expectedVersion", 6L));
        assertThat(out.get("status")).isEqualTo("APPROVED");
        assertThat(out.get("version")).isEqualTo(7L);
        assertThat(out.get("officialCount")).isEqualTo(120L);
        verify(repository, never()).insertOfficialEvaluation(anyLong(), anyLong(), anyLong(), anyInt(),
                anyString(), anyString(), anyString(), any(), anyString(), any(), anyLong(), any());
        verify(repository, never()).casApproveBatch(eq(10L), eq(7L), eq(8L));
    }

    private void stubApproveTwoEmployees() {
        when(guard.require(TalentPermissionCatalog.INV_APPROVE)).thenReturn(ctx(8L, "REVIEWER"));
        when(repository.findBatchForUpdate(1L, 10L)).thenReturn(Optional.of(batch("PENDING_APPROVAL", 6L, 7L, HASH64)));

        when(repository.matchedProjects(1L,10L,1)).thenReturn(List.of(
                new InventoryApprovalRepository.ProjectMatch(201L, Map.of(), "导入项目",null,"参与成员",null,List.of(),"VERIFIED",null,null)));
        when(repository.recordProjectSources(1L,10L,1)).thenReturn(1);
        Map<String, Object> p1 = new java.util.LinkedHashMap<>();
        p1.put("employee_no", "E001");
        p1.put("display_name", "张三");
        p1.put("org_code", "IB");
        p1.put("position_code", "P1");
        p1.put("job_level", "P4");
        p1.put("performance_rating", "B");
        p1.put("potential_level", "MEDIUM");

        Map<String, Object> p2 = new java.util.LinkedHashMap<>(p1);
        p2.put("employee_no", "E002");
        p2.put("display_name", "李四");

        when(repository.findStagingRows(10L, 1, "EMPLOYEE")).thenReturn(List.of(
                staging(101L, "EMPLOYEE", "E001", p1),
                staging(102L, "EMPLOYEE", "E002", p2)));

        Map<String, Object> proj = new java.util.LinkedHashMap<>();
        proj.put("employee_no", "E001");
        proj.put("project_name", "核心债承项目");
        proj.put("role_in_project", "现场负责人");
        when(repository.findStagingRows(10L, 1, "PROJECT")).thenReturn(List.of(staging(201L, "PROJECT", "P1", proj)));

        when(repository.findCalibrations(10L, 1)).thenReturn(List.of(
                new CalibrationInfo(500L, "E001", "B", "MEDIUM", null, "A", null, null,
                        "EVIDENCE_SUPPLEMENT", "理由十个字以上说明文字内容", "依据十个字以上说明文字内容",
                        "[]", 1L, null, null, "张三", "投行")));

        when(repository.findOrgIdByCode(1L, "IB")).thenReturn(Optional.of(50L));
        when(repository.findPositionByCode(1L, "P1")).thenReturn(Optional.of(new PositionRef(60L, "IB_FIN", 50L)));
        when(repository.findEmployeeId(1L, "E001")).thenReturn(Optional.of(11L));
        when(repository.findEmployeeId(1L, "E002")).thenReturn(Optional.empty(), Optional.of(12L));
        when(repository.findSupersedesId(11L, 10L)).thenReturn(Optional.of(99L));
        when(repository.findSupersedesId(12L, 10L)).thenReturn(Optional.empty());
        when(repository.countOfficialEvaluations(10L)).thenReturn(2L);
    }

    @Test
    void approveSuccessWritesOfficialEvaluationsProjectsFlowAndAudit() {
        stubApproveTwoEmployees();
        when(repository.casApproveBatch(10L, 6L, 8L)).thenReturn(1);

        Map<String, Object> out = service.approve(10L,
                Map.of("expectedVersion", 6L, "submitSnapshotHash", HASH64, "comment", "复核通过"));

        assertThat(out.get("status")).isEqualTo("APPROVED");
        assertThat(out.get("version")).isEqualTo(7L);
        assertThat(out.get("officialCount")).isEqualTo(2L);

        verify(repository, times(1)).insertEmployee(eq(1L), eq("E002"), eq("李四"), eq(50L), eq(60L),
                eq("IB_FIN"), eq("P4"));
        verify(repository, times(1)).insertOfficialEvaluation(eq(1L), eq(11L), eq(10L), eq(1),
                eq("2026H2"), eq("A"), eq("MEDIUM"), isNull(), anyString(), eq(500L), eq(8L), eq(99L));
        verify(repository, times(1)).insertOfficialEvaluation(eq(1L), eq(12L), eq(10L), eq(1),
                eq("2026H2"), eq("B"), eq("MEDIUM"), isNull(), anyString(), isNull(), eq(8L), isNull());
        verify(repository).insertProject(eq(1L), eq(11L), eq("PRJ-IMP-201"), eq("核心债承项目"),
                isNull(), eq("现场负责人"), isNull(), isNull(), isNull(), eq("[]"), eq(10L), eq(8L));
        verify(repository).insertApproval(eq(1L), eq(10L), eq(1), eq("APPROVE"),
                eq("PENDING_APPROVAL"), eq("APPROVED"), eq(8L), anyString(), eq("复核通过"), eq(HASH64));
        verify(auditService).record(eq(1L), eq("INV_APPROVED"), eq("INVENTORY_BATCH"), eq("10"), anyString());
        verify(eventPublisher).notifyUser(eq(7L), eq("SYSTEM"), eq("人才盘点审批通过"), anyString());
    }

    @Test
    void approveMissingOrgOrPositionThrows45011AndRollsBackBeforeCas() {
        stubApproveTwoEmployees();
        when(repository.findOrgIdByCode(1L, "IB")).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.approve(10L, Map.of("expectedVersion", 6L, "submitSnapshotHash", HASH64)))
                .isInstanceOf(BizException.class)
                .extracting(this::codeOf)
                .isEqualTo(45011);
        verify(repository, never()).casApproveBatch(eq(10L), eq(6L), eq(8L));
        verify(repository, never()).insertOfficialEvaluation(eq(1L), eq(11L), eq(10L), eq(1), anyString(),
                anyString(), anyString(), any(), anyString(), any(), eq(8L), any());
    }

    @Test
    void approveCasFailureThrows40004AndDoesNotWriteFlow() {
        stubApproveTwoEmployees();
        when(repository.casApproveBatch(10L, 6L, 8L)).thenReturn(0);

        assertThatThrownBy(() -> service.approve(10L, Map.of("expectedVersion", 6L, "submitSnapshotHash", HASH64)))
                .isInstanceOf(BizException.class)
                .extracting(this::codeOf)
                .isEqualTo(40004);
        // 事务内已执行的正式评价写入会由 @Transactional 随异常回滚；流水与通知绝不执行
        verify(repository, times(1)).insertOfficialEvaluation(eq(1L), eq(11L), eq(10L), eq(1),
                anyString(), anyString(), anyString(), any(), anyString(), any(), eq(8L), any());
        verify(repository, times(1)).insertOfficialEvaluation(eq(1L), eq(12L), eq(10L), eq(1),
                anyString(), anyString(), anyString(), any(), anyString(), any(), eq(8L), any());
        verify(repository, never()).insertApproval(eq(1L), eq(10L), eq(1), eq("APPROVE"),
                anyString(), anyString(), eq(8L), anyString(), any(), anyString());
        verify(eventPublisher, never()).notifyUser(eq(7L), anyString(), anyString(), anyString());
    }

    @Test
    void rejectShortCommentThrows45024() {
        when(guard.require(TalentPermissionCatalog.INV_APPROVE)).thenReturn(ctx(8L, "REVIEWER"));
        when(repository.findBatch(1L, 10L)).thenReturn(Optional.of(batch("PENDING_APPROVAL", 6L, 7L, HASH64)));

        assertThatThrownBy(() -> service.reject(10L, Map.of("comment", "短")))
                .isInstanceOf(BizException.class)
                .extracting(this::codeOf)
                .isEqualTo(45024);
        assertThatThrownBy(() -> service.reject(10L, Map.of("comment", "    ")))
                .isInstanceOf(BizException.class)
                .extracting(this::codeOf)
                .isEqualTo(45024);
    }

    @Test
    void rejectSelfThrows45022AndNonPendingThrows45010() {
        when(guard.require(TalentPermissionCatalog.INV_APPROVE)).thenReturn(ctx(7L, "HR_MANAGER"));
        when(repository.findBatch(1L, 10L)).thenReturn(Optional.of(batch("PENDING_APPROVAL", 6L, 7L, HASH64)));
        assertThatThrownBy(() -> service.reject(10L, Map.of("comment", "自审驳回理由充分")))
                .isInstanceOf(BizException.class)
                .extracting(this::codeOf)
                .isEqualTo(45022);

        when(repository.findBatch(1L, 10L)).thenReturn(Optional.of(batch("CALIBRATING", 6L, 7L, HASH64)));
        assertThatThrownBy(() -> service.reject(10L, Map.of("comment", "非待审批状态驳回理由")))
                .isInstanceOf(BizException.class)
                .extracting(this::codeOf)
                .isEqualTo(45010);
    }

    @Test
    void rejectSuccessUpdatesStatusAndWritesFlow() {
        when(guard.require(TalentPermissionCatalog.INV_APPROVE)).thenReturn(ctx(8L, "REVIEWER"));
        when(repository.findBatch(1L, 10L)).thenReturn(Optional.of(batch("PENDING_APPROVAL", 6L, 7L, HASH64)));
        when(repository.casRejectBatch(10L, 6L, "请补充关键岗位校准依据")).thenReturn(1);

        Map<String, Object> out = service.reject(10L,
                Map.of("expectedVersion", 6L, "comment", "请补充关键岗位校准依据"));
        assertThat(out.get("status")).isEqualTo("REJECTED");
        assertThat(out.get("version")).isEqualTo(7L);
        verify(repository).insertApproval(eq(1L), eq(10L), eq(1), eq("REJECT"),
                eq("PENDING_APPROVAL"), eq("REJECTED"), eq(8L), anyString(), eq("请补充关键岗位校准依据"), eq(HASH64));
        verify(auditService).record(eq(1L), eq("INV_REJECTED"), eq("INVENTORY_BATCH"), eq("10"), anyString());
        verify(eventPublisher).notifyUser(eq(7L), eq("SYSTEM"), anyString(), anyString());
    }

    @Test
    void listApprovalsMapsCamelCaseAndFallbackOperatorName() {
        when(guard.require(TalentPermissionCatalog.INV_VIEW)).thenReturn(ctx(7L, "HR_MANAGER"));
        when(repository.findBatch(1L, 10L)).thenReturn(Optional.of(batch("APPROVED", 8L, 7L, HASH64)));
        when(repository.findApprovals(10L)).thenReturn(List.of(
                new ApprovalRow(1L, 1, "SUBMIT", "CALIBRATING", "PENDING_APPROVAL", 7L, "王人力", "提交", "2026-12-01"),
                new ApprovalRow(2L, 1, "APPROVE", "PENDING_APPROVAL", "APPROVED", 8L, null, null, "2026-12-02")));

        List<Map<String, Object>> list = service.listApprovals(10L);
        assertThat(list).hasSize(2);
        assertThat(list.get(0).get("fromStatus")).isEqualTo("CALIBRATING");
        assertThat(list.get(0).get("operatorName")).isEqualTo("王人力");
        assertThat(list.get(1).get("operatorName")).isEqualTo("用户8");
        assertThat(list.get(1)).containsKey("revision");
    }

    @Test
    void identicalProjectCanBeReusedButChangedResultsCannot() {
        var incoming = Map.<String,Object>of("project_name","系统演练","outcome_summary","已完成","skill_tags","开发、复核");
        var ok = new InventoryApprovalRepository.ProjectMatch(11L,incoming,"系统演练",null,"参与成员","已完成",
                List.of("复核","开发"),"VERIFIED",null,null);
        InventoryApprovalFlowService.validateExistingProjects(List.of(ok));
        var self = new InventoryApprovalRepository.ProjectMatch(12L,incoming,"系统演练",null,"参与成员","已完成",
                List.of("复核","开发"),"UNVERIFIED",null,null);
        InventoryApprovalFlowService.validateExistingProjects(List.of(self));
        var bad = new InventoryApprovalRepository.ProjectMatch(11L,incoming,"系统演练",null,"参与成员","不同",
                List.of("复核","开发"),"VERIFIED",null,null);
        org.junit.jupiter.api.Assertions.assertThrows(BizException.class,
                () -> InventoryApprovalFlowService.validateExistingProjects(List.of(bad)));
    }

    @Test
    void existingProjectWithoutDatesCannotBeSilentlyVerifiedByDatedImport() {
        var incoming = Map.<String,Object>of("project_name","项目","start_date","2025-01-10","end_date","2025-11-20");
        var legacy = new InventoryApprovalRepository.ProjectMatch(1L,incoming,"项目",null,"参与成员",null,List.of(),"UNVERIFIED",null,null);
        var conflict = org.junit.jupiter.api.Assertions.assertThrows(BizException.class,
                () -> InventoryApprovalFlowService.validateExistingProjects(List.of(legacy)));
        assertThat(conflict.getCode()).isEqualTo(45020);
    }

    @Test
    void datesAreComparedIndividuallyIncludingNullAndCamelCase() {
        var start = java.time.LocalDate.of(2025,1,10);
        var end = java.time.LocalDate.of(2025,11,20);
        var input = Map.<String,Object>of("startDate",start.toString(),"endDate",end.toString());
        for (var state : List.of("VERIFIED","UNVERIFIED")) {
            var matched = new InventoryApprovalRepository.ProjectMatch(1L,input,"导入项目",null,"参与成员",
                    null,List.of(),state,start,end);
            InventoryApprovalFlowService.validateExistingProjects(List.of(matched));
            for (var other : new java.time.LocalDate[][] {{start.plusDays(1),end}, {start,end.plusDays(1)},
                    {start,null}, {null,end}}) {
                var changed = new InventoryApprovalRepository.ProjectMatch(1L,input,"导入项目",null,"参与成员",
                        null,List.of(),state,other[0],other[1]);
                var error = org.junit.jupiter.api.Assertions.assertThrows(BizException.class,
                        () -> InventoryApprovalFlowService.validateExistingProjects(List.of(changed)));
                assertThat(error.getCode()).isEqualTo(45020);
            }
        }
    }
}
