package com.zhipinyuntu.user.service;

import com.zhipinyuntu.common.error.BizException;
import com.zhipinyuntu.common.error.CommonErrorCode;
import com.zhipinyuntu.common.mq.EventPublisher;
import com.zhipinyuntu.common.result.PageResult;
import com.zhipinyuntu.user.domain.User;
import com.zhipinyuntu.user.domain.UserRole;
import com.zhipinyuntu.user.domain.UserStatus;
import com.zhipinyuntu.user.dto.AdminUserItem;
import com.zhipinyuntu.user.error.UserErrorCode;
import com.zhipinyuntu.user.repository.AdminOperationRepository;
import com.zhipinyuntu.user.repository.UserRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.List;

/**
 * 管理端用户管理业务（ADM-USR-01，M3_CONTRACTS §4）：
 * 用户分页列表（role / status 精确过滤、keyword 对 phone / nickname 模糊）、启用 / 禁用用户、平台警告（M8）。
 *
 * <p>M4_CONTRACTS §3.1：成功变更用户状态时同时插入一条 {@code user_svc.admin_operations} 操作留痕
 * （同状态幂等不写）。</p>
 *
 * <p>M8：警告写入 {@code admin_operations(action='USER_WARNED', detail=reason)} 并经 Kafka 发送
 * {@code PLATFORM_WARNING} 站内信（发送失败只记日志不影响主流程）。</p>
 *
 * @author zhipinyuntu
 */
@Service
public class AdminUserService {

    private static final Logger log = LoggerFactory.getLogger(AdminUserService.class);

    private static final int DEFAULT_PAGE_SIZE = 10;
    private static final int WARN_REASON_MAX = 200;
    /** 平台违规警告站内信类型。 */
    public static final String NOTIFY_TYPE_PLATFORM_WARNING = "PLATFORM_WARNING";
    /** 平台违规警告站内信标题。 */
    public static final String NOTIFY_TITLE_PLATFORM_WARNING = "平台违规警告";

    private final UserRepository userRepository;
    private final AdminOperationRepository adminOperationRepository;
    private final EventPublisher eventPublisher;

    public AdminUserService(UserRepository userRepository, AdminOperationRepository adminOperationRepository,
                            EventPublisher eventPublisher) {
        this.userRepository = userRepository;
        this.adminOperationRepository = adminOperationRepository;
        this.eventPublisher = eventPublisher;
    }

    /**
     * 用户分页列表（created_at DESC，同时间按 id DESC）：
     * <ul>
     *   <li>role：空=全部；仅接受 SEEKER / HR / ADMIN（非法 10002）；</li>
     *   <li>status：空=全部；仅接受 ACTIVE / DISABLED（非法 10002）；</li>
     *   <li>keyword：去首尾空白后对 phone / nickname 做 ILIKE {@code %kw%}（空=不过滤）；</li>
     *   <li>page 默认 1，pageSize 默认 10 最大 100。</li>
     * </ul>
     */
    @Transactional(readOnly = true)
    public PageResult<AdminUserItem> listUsers(String roleParam, String statusParam, String keyword,
                                               int pageParam, int pageSizeParam) {
        String role = normalizeRole(roleParam);
        String status = normalizeStatus(statusParam);
        String keywordPattern = toLikePattern(keyword);
        int page = PageResult.clampPage(pageParam);
        int pageSize = PageResult.clampPageSize(pageSizeParam, DEFAULT_PAGE_SIZE);

        long total = userRepository.countByFilter(role, status, keywordPattern);
        List<AdminUserItem> items = total == 0
                ? List.of()
                : userRepository.findByFilter(role, status, keywordPattern, pageSize, (long) (page - 1) * pageSize)
                        .stream()
                        .map(AdminUserItem::from)
                        .toList();
        return PageResult.of(total, page, pageSize, items);
    }

    /**
     * 启用 / 禁用用户（幂等：同状态再设也成功返回）：
     * 用户不存在 21001；目标 role=ADMIN（含管理员自己）→ 20003；status 非法 → 10002。
     *
     * <p>成功变更状态时在同一事务内插入管理端操作留痕（M4_CONTRACTS §3.1）：
     * action = {@code USER_ENABLED} / {@code USER_DISABLED}，detail 形如 {@code status: ACTIVE → DISABLED}。</p>
     *
     * @param adminId      当前操作管理员 uid（来自登录态）
     * @param targetUserId 目标用户 id
     * @param statusParam  目标状态 ACTIVE / DISABLED
     */
    @Transactional
    public AdminUserItem updateStatus(long adminId, long targetUserId, String statusParam) {
        String status = requireStatus(statusParam);
        User target = userRepository.findById(targetUserId)
                .orElseThrow(() -> new BizException(UserErrorCode.USER_NOT_FOUND));
        if (UserRole.ADMIN.name().equals(target.role())) {
            throw new BizException(CommonErrorCode.FORBIDDEN, "不可操作管理员账号");
        }
        if (status.equals(target.status())) {
            return AdminUserItem.from(target);
        }
        userRepository.updateStatus(targetUserId, status);
        String action = UserStatus.ACTIVE.name().equals(status)
                ? AdminOperationRepository.ACTION_USER_ENABLED
                : AdminOperationRepository.ACTION_USER_DISABLED;
        adminOperationRepository.insert(adminId, targetUserId, action,
                "status: " + target.status() + " → " + status);
        User updated = userRepository.findById(targetUserId)
                .orElseThrow(() -> new BizException(UserErrorCode.USER_NOT_FOUND));
        return AdminUserItem.from(updated);
    }

