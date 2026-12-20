package com.zhipinyuntu.company.service;

import com.zhipinyuntu.common.error.BizException;
import com.zhipinyuntu.common.mq.EventPublisher;
import com.zhipinyuntu.company.domain.Company;
import com.zhipinyuntu.company.dto.CompanyResponse;
import com.zhipinyuntu.company.error.CompanyErrorCode;
import com.zhipinyuntu.company.repository.CompanyRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * 管理端企业冻结 / 解冻业务（ADM-USR-04，M6_CONTRACTS §3）。
 *
 * <ul>
 *   <li>{@code freeze}：企业不存在 30003；置 {@code frozen=true, frozen_at=now, frozen_reason=reason}
 *       （幂等可重复）；事务提交后通知 owner（type={@code COMPANY_FROZEN}，title「企业账号已被冻结」，
 *       content「冻结原因：&lt;reason 或 平台风控&gt;」）；返回公司对象。</li>
 *   <li>{@code unfreeze}：企业不存在 30003；置 {@code frozen=false} 并清空 {@code frozen_at / frozen_reason}
 *       （幂等可重复）；通知 owner（type={@code COMPANY_UNFROZEN}，title「企业账号已解冻」，
 *       content「您的企业账号已恢复正常」）；返回公司对象。</li>
 * </ul>
 *
 * <p>冻结效果：公开主页 {@code GET /api/company/companies/{id}} 不可见（30003）；{@code /mine} 返回
 * {@code frozen=true}；job-service 提交职位时企业已冻结 → 30013。</p>
 *
 * @author zhipinyuntu
 */
@Service
public class CompanyFreezeService {

    /** 冻结通知类型（M6_CONTRACTS §3）。 */
    public static final String NOTIFY_TYPE_COMPANY_FROZEN = "COMPANY_FROZEN";
    /** 解冻通知类型（M6_CONTRACTS §3）。 */
    public static final String NOTIFY_TYPE_COMPANY_UNFROZEN = "COMPANY_UNFROZEN";
    /** 未填写冻结原因时通知内容使用的默认原因。 */
    public static final String DEFAULT_FREEZE_REASON = "平台风控";

    private final CompanyRepository companyRepository;
    private final EventPublisher eventPublisher;

    public CompanyFreezeService(CompanyRepository companyRepository, EventPublisher eventPublisher) {
        this.companyRepository = companyRepository;
        this.eventPublisher = eventPublisher;
    }

    /**
     * 冻结企业（幂等）：不存在 → 30003；置 frozen=true / frozen_at=now / frozen_reason=reason；
     * 通知 owner（COMPANY_FROZEN）；返回最新公司对象。
     */
    @Transactional
    public CompanyResponse freeze(long companyId, String reason) {
        String trimmedReason = trimToNull(reason);
        companyRepository.findByIdForUpdate(companyId)
                .orElseThrow(() -> new BizException(CompanyErrorCode.COMPANY_NOT_FOUND));
        companyRepository.markFrozen(companyId, trimmedReason);
        Company updated = requireCompany(companyId);
        notifyAfterCommit(updated.ownerUserId(), NOTIFY_TYPE_COMPANY_FROZEN, "企业账号已被冻结",
                "冻结原因：" + (trimmedReason != null ? trimmedReason : DEFAULT_FREEZE_REASON));
        return CompanyResponse.from(updated);
    }

    /**
     * 解冻企业（幂等）：不存在 → 30003；置 frozen=false 并清空 frozen_at / frozen_reason；
     * 通知 owner（COMPANY_UNFROZEN）；返回最新公司对象。
     */
    @Transactional
    public CompanyResponse unfreeze(long companyId) {
        companyRepository.findByIdForUpdate(companyId)
                .orElseThrow(() -> new BizException(CompanyErrorCode.COMPANY_NOT_FOUND));
        companyRepository.markUnfrozen(companyId);
        Company updated = requireCompany(companyId);
        notifyAfterCommit(updated.ownerUserId(), NOTIFY_TYPE_COMPANY_UNFROZEN, "企业账号已解冻",
                "您的企业账号已恢复正常");
        return CompanyResponse.from(updated);
    }

    private Company requireCompany(long companyId) {
        return companyRepository.findById(companyId)
                .orElseThrow(() -> new BizException(CompanyErrorCode.COMPANY_NOT_FOUND));
    }

    /**
     * 事务提交后发送站内信通知（避免事务回滚仍发出通知）；无事务上下文时立即发送。
     */
    private void notifyAfterCommit(long ownerUserId, String type, String title, String content) {
        Runnable send = () -> eventPublisher.notifyUser(ownerUserId, type, title, content);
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

    private static String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }
}
