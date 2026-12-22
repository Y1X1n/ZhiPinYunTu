package com.zhipinyuntu.analytics.service;

import com.zhipinyuntu.analytics.dto.AuditLogItem;
import com.zhipinyuntu.analytics.repository.AnalyticsRepository;
import com.zhipinyuntu.analytics.repository.AnalyticsRepository.AuditLogRow;
import com.zhipinyuntu.common.error.BizException;
import com.zhipinyuntu.common.error.CommonErrorCode;
import com.zhipinyuntu.common.result.PageResult;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;

/**
 * 管理端操作日志聚合业务（ADM-SYS-03，M4_CONTRACTS §3.2 / M8_CONTRACTS §4.1）：
 * 只读聚合七个来源并按 created_at DESC 统一分页：
 * <ul>
 *   <li>{@code COMPANY_AUDIT}：{@code company_svc.company_audits}（提交 / 通过 / 驳回 → 企业认证审核：提交/通过/驳回）；</li>
 *   <li>{@code JOB_REVIEW}：{@code job_svc.job_reviews where decision is not null}（职位审核：通过/驳回）；</li>
 *   <li>{@code REPORT_HANDLE}：{@code job_svc.reports where handled_at is not null}（举报处置：已处理/已忽略）；</li>
 *   <li>{@code USER_STATUS}：{@code user_svc.admin_operations}（仅 USER_ENABLED / USER_DISABLED → 用户状态：启用/禁用）；</li>
 *   <li>{@code USER_WARN}：{@code user_svc.admin_operations where action='USER_WARNED'}（用户警告）；</li>
 *   <li>{@code ADMIN_OP}：{@code user_svc.admin_audit_events}（管理端审计事件：管理员/角色/字典/公告/风控操作）；</li>
 *   <li>{@code TALENT_AUDIT}：{@code talent_svc.talent_audit_events}（人才管理操作：人才盘点/知识库/规则/对练/发展/成员角色操作）。</li>
 * </ul>
 *
 * <p>正常路径走单条 SQL UNION ALL + 全局 ORDER BY / LIMIT / OFFSET（分页正确性优先）；
 * 若聚合查询异常，降级为逐来源查询、单源异常跳过并记日志，Java 归并排序后内存分页。</p>
 *
 * @author zhipinyuntu
 */
@Service
public class AuditLogService {

    private static final Logger log = LoggerFactory.getLogger(AuditLogService.class);

    /** 默认每页条数。 */
    static final int DEFAULT_PAGE_SIZE = 10;

    /** 对象类型。 */
    static final String TARGET_COMPANY = "COMPANY";
    static final String TARGET_JOB = "JOB";
    static final String TARGET_REPORT = "REPORT";
    static final String TARGET_USER = "USER";
    static final String TARGET_SYSTEM = "SYSTEM";

    /** type 参数合法集合提示文案。 */
    static final String TYPE_HINT =
            "日志类型仅支持 COMPANY_AUDIT / JOB_REVIEW / REPORT_HANDLE / USER_STATUS / USER_WARN / ADMIN_OP / TALENT_AUDIT";

    /** 内存归并排序：created_at DESC（null 最后），同时间按 logType ASC、rowId DESC（与 SQL 排序口径一致）。 */
    private static final Comparator<AuditLogRow> ROW_ORDER = Comparator
            .comparing(AuditLogRow::createdAt, Comparator.nullsLast(Comparator.reverseOrder()))
            .thenComparing(AuditLogRow::logType, Comparator.nullsLast(Comparator.naturalOrder()))
            .thenComparing(Comparator.comparingLong(AuditLogRow::rowId).reversed());

    private final AnalyticsRepository repository;

    public AuditLogService(AnalyticsRepository repository) {
        this.repository = repository;
    }

