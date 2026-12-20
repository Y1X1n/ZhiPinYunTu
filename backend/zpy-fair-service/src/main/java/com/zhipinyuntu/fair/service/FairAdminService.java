package com.zhipinyuntu.fair.service;

import com.zhipinyuntu.common.error.BizException;
import com.zhipinyuntu.common.error.CommonErrorCode;
import com.zhipinyuntu.common.mq.EventPublisher;
import com.zhipinyuntu.common.result.PageResult;
import com.zhipinyuntu.fair.domain.FairParticipation;
import com.zhipinyuntu.fair.domain.FairStatus;
import com.zhipinyuntu.fair.domain.FairType;
import com.zhipinyuntu.fair.domain.JobFair;
import com.zhipinyuntu.fair.domain.ParticipationStatus;
import com.zhipinyuntu.fair.dto.AdminParticipationItem;
import com.zhipinyuntu.fair.dto.CreateFairRequest;
import com.zhipinyuntu.fair.dto.FairAdminResponse;
import com.zhipinyuntu.fair.dto.UpdateFairRequest;
import com.zhipinyuntu.fair.error.FairErrorCode;
import com.zhipinyuntu.fair.repository.FairCompanyRepository;
import com.zhipinyuntu.fair.repository.FairRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Locale;

/**
 * 管理端招聘会管理 + 参展报名审核业务（M3_CONTRACTS §1）。
 *
 * <p>招聘会状态机：DRAFT →(publish)→ PUBLISHED →(offline)→ OFFLINE；仅 DRAFT / PUBLISHED 可编辑，
 * OFFLINE 不可改（42002）。报名审核仅 PENDING 可操作（否则 42005），通过 / 驳回均在事务提交后
 * 经 Kafka 通知报名 HR（type={@code FAIR_AUDIT}）。</p>
 *
 * <p>列表状态过滤约定（M3-FAIR 任务口径）：{@code GET /api/fair/admin/fairs} 与
 * {@code GET /api/fair/admin/participations} 的 {@code status} 为空 / 缺省时返回<b>全部</b>记录
 * （前端「全部」即不传）；传具体状态值时精确过滤。</p>
 *
 * @author zhipinyuntu
 */
@Service
public class FairAdminService {

    /** 参展报名审核通知类型（M3_CONTRACTS §1）。 */
    public static final String NOTIFY_TYPE_FAIR_AUDIT = "FAIR_AUDIT";

    private final FairRepository fairRepository;
    private final FairCompanyRepository companyRepository;
    private final EventPublisher eventPublisher;

    public FairAdminService(FairRepository fairRepository,
                            FairCompanyRepository companyRepository,
                            EventPublisher eventPublisher) {
        this.fairRepository = fairRepository;
        this.companyRepository = companyRepository;
        this.eventPublisher = eventPublisher;
    }

    /**
     * 管理端招聘会分页列表（GET /api/fair/admin/fairs）：status 为空返回全部，否则按状态精确过滤；
     * 含 companyCount（APPROVED 参展企业数）与 pendingCount（待审核报名数）。
     */
    @Transactional(readOnly = true)
    public PageResult<FairAdminResponse> listFairs(String statusParam, int pageParam, int pageSizeParam) {
        FairStatus status = parseStatusOrNull(statusParam);
        int page = PageResult.clampPage(pageParam);
        int pageSize = PageResult.clampPageSize(pageSizeParam, 10);
        String statusName = status == null ? null : status.name();
        long total = fairRepository.countAdmin(statusName);
        List<FairAdminResponse> items = total == 0
                ? List.of()
                : fairRepository.listAdmin(statusName, pageSize, (long) (page - 1) * pageSize);
        return PageResult.of(total, page, pageSize, items);
    }

    /**
     * 新建招聘会（POST /api/fair/admin/fairs）：校验类型合法、endAt 晚于 startAt（否则 10002）；建 DRAFT。
     */
    @Transactional
    public FairAdminResponse createFair(long adminUid, CreateFairRequest request) {
        FairType type = parseType(request.type());
        validateTimeRange(request.startAt(), request.endAt());
        long id = fairRepository.insert(
                request.title().trim(),
                type.name(),
                request.startAt(),
                request.endAt(),
                trimToNull(request.location()),
                trimToNull(request.onlineUrl()),
                trimToNull(request.description()),
                trimToNull(request.coverUrl()),
                FairStatus.DRAFT.name(),
                adminUid);
        return toAdminResponse(requireFair(id));
    }