    /**
     * 平台警告用户（M8）：reason 去空白 1-200（否则 10002）；目标不存在 21001；目标 role=ADMIN → 20003
     * 「不可操作管理员账号」；写入 {@code admin_operations(admin_id, target_user_id, action='USER_WARNED',
     * detail=reason)}，并经 Kafka 向目标用户发送 {@code PLATFORM_WARNING} 站内信（发送失败只记 warn 不影响主流程）。
     *
     * @param adminId      当前操作管理员 uid
     * @param targetUserId 目标用户 id
     * @param reasonParam  警告原因
     */
    @Transactional
    public void warnUser(long adminId, long targetUserId, String reasonParam) {
        String reason = requireWarnReason(reasonParam);
        User target = userRepository.findById(targetUserId)
                .orElseThrow(() -> new BizException(UserErrorCode.USER_NOT_FOUND));
        if (UserRole.ADMIN.name().equals(target.role())) {
            throw new BizException(CommonErrorCode.FORBIDDEN, "不可操作管理员账号");
        }
        adminOperationRepository.insert(adminId, targetUserId, AdminOperationRepository.ACTION_USER_WARNED, reason);
        notifyPlatformWarningAfterCommit(targetUserId, reason);
    }

    /**
     * 平台警告站内信：有事务上下文时注册 afterCommit（避免事务回滚后仍发出通知，也避免在事务内做 Kafka 外部调用），
     * 无事务上下文时立即执行；发送失败只记 warn 日志不影响主流程。
     */
    private void notifyPlatformWarningAfterCommit(long targetUserId, String reason) {
        Runnable send = () -> {
            try {
                eventPublisher.notifyUser(targetUserId, NOTIFY_TYPE_PLATFORM_WARNING, NOTIFY_TITLE_PLATFORM_WARNING,
                        "您的账号因违规收到平台警告：" + reason + "。请遵守平台规则，多次违规将面临账号禁用等处置。");
            } catch (RuntimeException ex) {
                log.warn("平台警告通知发送失败: targetUserId={}", targetUserId, ex);
            }
        };
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    send.run();
                }
            });
        } else {
            send.run();
        }
    }

    /**
     * 角色过滤参数归一：null / 空白视为不过滤；非空必须精确为 SEEKER / HR / ADMIN，否则 10002。
     */
    private static String normalizeRole(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        String trimmed = value.trim();
        for (UserRole role : UserRole.values()) {
            if (role.name().equals(trimmed)) {
                return trimmed;
            }
        }
        throw new BizException(CommonErrorCode.PARAM_INVALID, "角色参数仅支持 SEEKER / HR / ADMIN");
    }

    /**
     * 状态过滤参数归一：null / 空白视为不过滤；非空必须精确为 ACTIVE / DISABLED，否则 10002。
     */
    private static String normalizeStatus(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        String trimmed = value.trim();
        for (UserStatus status : UserStatus.values()) {
            if (status.name().equals(trimmed)) {
                return trimmed;
            }
        }
        throw new BizException(CommonErrorCode.PARAM_INVALID, "状态参数仅支持 ACTIVE / DISABLED");
    }

    /**
     * 状态变更参数：必填且仅支持 ACTIVE / DISABLED，否则 10002。
     */
    private static String requireStatus(String value) {
        if (value == null || value.isBlank()) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "状态不能为空");
        }
        String trimmed = value.trim();
        if (!UserStatus.ACTIVE.name().equals(trimmed) && !UserStatus.DISABLED.name().equals(trimmed)) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "状态仅支持 ACTIVE 或 DISABLED");
        }
        return trimmed;
    }

    /**
     * 警告原因：去空白 1-200，否则 10002。
     */
    private static String requireWarnReason(String value) {
        String reason = value == null ? "" : value.trim();
        if (reason.isEmpty() || reason.length() > WARN_REASON_MAX) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "警告原因长度需为 1-200 个字符");
        }
        return reason;
    }

    /**
     * 关键词转 ILIKE 模式：去空白后为空返回 null（不过滤）；转义 {@code \ % _} 后包裹 {@code %...%}。
     */
    static String toLikePattern(String keyword) {
        if (keyword == null || keyword.trim().isEmpty()) {
            return null;
        }
        String escaped = keyword.trim()
                .replace("\\", "\\\\")
                .replace("%", "\\%")
                .replace("_", "\\_");
        return "%" + escaped + "%";
    }
}
