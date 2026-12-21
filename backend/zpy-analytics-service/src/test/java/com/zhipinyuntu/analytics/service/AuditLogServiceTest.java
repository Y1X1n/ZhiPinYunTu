package com.zhipinyuntu.analytics.service;

import com.zhipinyuntu.analytics.dto.AuditLogItem;
import com.zhipinyuntu.analytics.repository.AnalyticsRepository;
import com.zhipinyuntu.analytics.repository.AnalyticsRepository.AuditLogRow;
import com.zhipinyuntu.common.error.BizException;
import com.zhipinyuntu.common.result.PageResult;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DataAccessResourceFailureException;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * AuditLogService 单测（Mockito 隔离 AnalyticsRepository）：
 * 四来源聚合映射（id / targetType / summary / detail / actorId / createdAt）、类型过滤与非法类型 10002、
 * 分页归一与 offset、空结果跳过列表查询、UNION 失败按来源降级归并（单源异常跳过）、内存分页、全部失败返回空页。
 */
@ExtendWith(MockitoExtension.class)
class AuditLogServiceTest {

    private static final Instant BASE = Instant.parse("2026-12-21T02:00:00Z");

    @Mock
    private AnalyticsRepository repository;

    private AuditLogService service;

    @BeforeEach
    void setUp() {
        service = new AuditLogService(repository);
    }

    // ------------------------------------------------------------------ 测试数据构造

    private static AuditLogRow companyRow(long id, String action, String reason, Long actorId,
                                          long companyId, Instant at) {
        return new AuditLogRow(AnalyticsRepository.LOG_TYPE_COMPANY_AUDIT, id, actorId, companyId,
                action, reason, null, null, null, null, at);
    }

    private static AuditLogRow jobRow(long id, String decision, String reason, String riskLevel, Long reviewerId,
                                      long jobId, Instant at) {
        return new AuditLogRow(AnalyticsRepository.LOG_TYPE_JOB_REVIEW, id, reviewerId, jobId,
                decision, reason, riskLevel, null, null, null, at);
    }

    private static AuditLogRow reportRow(long id, String status, String reason, Long handledBy, long jobId,
                                         String jobTitle, String note, Instant at) {
        return new AuditLogRow(AnalyticsRepository.LOG_TYPE_REPORT_HANDLE, id, handledBy, id,
                status, reason, null, note, jobId, jobTitle, at);
    }

    private static AuditLogRow userRow(long id, String action, Long adminId, long targetUserId,
                                       String detail, Instant at) {
        return new AuditLogRow(AnalyticsRepository.LOG_TYPE_USER_STATUS, id, adminId, targetUserId,
                action, detail, null, null, null, null, at);
    }

    private static AuditLogRow userWarnRow(long id, Long adminId, long targetUserId, String reason, Instant at) {
        return new AuditLogRow(AnalyticsRepository.LOG_TYPE_USER_WARN, id, adminId, targetUserId,
                "USER_WARNED", reason, null, null, null, null, at);
    }

    private static AuditLogRow adminOpRow(long id, String action, Long adminId, long targetId,
                                          String detail, Instant at) {
        return new AuditLogRow(AnalyticsRepository.LOG_TYPE_ADMIN_OP, id, adminId, targetId,
                action, detail, null, null, null, null, at);
    }

    private static OffsetDateTime at(Instant instant) {
        return OffsetDateTime.ofInstant(instant, ZoneId.systemDefault());
    }

    // ------------------------------------------------------------------ 正常路径（SQL UNION 聚合）