    /**
     * 更新招聘会（PUT /api/fair/admin/fairs/{id}）：不存在 42001；仅 DRAFT / PUBLISHED 可改（OFFLINE → 42002）；
     * 校验类型与时间范围（10002）；整体覆盖字段。
     */
    @Transactional
    public FairAdminResponse updateFair(long fairId, UpdateFairRequest request) {
        JobFair fair = fairRepository.findByIdForUpdate(fairId)
                .orElseThrow(() -> new BizException(FairErrorCode.FAIR_NOT_FOUND));
        if (fair.status() == FairStatus.OFFLINE) {
            throw new BizException(FairErrorCode.FAIR_STATE_INVALID);
        }
        FairType type = parseType(request.type());
        validateTimeRange(request.startAt(), request.endAt());
        int updated = fairRepository.update(
                fairId,
                request.title().trim(),
                type.name(),
                request.startAt(),
                request.endAt(),
                trimToNull(request.location()),
                trimToNull(request.onlineUrl()),
                trimToNull(request.description()),
                trimToNull(request.coverUrl()));
        if (updated == 0) {
            throw new BizException(FairErrorCode.FAIR_NOT_FOUND);
        }
        return toAdminResponse(requireFair(fairId));
    }

    /**
     * 发布招聘会（POST /api/fair/admin/fairs/{id}/publish）：仅 DRAFT → PUBLISHED（否则 42002）。
     */
    @Transactional
    public FairAdminResponse publish(long fairId) {
        JobFair fair = fairRepository.findByIdForUpdate(fairId)
                .orElseThrow(() -> new BizException(FairErrorCode.FAIR_NOT_FOUND));
        if (fair.status() != FairStatus.DRAFT) {
            throw new BizException(FairErrorCode.FAIR_STATE_INVALID);
        }
        if (fairRepository.updateStatus(fairId, FairStatus.DRAFT.name(), FairStatus.PUBLISHED.name()) == 0) {
            throw new BizException(FairErrorCode.FAIR_STATE_INVALID);
        }
        return toAdminResponse(requireFair(fairId));
    }

    /**
     * 下线招聘会（POST /api/fair/admin/fairs/{id}/offline）：仅 PUBLISHED → OFFLINE（否则 42002）。
     */
    @Transactional
    public FairAdminResponse offline(long fairId) {
        JobFair fair = fairRepository.findByIdForUpdate(fairId)
                .orElseThrow(() -> new BizException(FairErrorCode.FAIR_NOT_FOUND));
        if (fair.status() != FairStatus.PUBLISHED) {
            throw new BizException(FairErrorCode.FAIR_STATE_INVALID);
        }
        if (fairRepository.updateStatus(fairId, FairStatus.PUBLISHED.name(), FairStatus.OFFLINE.name()) == 0) {
            throw new BizException(FairErrorCode.FAIR_STATE_INVALID);
        }
        return toAdminResponse(requireFair(fairId));
    }

    /**
     * 参展报名审核队列（GET /api/fair/admin/participations）：status 为空返回全部，否则按状态精确过滤；
     * 联查招聘会标题，按报名时间倒序。
     */
    @Transactional(readOnly = true)
    public PageResult<AdminParticipationItem> listParticipations(String statusParam, int pageParam,
                                                                 int pageSizeParam) {
        ParticipationStatus status = parseParticipationStatusOrNull(statusParam);
        int page = PageResult.clampPage(pageParam);
        int pageSize = PageResult.clampPageSize(pageSizeParam, 10);
        String statusName = status == null ? null : status.name();
        long total = companyRepository.countAdmin(statusName);
        List<AdminParticipationItem> items = total == 0
                ? List.of()
                : companyRepository.listAdmin(statusName, pageSize, (long) (page - 1) * pageSize);
        return PageResult.of(total, page, pageSize, items);
    }

    /**
     * 审核通过参展报名（POST /api/fair/admin/participations/{id}/approve）：仅 PENDING → APPROVED（否则 42005）；
     * reviewed_by=uid；事务提交后通知报名 HR（applied_by）：type=FAIR_AUDIT、title「参展报名通过」、
     * content「《&lt;fairTitle&gt;》参展报名已通过，可关联在招职位」。
     */
    @Transactional
    public AdminParticipationItem approveParticipation(long participationId, long adminUid) {
        FairParticipation participation = companyRepository.findByIdForUpdate(participationId)
                .orElseThrow(() -> new BizException(FairErrorCode.FAIR_PARTICIPATION_STATE_INVALID,
                        "参展报名记录不存在"));
        if (participation.status() != ParticipationStatus.PENDING) {
            throw new BizException(FairErrorCode.FAIR_PARTICIPATION_STATE_INVALID);
        }
        if (companyRepository.markApproved(participationId, adminUid) == 0) {
            throw new BizException(FairErrorCode.FAIR_PARTICIPATION_STATE_INVALID);
        }
        JobFair fair = requireFair(participation.fairId());
        if (participation.appliedBy() != null) {
            notifyAfterCommit(participation.appliedBy(), "参展报名通过",
                    "《" + fair.title() + "》参展报名已通过，可关联在招职位");
        }
        return new AdminParticipationItem(participation.id(), participation.fairId(), fair.title(),
                participation.companyId(), participation.companyName(), ParticipationStatus.APPROVED.name(),
                null, participation.createdAt());
    }

