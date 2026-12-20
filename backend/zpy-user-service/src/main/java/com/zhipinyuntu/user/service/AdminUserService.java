package com.zhipinyuntu.user.service;

import com.zhipinyuntu.common.error.BizException;
import com.zhipinyuntu.common.error.CommonErrorCode;
import com.zhipinyuntu.common.result.PageResult;
import com.zhipinyuntu.user.domain.User;
import com.zhipinyuntu.user.domain.UserRole;
import com.zhipinyuntu.user.domain.UserStatus;
import com.zhipinyuntu.user.dto.AdminUserItem;
import com.zhipinyuntu.user.error.UserErrorCode;
import com.zhipinyuntu.user.repository.AdminOperationRepository;
import com.zhipinyuntu.user.repository.UserRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

/**
 * 管理端用户管理业务（ADM-USR-01，M3_CONTRACTS §4）：
 * 用户分页列表（role / status 精确过滤、keyword 对 phone / nickname 模糊）、启用 / 禁用用户。
 *
 * <p>M4_CONTRACTS §3.1：成功变更用户状态时同时插入一条 {@code user_svc.admin_operations} 操作留痕
 * （同状态幂等不写）。</p>
 *
 * @author zhipinyuntu
 */
@Service
public class AdminUserService {

    private static final int DEFAULT_PAGE_SIZE = 10;

    private final UserRepository userRepository;
    private final AdminOperationRepository adminOperationRepository;

    public AdminUserService(UserRepository userRepository, AdminOperationRepository adminOperationRepository) {
        this.userRepository = userRepository;
        this.adminOperationRepository = adminOperationRepository;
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