    /**
     * 操作日志聚合分页查询。
     *
     * @param typeParam     日志类型：空=全部；非空仅支持 COMPANY_AUDIT / JOB_REVIEW / REPORT_HANDLE / USER_STATUS /
     *                      USER_WARN / ADMIN_OP / TALENT_AUDIT，非法 → 10002
     * @param pageParam     页码（默认 1，小于 1 按 1）
     * @param pageSizeParam 每页条数（小于 1 取默认 10，最大 100）
     */
    public PageResult<AuditLogItem> listAuditLogs(String typeParam, int pageParam, int pageSizeParam) {
        String type = normalizeType(typeParam);
        int page = PageResult.clampPage(pageParam);
        int pageSize = PageResult.clampPageSize(pageSizeParam, DEFAULT_PAGE_SIZE);
        long offset = (long) (page - 1) * pageSize;
        try {
            long total = repository.auditLogCount(type);
            if (total <= 0) {
                return PageResult.of(0, page, pageSize, List.of());
            }
            List<AuditLogRow> rows = repository.auditLogPage(type, pageSize, offset);
            List<AuditLogItem> items = rows == null
                    ? List.of()
                    : rows.stream().filter(Objects::nonNull).map(AuditLogService::toItem).toList();
            return PageResult.of(total, page, pageSize, items);
        } catch (RuntimeException ex) {
            log.warn("操作日志聚合查询失败，降级为按来源分别查询归并 type={}: {}", type, ex.toString());
            return fallback(type, page, pageSize, offset);
        }
    }

    /**
     * 操作日志导出查询（M8_CONTRACTS §4.3）：按现有倒序取前 {@code limit} 条，不做分页；非法类型 → 10002。
     * 聚合查询异常时降级为逐来源查询归并排序后截取前 {@code limit} 条（与分页降级同口径）。
     */
    public List<AuditLogItem> listAuditLogsForExport(String typeParam, int limit) {
        String type = normalizeType(typeParam);
        int max = Math.max(1, limit);
        try {
            List<AuditLogRow> rows = repository.auditLogPage(type, max, 0L);
            return rows == null
                    ? List.of()
                    : rows.stream().filter(Objects::nonNull).map(AuditLogService::toItem).toList();
        } catch (RuntimeException ex) {
            log.warn("操作日志导出聚合查询失败，降级为按来源分别查询归并 type={}: {}", type, ex.toString());
            List<AuditLogRow> merged = new ArrayList<>();
            for (String source : type == null ? AnalyticsRepository.AUDIT_LOG_TYPES : List.of(type)) {
                try {
                    List<AuditLogRow> rows = repository.auditLogRowsBySource(source);
                    if (rows != null) {
                        rows.stream().filter(Objects::nonNull)
                                .limit(AnalyticsRepository.AUDIT_LOG_SOURCE_LIMIT)
                                .forEach(merged::add);
                    }
                } catch (RuntimeException sourceEx) {
                    log.warn("操作日志来源查询失败，降级跳过 source={}: {}", source, sourceEx.toString());
                }
            }
            merged.sort(ROW_ORDER);
            return merged.stream().limit(max).map(AuditLogService::toItem).toList();
        }
    }

    /**
     * 降级路径：逐来源查询（单源异常跳过并记 warn 日志），Java 归并排序后内存分页。
     */
    private PageResult<AuditLogItem> fallback(String type, int page, int pageSize, long offset) {
        List<String> sources = type == null ? AnalyticsRepository.AUDIT_LOG_TYPES : List.of(type);
        List<AuditLogRow> merged = new ArrayList<>();
        for (String source : sources) {
            try {
                List<AuditLogRow> rows = repository.auditLogRowsBySource(source);
                if (rows != null) {
                    rows.stream().filter(Objects::nonNull)
                            .limit(AnalyticsRepository.AUDIT_LOG_SOURCE_LIMIT)
                            .forEach(merged::add);
                }
            } catch (RuntimeException ex) {
                log.warn("操作日志来源查询失败，降级跳过 source={}: {}", source, ex.toString());
            }
        }
        merged.sort(ROW_ORDER);
        long total = merged.size();
        int from = (int) Math.min(total, offset);
        int to = (int) Math.min(total, offset + pageSize);
        List<AuditLogItem> items = merged.subList(from, to).stream()
                .map(AuditLogService::toItem)
                .toList();
        return PageResult.of(total, page, pageSize, items);
    }