    /**
     * 驳回参展报名（POST /api/fair/admin/participations/{id}/reject）：reason 必填（空 → 10002）；
     * 仅 PENDING → REJECTED + reject_reason（否则 42005）；通知报名 HR：type=FAIR_AUDIT、
     * title「参展报名被驳回」、content「《&lt;fairTitle&gt;》参展报名被驳回：&lt;reason&gt;」。
     */
    @Transactional
    public AdminParticipationItem rejectParticipation(long participationId, long adminUid, String reason) {
        String trimmedReason = reason == null ? "" : reason.trim();
        if (trimmedReason.isEmpty()) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "驳回原因不能为空");
        }
        FairParticipation participation = companyRepository.findByIdForUpdate(participationId)
                .orElseThrow(() -> new BizException(FairErrorCode.FAIR_PARTICIPATION_STATE_INVALID,
                        "参展报名记录不存在"));
        if (participation.status() != ParticipationStatus.PENDING) {
            throw new BizException(FairErrorCode.FAIR_PARTICIPATION_STATE_INVALID);
        }
        if (companyRepository.markRejected(participationId, adminUid, trimmedReason) == 0) {
            throw new BizException(FairErrorCode.FAIR_PARTICIPATION_STATE_INVALID);
        }
        JobFair fair = requireFair(participation.fairId());
        if (participation.appliedBy() != null) {
            notifyAfterCommit(participation.appliedBy(), "参展报名被驳回",
                    "《" + fair.title() + "》参展报名被驳回：" + trimmedReason);
        }
        return new AdminParticipationItem(participation.id(), participation.fairId(), fair.title(),
                participation.companyId(), participation.companyName(), ParticipationStatus.REJECTED.name(),
                trimmedReason, participation.createdAt());
    }

    /**
     * 事务提交后发送站内信通知（避免事务回滚仍发出通知）；无事务上下文时立即发送。
     */
    private void notifyAfterCommit(long userId, String title, String content) {
        Runnable send = () -> eventPublisher.notifyUser(userId, NOTIFY_TYPE_FAIR_AUDIT, title, content);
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

    private JobFair requireFair(long fairId) {
        return fairRepository.findById(fairId)
                .orElseThrow(() -> new BizException(FairErrorCode.FAIR_NOT_FOUND));
    }

    private FairAdminResponse toAdminResponse(JobFair fair) {
        FairCompanyRepository.CompanyCounts counts = companyRepository.countsByFair(fair.id());
        return new FairAdminResponse(
                fair.id(), fair.title(), fair.type().name(), fair.startAt(), fair.endAt(),
                fair.location(), fair.onlineUrl(), fair.description(), fair.coverUrl(),
                fair.status().name(), counts.approved(), counts.pending(),
                fair.createdAt(), fair.updatedAt());
    }

    static FairType parseType(String typeParam) {
        if (typeParam == null || typeParam.isBlank()) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "招聘会类型不能为空");
        }
        try {
            return FairType.valueOf(typeParam.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "招聘会类型不合法（仅支持 CAMPUS / SOCIAL）");
        }
    }

    static FairStatus parseStatusOrNull(String statusParam) {
        if (statusParam == null || statusParam.isBlank()) {
            return null;
        }
        try {
            return FairStatus.valueOf(statusParam.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "招聘会状态参数不合法");
        }
    }

    static ParticipationStatus parseParticipationStatusOrNull(String statusParam) {
        if (statusParam == null || statusParam.isBlank()) {
            return null;
        }
        try {
            return ParticipationStatus.valueOf(statusParam.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "报名状态参数不合法");
        }
    }

    static void validateTimeRange(OffsetDateTime startAt, OffsetDateTime endAt) {
        if (startAt == null || endAt == null) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "开始时间与结束时间不能为空");
        }
        if (!endAt.isAfter(startAt)) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "结束时间必须晚于开始时间");
        }
    }

    static String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }
}