    @Test
    void listAuditLogs_allTypes_mapsAllSourcesWithPagination() {
        List<AuditLogRow> rows = List.of(
                companyRow(27, "APPROVE", "材料齐全", 1L, 22L, BASE),
                jobRow(11, "REJECT", "含违规内容", "HIGH", 1L, 8L, BASE.minusSeconds(10)),
                reportRow(5, "RESOLVED", "虚假信息", 1L, 11L, "Java工程师", "违规属实", BASE.minusSeconds(20)),
                userRow(3, "USER_DISABLED", 1L, 44L, "status: ACTIVE → DISABLED", BASE.minusSeconds(30)));
        when(repository.auditLogCount(null)).thenReturn(14L);
        when(repository.auditLogPage(null, 5, 10L)).thenReturn(rows);

        PageResult<AuditLogItem> result = service.listAuditLogs(null, 3, 5);

        assertThat(result.total()).isEqualTo(14L);
        assertThat(result.page()).isEqualTo(3);
        assertThat(result.pageSize()).isEqualTo(5);
        assertThat(result.items()).hasSize(4);

        AuditLogItem company = result.items().get(0);
        assertThat(company.id()).isEqualTo("COMPANY_AUDIT-27");
        assertThat(company.logType()).isEqualTo("COMPANY_AUDIT");
        assertThat(company.actorId()).isEqualTo(1L);
        assertThat(company.targetType()).isEqualTo("COMPANY");
        assertThat(company.targetId()).isEqualTo(22L);
        assertThat(company.summary()).isEqualTo("企业认证审核：通过");
        assertThat(company.detail()).isEqualTo("reason: 材料齐全");
        assertThat(company.createdAt()).isEqualTo(at(BASE));

        AuditLogItem job = result.items().get(1);
        assertThat(job.id()).isEqualTo("JOB_REVIEW-11");
        assertThat(job.targetType()).isEqualTo("JOB");
        assertThat(job.targetId()).isEqualTo(8L);
        assertThat(job.summary()).isEqualTo("职位审核：驳回");
        assertThat(job.detail()).isEqualTo("risk_level: HIGH; reason: 含违规内容");

        AuditLogItem report = result.items().get(2);
        assertThat(report.id()).isEqualTo("REPORT_HANDLE-5");
        assertThat(report.targetType()).isEqualTo("REPORT");
        assertThat(report.targetId()).isEqualTo(5L);
        assertThat(report.summary()).isEqualTo("举报处置：已处理");
        assertThat(report.detail()).isEqualTo("jobId: 11; jobTitle: Java工程师; reason: 虚假信息; note: 违规属实");

        AuditLogItem user = result.items().get(3);
        assertThat(user.id()).isEqualTo("USER_STATUS-3");
        assertThat(user.logType()).isEqualTo("USER_STATUS");
        assertThat(user.actorId()).isEqualTo(1L);
        assertThat(user.targetType()).isEqualTo("USER");
        assertThat(user.targetId()).isEqualTo(44L);
        assertThat(user.summary()).isEqualTo("用户状态：禁用");
        assertThat(user.detail()).isEqualTo("status: ACTIVE → DISABLED");
    }

    @Test
    void listAuditLogs_typeFilter_trimsAndPassesTypeToRepository() {
        AuditLogRow row = jobRow(12, "APPROVE", null, "LOW", 1L, 11L, BASE);
        when(repository.auditLogCount("JOB_REVIEW")).thenReturn(1L);
        when(repository.auditLogPage("JOB_REVIEW", 10, 0L)).thenReturn(List.of(row));

        PageResult<AuditLogItem> result = service.listAuditLogs("  JOB_REVIEW  ", 1, 10);

        assertThat(result.total()).isEqualTo(1L);
        assertThat(result.items()).hasSize(1);
        assertThat(result.items().get(0).logType()).isEqualTo("JOB_REVIEW");
        verify(repository).auditLogCount("JOB_REVIEW");
        verify(repository).auditLogPage("JOB_REVIEW", 10, 0L);
    }

    @Test
    void listAuditLogs_blankTypeMeansAll() {
        when(repository.auditLogCount(null)).thenReturn(0L);

        PageResult<AuditLogItem> result = service.listAuditLogs("   ", 1, 10);

        assertThat(result.total()).isZero();
        assertThat(result.items()).isEmpty();
        verify(repository).auditLogCount(null);
    }