    /**
     * 日志类型归一：null / 空白视为全部；非空必须为约定的七种类型之一，否则 10002。
     */
    static String normalizeType(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        String trimmed = value.trim();
        if (!AnalyticsRepository.AUDIT_LOG_TYPES.contains(trimmed)) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, TYPE_HINT);
        }
        return trimmed;
    }

    // ------------------------------------------------------------------
    // 行 → 对外条目映射
    // ------------------------------------------------------------------

    /**
     * 聚合原始行 → {@link AuditLogItem}：id = {@code <logType>-<rowId>}，按来源映射 targetType / summary / detail。
     */
    static AuditLogItem toItem(AuditLogRow row) {
        String logType = row.logType();
        OffsetDateTime createdAt = row.createdAt() == null
                ? null
                : OffsetDateTime.ofInstant(row.createdAt(), ZoneId.systemDefault());
        String targetType = blankToNull(row.targetType());
        if (targetType == null) {
            targetType = targetTypeOf(logType);
        }
        return new AuditLogItem(
                logType + "-" + row.rowId(),
                logType,
                row.actorId(),
                targetType,
                row.targetId(),
                summaryOf(row),
                detailOf(row),
                createdAt);
    }

    private static String targetTypeOf(String logType) {
        if (logType == null) {
            return null;
        }
        return switch (logType) {
            case AnalyticsRepository.LOG_TYPE_COMPANY_AUDIT -> TARGET_COMPANY;
            case AnalyticsRepository.LOG_TYPE_JOB_REVIEW -> TARGET_JOB;
            case AnalyticsRepository.LOG_TYPE_REPORT_HANDLE -> TARGET_REPORT;
            case AnalyticsRepository.LOG_TYPE_USER_STATUS -> TARGET_USER;
            case AnalyticsRepository.LOG_TYPE_USER_WARN -> TARGET_USER;
            case AnalyticsRepository.LOG_TYPE_ADMIN_OP -> TARGET_SYSTEM;
            case AnalyticsRepository.LOG_TYPE_TALENT_AUDIT -> TARGET_SYSTEM;
            default -> logType;
        };
    }

    /**
     * 中文摘要：企业认证审核：提交/通过/驳回；职位审核：通过/驳回；举报处置：已处理/已忽略；用户状态：启用/禁用；
     * 用户警告；管理操作（ADMIN_OP 按 action 全表映射，未知 action 原样返回）；
     * 人才管理操作（TALENT_AUDIT 按 action 映射中文摘要，未知 action 回退 action 原值或 summary 文本）。
     */
    static String summaryOf(AuditLogRow row) {
        String logType = row.logType() == null ? "" : row.logType();
        String action = row.action() == null ? "" : row.action().trim();
        return switch (logType) {
            case AnalyticsRepository.LOG_TYPE_COMPANY_AUDIT -> switch (action) {
                case "SUBMIT" -> "企业认证审核：提交";
                case "APPROVE" -> "企业认证审核：通过";
                case "REJECT" -> "企业认证审核：驳回";
                default -> action.isEmpty() ? "企业认证审核" : "企业认证审核：" + action;
            };
            case AnalyticsRepository.LOG_TYPE_JOB_REVIEW -> switch (action) {
                case "APPROVE" -> "职位审核：通过";
                case "REJECT" -> "职位审核：驳回";
                default -> action.isEmpty() ? "职位审核" : "职位审核：" + action;
            };
            case AnalyticsRepository.LOG_TYPE_REPORT_HANDLE -> switch (action) {
                case "RESOLVED" -> "举报处置：已处理";
                case "DISMISSED" -> "举报处置：已忽略";
                default -> action.isEmpty() ? "举报处置" : "举报处置：" + action;
            };
            case AnalyticsRepository.LOG_TYPE_USER_STATUS -> switch (action) {
                case "USER_ENABLED" -> "用户状态：启用";
                case "USER_DISABLED" -> "用户状态：禁用";
                default -> action.isEmpty() ? "用户状态" : "用户状态：" + action;
            };
            case AnalyticsRepository.LOG_TYPE_USER_WARN -> "用户警告";
            case AnalyticsRepository.LOG_TYPE_ADMIN_OP -> adminOpSummary(action);
            case AnalyticsRepository.LOG_TYPE_TALENT_AUDIT -> talentAuditSummary(action, row.reason());
            default -> action.isEmpty() ? null : action;
        };
    }

    /**
     * ADMIN_OP 按 action 映射中文摘要（M8_CONTRACTS §4.1）；其它 action 原样返回。
     */
    private static String adminOpSummary(String action) {
        return switch (action) {
            case "ADMIN_CREATED" -> "管理员账号：创建";
            case "ADMIN_STATUS" -> "管理员账号：状态变更";
            case "ADMIN_ROLE_CHANGED" -> "管理员账号：修改角色";
            case "ADMIN_PASSWORD_RESET" -> "管理员账号：重置密码";
            case "ROLE_CREATED" -> "角色权限：新建角色";
            case "ROLE_UPDATED" -> "角色权限：修改角色";
            case "ROLE_DELETED" -> "角色权限：删除角色";
            case "DICT_CREATED" -> "数据字典：新增";
            case "DICT_UPDATED" -> "数据字典：修改";
            case "DICT_DELETED" -> "数据字典：删除";
            case "ANNOUNCEMENT_CREATED" -> "公告管理：新建";
            case "ANNOUNCEMENT_UPDATED" -> "公告管理：修改";
            case "ANNOUNCEMENT_DELETED" -> "公告管理：删除";
            case "RISK_CONFIG_UPDATED" -> "风控规则：更新配置";
            case "SENSITIVE_WORD_CREATED" -> "敏感词库：新增";
            case "SENSITIVE_WORD_UPDATED" -> "敏感词库：修改";
            case "SENSITIVE_WORD_DELETED" -> "敏感词库：删除";
            case "SENSITIVE_WORDS_BATCH" -> "敏感词库：批量新增";
            default -> action.isEmpty() ? null : action;
        };
    }

    /**
     * TALENT_AUDIT 按 action 映射中文摘要；未知 action 回退原值（action 空白时回退 summary 文本，仍无则 null）。
     */
    private static String talentAuditSummary(String action, String tableSummary) {
        String mapped = switch (action) {
            case "ROLE_ASSIGNED" -> "成员角色：分配角色";
            case "ROLE_UPDATED", "ROLE_CHANGED" -> "成员角色：更新角色";
            case "ROLE_REMOVED", "ROLE_DELETED" -> "成员角色：移除角色";
            case "KB_PACKAGE_CREATED" -> "知识库：新建知识包";
            case "KB_PACKAGE_UPDATED" -> "知识库：修改知识包";
            case "KB_PUBLISHED" -> "知识库：发布知识包";
            case "KB_ITEM_CREATED" -> "知识库：新增条目";
            case "KB_ITEM_UPDATED" -> "知识库：修改条目";
            case "KB_ITEM_DELETED" -> "知识库：删除条目";
            case "KB_SEARCH_PREVIEWED", "KB_PREVIEWED" -> "知识库：试检索";
            case "RULE_CONFIG_CREATED", "RULE_DRAFT_CREATED" -> "规则配置：新建草稿";
            case "RULE_PUBLISHED" -> "规则配置：发布规则";
            case "RULE_TRIAL_RUN" -> "规则配置：试跑规则";
            case "INV_CREATED", "INV_BATCH_CREATED" -> "人才盘点：创建批次";
            case "INV_IMPORTED" -> "人才盘点：导入数据";
            case "INV_RULE_RUN" -> "人才盘点：执行规则";
            case "INV_ISSUE_ACKED" -> "人才盘点：确认异常";
            case "INV_CALIBRATION_SAVED" -> "人才盘点：保存校准";
            case "INV_SUBMITTED" -> "人才盘点：提交审批";
            case "INV_APPROVED" -> "人才盘点：审批通过";
            case "INV_REJECTED" -> "人才盘点：审批驳回";
            case "INV_EXPORTED" -> "人才盘点：导出数据";
            case "OFFICIAL_EVAL_CREATED" -> "正式评价：生成评价";
            case "COACH_SESSION_STARTED" -> "对练：开始会话";
            case "COACH_SESSION_FINISHED" -> "对练：结束会话";
            case "COACH_REPORT_GENERATED" -> "对练报告：生成报告";
            case "COACH_REPORT_REVIEWED" -> "对练报告：人工复核";
            case "DEV_PLAN_GENERATED" -> "发展计划：生成计划";
            case "DEV_PLAN_EDITED" -> "发展计划：编辑草稿";
            case "DEV_PLAN_CONFIRMED" -> "发展计划：确认定稿";
            case "DEV_PLAN_EXPORTED" -> "发展计划：导出计划";
            case "DEV_COMMUNICATION_ADDED", "DEV_PLAN_COMMUNICATED" -> "发展计划：记录沟通";
            case "WISH_SUBMITTED" -> "发展意愿：提交意愿";
            case "WISH_WITHDRAWN" -> "发展意愿：撤回意愿";
            case "TALENT_OWNER_INITIALIZED" -> "人才域：初始化负责人";
            default -> null;
        };
        if (mapped != null) {
            return mapped;
        }
        return action.isEmpty() ? blankToNull(tableSummary) : action;
    }

    /**
     * 关键信息拼接（分号分隔，空项跳过，无内容返回 null）：
     * 企业认证审核取 reason；职位审核取 risk_level / reason；举报处置取 jobId / jobTitle / reason / note；
     * 用户状态 / 用户警告 / 管理操作直接取 row.reason()（admin_operations.detail / admin_audit_events.detail）；
     * 人才管理操作直接取 row.reason()（talent_audit_events.summary 脱敏摘要）。
     */
    static String detailOf(AuditLogRow row) {
        String logType = row.logType() == null ? "" : row.logType();
        return switch (logType) {
            case AnalyticsRepository.LOG_TYPE_COMPANY_AUDIT -> joinParts(
                    labelled("reason", row.reason()));
            case AnalyticsRepository.LOG_TYPE_JOB_REVIEW -> joinParts(
                    labelled("risk_level", row.riskLevel()),
                    labelled("reason", row.reason()));
            case AnalyticsRepository.LOG_TYPE_REPORT_HANDLE -> joinParts(
                    labelled("jobId", row.jobId() == null ? null : String.valueOf(row.jobId())),
                    labelled("jobTitle", row.jobTitle()),
                    labelled("reason", row.reason()),
                    labelled("note", row.note()));
            case AnalyticsRepository.LOG_TYPE_USER_STATUS -> blankToNull(row.reason());
            case AnalyticsRepository.LOG_TYPE_USER_WARN -> blankToNull(row.reason());
            case AnalyticsRepository.LOG_TYPE_ADMIN_OP -> blankToNull(row.reason());
            case AnalyticsRepository.LOG_TYPE_TALENT_AUDIT -> blankToNull(row.reason());
            default -> blankToNull(row.reason());
        };
    }

    private static String labelled(String name, String value) {
        String text = blankToNull(value);
        return text == null ? null : name + ": " + text;
    }

    private static String joinParts(String... parts) {
        List<String> nonNull = new ArrayList<>(parts.length);
        for (String part : parts) {
            if (part != null && !part.isEmpty()) {
                nonNull.add(part);
            }
        }
        return nonNull.isEmpty() ? null : String.join("; ", nonNull);
    }

    private static String blankToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }
}