    @Test
    void listAuditLogs_invalidType_throws10002WithoutQuerying() {
        assertThatThrownBy(() -> service.listAuditLogs("FAVORITE", 1, 10))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(10002));
        assertThatThrownBy(() -> service.listAuditLogs("job_review", 1, 10))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(10002));

        verifyNoInteractions(repository);
    }

    @Test
    void listAuditLogs_emptyTotal_skipsPageQuery() {
        when(repository.auditLogCount("USER_STATUS")).thenReturn(0L);

        PageResult<AuditLogItem> result = service.listAuditLogs("USER_STATUS", 1, 10);

        assertThat(result.total()).isZero();
        assertThat(result.items()).isEmpty();
        verify(repository, never()).auditLogPage(any(), anyInt(), anyLong());
    }

    @Test
    void listAuditLogs_emptyPageBeyondLast_keepsTotalAndReturnsEmptyItems() {
        when(repository.auditLogCount(null)).thenReturn(3L);
        when(repository.auditLogPage(null, 10, 50L)).thenReturn(List.of());

        PageResult<AuditLogItem> result = service.listAuditLogs(null, 6, 10);

        assertThat(result.total()).isEqualTo(3L);
        assertThat(result.page()).isEqualTo(6);
        assertThat(result.items()).isEmpty();
    }

    @Test
    void listAuditLogs_clampsPageAndPageSize() {
        when(repository.auditLogCount(null)).thenReturn(0L);

        PageResult<AuditLogItem> zero = service.listAuditLogs(null, 0, 0);
        assertThat(zero.page()).isEqualTo(1);
        assertThat(zero.pageSize()).isEqualTo(10);

        PageResult<AuditLogItem> huge = service.listAuditLogs(null, -5, 500);
        assertThat(huge.page()).isEqualTo(1);
        assertThat(huge.pageSize()).isEqualTo(100);
    }

    // ------------------------------------------------------------------ 降级路径（单源失败跳过归并）

    @Test
    void listAuditLogs_unionFailure_fallsBackPerSourceSkippingFailedSource() {
        Instant t0 = BASE;
        when(repository.auditLogCount(null)).thenThrow(new DataAccessResourceFailureException("union failed"));
        when(repository.auditLogRowsBySource("COMPANY_AUDIT")).thenReturn(List.of(
                companyRow(1, "SUBMIT", null, 44L, 22L, t0),
                companyRow(2, "APPROVE", null, 1L, 22L, t0.minusSeconds(30))));
        when(repository.auditLogRowsBySource("JOB_REVIEW")).thenReturn(List.of(
                jobRow(11, "APPROVE", null, "LOW", 1L, 11L, t0.minusSeconds(10))));
        when(repository.auditLogRowsBySource("REPORT_HANDLE"))
                .thenThrow(new DataAccessResourceFailureException("reports failed"));
        when(repository.auditLogRowsBySource("USER_STATUS")).thenReturn(List.of(
                userRow(1, "USER_ENABLED", 1L, 44L, "status: DISABLED → ACTIVE", t0.minusSeconds(20))));

        PageResult<AuditLogItem> result = service.listAuditLogs(null, 1, 5);

        // REPORT_HANDLE 降级跳过，其余三源归并后按 createdAt DESC 排序
        assertThat(result.total()).isEqualTo(4L);
        assertThat(result.page()).isEqualTo(1);
        assertThat(result.pageSize()).isEqualTo(5);
        assertThat(result.items()).extracting(AuditLogItem::id)
                .containsExactly("COMPANY_AUDIT-1", "JOB_REVIEW-11", "USER_STATUS-1", "COMPANY_AUDIT-2");
        verify(repository, never()).auditLogPage(any(), anyInt(), anyLong());
        verify(repository).auditLogRowsBySource("COMPANY_AUDIT");
        verify(repository).auditLogRowsBySource("JOB_REVIEW");
        verify(repository).auditLogRowsBySource("REPORT_HANDLE");
        verify(repository).auditLogRowsBySource("USER_STATUS");
    }

    @Test
    void listAuditLogs_fallback_mergesSortsAndPagesInMemory() {
        when(repository.auditLogCount(null)).thenThrow(new DataAccessResourceFailureException("union failed"));
        when(repository.auditLogRowsBySource("COMPANY_AUDIT")).thenReturn(List.of(
                companyRow(1, "APPROVE", null, 1L, 10L, BASE.minusSeconds(50)),
                companyRow(2, "REJECT", "材料不符", 1L, 11L, BASE.minusSeconds(10))));
        when(repository.auditLogRowsBySource("JOB_REVIEW")).thenReturn(List.of(
                jobRow(1, "APPROVE", null, "LOW", 1L, 1L, BASE.minusSeconds(40)),
                jobRow(2, "APPROVE", null, "LOW", 1L, 2L, BASE.plusSeconds(5))));
        when(repository.auditLogRowsBySource("REPORT_HANDLE")).thenReturn(List.of(
                reportRow(1, "DISMISSED", "不实", 1L, 3L, "职位A", null, BASE.minusSeconds(20))));
        when(repository.auditLogRowsBySource("USER_STATUS")).thenReturn(List.of(
                userRow(1, "USER_DISABLED", 1L, 9L, "status: ACTIVE → DISABLED", BASE.minusSeconds(30))));

        PageResult<AuditLogItem> result = service.listAuditLogs(null, 2, 2);

        assertThat(result.total()).isEqualTo(6L);
        assertThat(result.page()).isEqualTo(2);
        assertThat(result.pageSize()).isEqualTo(2);
        assertThat(result.items()).extracting(AuditLogItem::id)
                .containsExactly("REPORT_HANDLE-1", "USER_STATUS-1");

        PageResult<AuditLogItem> firstPage = service.listAuditLogs(null, 1, 2);
        assertThat(firstPage.items()).extracting(AuditLogItem::id)
                .containsExactly("JOB_REVIEW-2", "COMPANY_AUDIT-2");
    }

    @Test
    void listAuditLogs_fallbackWithType_queriesOnlySelectedSource() {
        when(repository.auditLogCount("USER_STATUS")).thenThrow(new DataAccessResourceFailureException("union failed"));
        when(repository.auditLogRowsBySource("USER_STATUS")).thenReturn(List.of(
                userRow(7, "USER_DISABLED", 1L, 44L, "status: ACTIVE → DISABLED", BASE)));

        PageResult<AuditLogItem> result = service.listAuditLogs("USER_STATUS", 1, 10);

        assertThat(result.total()).isEqualTo(1L);
        assertThat(result.items()).extracting(AuditLogItem::id).containsExactly("USER_STATUS-7");
        verify(repository).auditLogRowsBySource("USER_STATUS");
        verify(repository, never()).auditLogRowsBySource("COMPANY_AUDIT");
        verify(repository, never()).auditLogRowsBySource("JOB_REVIEW");
        verify(repository, never()).auditLogRowsBySource("REPORT_HANDLE");
    }

    @Test
    void listAuditLogs_fallbackAllSourcesFail_returnsEmptyPage() {
        DataAccessResourceFailureException failure = new DataAccessResourceFailureException("db down");
        when(repository.auditLogCount(null)).thenThrow(failure);
        when(repository.auditLogRowsBySource(any())).thenThrow(failure);

        PageResult<AuditLogItem> result = service.listAuditLogs(null, 1, 10);

        assertThat(result.total()).isZero();
        assertThat(result.page()).isEqualTo(1);
        assertThat(result.pageSize()).isEqualTo(10);
        assertThat(result.items()).isEmpty();
    }

    // ------------------------------------------------------------------ 映射细节（summary / detail / actorId null）

    @Test
    void toItem_mapsCompanyAuditSubmitAndRejectSummariesWithNullableActor() {
        AuditLogItem submit = AuditLogService.toItem(
                companyRow(3, "SUBMIT", null, null, 21L, BASE));
        assertThat(submit.id()).isEqualTo("COMPANY_AUDIT-3");
        assertThat(submit.targetType()).isEqualTo("COMPANY");
        assertThat(submit.targetId()).isEqualTo(21L);
        assertThat(submit.actorId()).isNull();
        assertThat(submit.summary()).isEqualTo("企业认证审核：提交");
        assertThat(submit.detail()).isNull();

        AuditLogItem reject = AuditLogService.toItem(
                companyRow(4, "REJECT", " 营业执照不清晰 ", 1L, 21L, BASE));
        assertThat(reject.summary()).isEqualTo("企业认证审核：驳回");
        assertThat(reject.detail()).isEqualTo("reason: 营业执照不清晰");
    }

    @Test
    void toItem_mapsJobReviewApproveAndReportDismissed() {
        AuditLogItem approve = AuditLogService.toItem(jobRow(9, "APPROVE", null, "LOW", 1L, 8L, BASE));
        assertThat(approve.targetType()).isEqualTo("JOB");
        assertThat(approve.targetId()).isEqualTo(8L);
        assertThat(approve.summary()).isEqualTo("职位审核：通过");
        assertThat(approve.detail()).isEqualTo("risk_level: LOW");

        AuditLogItem dismissed = AuditLogService.toItem(
                reportRow(6, "DISMISSED", "不实举报", 1L, 12L, "前端工程师", "核实无异常", BASE));
        assertThat(dismissed.id()).isEqualTo("REPORT_HANDLE-6");
        assertThat(dismissed.targetType()).isEqualTo("REPORT");
        assertThat(dismissed.targetId()).isEqualTo(6L);
        assertThat(dismissed.summary()).isEqualTo("举报处置：已忽略");
        assertThat(dismissed.detail()).isEqualTo("jobId: 12; jobTitle: 前端工程师; reason: 不实举报; note: 核实无异常");
    }

    @Test
    void toItem_mapsUserEnabledAndUnknownActionFallbacks() {
        AuditLogItem enabled = AuditLogService.toItem(userRow(2, "USER_ENABLED", 1L, 44L,
                "status: DISABLED → ACTIVE", BASE));
        assertThat(enabled.targetType()).isEqualTo("USER");
        assertThat(enabled.summary()).isEqualTo("用户状态：启用");
        assertThat(enabled.detail()).isEqualTo("status: DISABLED → ACTIVE");

        AuditLogItem unknown = AuditLogService.toItem(userRow(3, "USER_MIGRATED", 1L, 44L, null, BASE));
        assertThat(unknown.summary()).isEqualTo("用户状态：USER_MIGRATED");
        assertThat(unknown.detail()).isNull();
    }

    @Test
    void toItem_handlesNullCreatedAt() {
        AuditLogItem item = AuditLogService.toItem(companyRow(1, "SUBMIT", null, null, 1L, null));

        assertThat(item.createdAt()).isNull();
        assertThat(item.summary()).isEqualTo("企业认证审核：提交");
    }

    // ------------------------------------------------------------------ 新来源（M8 §4.1）

    @Test
    void normalizeType_acceptsNewTypesAndRejectsUnknown() {
        assertThat(AuditLogService.normalizeType("USER_WARN")).isEqualTo("USER_WARN");
        assertThat(AuditLogService.normalizeType(" ADMIN_OP ")).isEqualTo("ADMIN_OP");
        assertThat(AuditLogService.normalizeType(null)).isNull();
        assertThatThrownBy(() -> AuditLogService.normalizeType("ADMIN_OPERATION"))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(10002));
    }

    @Test
    void listAuditLogs_userWarnType_mapsTargetTypeUserAndSummaryAndReasonDetail() {
        when(repository.auditLogCount("USER_WARN")).thenReturn(1L);
        when(repository.auditLogPage("USER_WARN", 10, 0L)).thenReturn(List.of(
                userWarnRow(4, 1L, 44L, "发布虚假职位", BASE)));

        PageResult<AuditLogItem> result = service.listAuditLogs("USER_WARN", 1, 10);

        AuditLogItem item = result.items().get(0);
        assertThat(item.id()).isEqualTo("USER_WARN-4");
        assertThat(item.logType()).isEqualTo("USER_WARN");
        assertThat(item.actorId()).isEqualTo(1L);
        assertThat(item.targetType()).isEqualTo("USER");
        assertThat(item.targetId()).isEqualTo(44L);
        assertThat(item.summary()).isEqualTo("用户警告");
        assertThat(item.detail()).isEqualTo("发布虚假职位");
        assertThat(item.createdAt()).isEqualTo(at(BASE));
    }

    @Test
    void listAuditLogs_adminOpType_mapsTargetTypeSystemAndBlankDetailToNull() {
        when(repository.auditLogCount("ADMIN_OP")).thenReturn(1L);
        when(repository.auditLogPage("ADMIN_OP", 10, 0L)).thenReturn(List.of(
                adminOpRow(9, "ROLE_CREATED", 1L, 3L, "   ", BASE)));

        PageResult<AuditLogItem> result = service.listAuditLogs("ADMIN_OP", 1, 10);

        AuditLogItem item = result.items().get(0);
        assertThat(item.id()).isEqualTo("ADMIN_OP-9");
        assertThat(item.logType()).isEqualTo("ADMIN_OP");
        assertThat(item.targetType()).isEqualTo("SYSTEM");
        assertThat(item.targetId()).isEqualTo(3L);
        assertThat(item.summary()).isEqualTo("角色权限：新建角色");
        assertThat(item.detail()).isNull();
    }

    @Test
    void toItem_adminOp_mapsAllKnownActionsToChineseSummary() {
        String[][] mappings = {
                {"ADMIN_CREATED", "管理员账号：创建"},
                {"ADMIN_STATUS", "管理员账号：状态变更"},
                {"ADMIN_ROLE_CHANGED", "管理员账号：修改角色"},
                {"ADMIN_PASSWORD_RESET", "管理员账号：重置密码"},
                {"ROLE_CREATED", "角色权限：新建角色"},
                {"ROLE_UPDATED", "角色权限：修改角色"},
                {"ROLE_DELETED", "角色权限：删除角色"},
                {"DICT_CREATED", "数据字典：新增"},
                {"DICT_UPDATED", "数据字典：修改"},
                {"DICT_DELETED", "数据字典：删除"},
                {"ANNOUNCEMENT_CREATED", "公告管理：新建"},
                {"ANNOUNCEMENT_UPDATED", "公告管理：修改"},
                {"ANNOUNCEMENT_DELETED", "公告管理：删除"},
                {"RISK_CONFIG_UPDATED", "风控规则：更新配置"},
                {"SENSITIVE_WORD_CREATED", "敏感词库：新增"},
                {"SENSITIVE_WORD_UPDATED", "敏感词库：修改"},
                {"SENSITIVE_WORD_DELETED", "敏感词库：删除"},
                {"SENSITIVE_WORDS_BATCH", "敏感词库：批量新增"},
        };
        for (String[] pair : mappings) {
            AuditLogItem item = AuditLogService.toItem(
                    adminOpRow(1, pair[0], 1L, 0L, "detail-" + pair[0], BASE));
            assertThat(item.summary()).as("action %s", pair[0]).isEqualTo(pair[1]);
            assertThat(item.detail()).isEqualTo("detail-" + pair[0]);
            assertThat(item.targetType()).isEqualTo("SYSTEM");
        }
    }

    @Test
    void toItem_adminOp_unknownOrMissingActionFallbacks() {
        AuditLogItem unknown = AuditLogService.toItem(adminOpRow(2, "CUSTOM_EVENT", 1L, 0L, "d", BASE));
        assertThat(unknown.summary()).isEqualTo("CUSTOM_EVENT");
        assertThat(unknown.detail()).isEqualTo("d");

        AuditLogItem blank = AuditLogService.toItem(adminOpRow(3, "  ", 1L, 0L, null, BASE));
        assertThat(blank.summary()).isNull();
        assertThat(blank.detail()).isNull();
    }

    @Test
    void listAuditLogsForExport_returnsMappedRowsAndPassesTypeAndLimit() {
        when(repository.auditLogPage("USER_WARN", 5000, 0L)).thenReturn(List.of(
                userWarnRow(4, 1L, 44L, "违规", BASE)));
        when(repository.auditLogPage(null, 5000, 0L)).thenReturn(null);

        List<AuditLogItem> filtered = service.listAuditLogsForExport("USER_WARN", 5000);
        assertThat(filtered).extracting(AuditLogItem::id).containsExactly("USER_WARN-4");
        assertThat(((AuditLogItem) filtered.get(0)).summary()).isEqualTo("用户警告");

        assertThat(service.listAuditLogsForExport(null, 5000)).isEmpty();
    }

    @Test
    void listAuditLogsForExport_invalidType_throws10002WithoutQuerying() {
        assertThatThrownBy(() -> service.listAuditLogsForExport("BOGUS", 5000))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(10002));
        verifyNoInteractions(repository);
    }

    @Test
    void listAuditLogsForExport_unionFailure_fallsBackAndLimitsRows() {
        when(repository.auditLogPage(null, 5000, 0L))
                .thenThrow(new DataAccessResourceFailureException("union failed"));
        when(repository.auditLogRowsBySource("COMPANY_AUDIT")).thenReturn(List.of(
                companyRow(1, "APPROVE", null, 1L, 10L, BASE.minusSeconds(10)),
                companyRow(2, "REJECT", null, 1L, 11L, BASE.minusSeconds(50))));
        when(repository.auditLogRowsBySource("USER_WARN")).thenReturn(List.of(
                userWarnRow(3, 1L, 44L, "警告", BASE)));
        when(repository.auditLogRowsBySource("ADMIN_OP")).thenReturn(List.of(
                adminOpRow(4, "ADMIN_CREATED", 1L, 9L, "phone=1, role=OPS", BASE.minusSeconds(20))));

        List<AuditLogItem> rows = service.listAuditLogsForExport(null, 2);

        assertThat(rows).extracting(AuditLogItem::id).containsExactly("USER_WARN-3", "COMPANY_AUDIT-1");
        verify(repository).auditLogRowsBySource("ADMIN_OP");
    }

    @Test
    void listAuditLogsForExport_unionFailure_capsEachSourceAt5000() {
        when(repository.auditLogPage(null, 10000, 0L))
                .thenThrow(new DataAccessResourceFailureException("union failed"));
        List<AuditLogRow> many = new ArrayList<>();
        for (int i = 0; i < 5005; i++) {
            many.add(userWarnRow(i + 1L, 1L, 44L, "warn-" + i, BASE.minusSeconds(i)));
        }
        when(repository.auditLogRowsBySource("USER_WARN")).thenReturn(many);
        when(repository.auditLogRowsBySource(argThat(source -> !"USER_WARN".equals(source))))
                .thenReturn(List.of());

        List<AuditLogItem> rows = service.listAuditLogsForExport(null, 10000);

        assertThat(rows).hasSize(5000);
        assertThat(rows.get(0).id()).isEqualTo("USER_WARN-1");
        assertThat(rows.get(rows.size() - 1).id()).isEqualTo("USER_WARN-5000");
        verify(repository).auditLogRowsBySource("USER_WARN");
    }

    @Test
    void listAuditLogs_fallback_capsEachSourceAt5000() {
        when(repository.auditLogCount(null))
                .thenThrow(new DataAccessResourceFailureException("union failed"));
        List<AuditLogRow> many = new ArrayList<>();
        for (int i = 0; i < 5005; i++) {
            many.add(userWarnRow(i + 1L, 1L, 44L, "warn-" + i, BASE.minusSeconds(i)));
        }
        when(repository.auditLogRowsBySource("USER_WARN")).thenReturn(many);
        when(repository.auditLogRowsBySource(argThat(source -> !"USER_WARN".equals(source))))
                .thenReturn(List.of());

        PageResult<AuditLogItem> result = service.listAuditLogs("USER_WARN", 1, 10);

        assertThat(result.total()).isEqualTo(5000L);
        assertThat(result.items()).hasSize(10);
    }
}
