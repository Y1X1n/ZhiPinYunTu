package com.zhipinyuntu.company.service;

import com.zhipinyuntu.common.error.BizException;
import com.zhipinyuntu.common.error.CommonErrorCode;
import com.zhipinyuntu.common.mq.EventPublisher;
import com.zhipinyuntu.common.result.PageResult;
import com.zhipinyuntu.common.storage.S3StorageClient;
import com.zhipinyuntu.company.domain.AuditAction;
import com.zhipinyuntu.company.domain.CertStatus;
import com.zhipinyuntu.company.domain.Company;
import com.zhipinyuntu.company.domain.QualFile;
import com.zhipinyuntu.company.dto.AuditDetailResponse;
import com.zhipinyuntu.company.dto.AuditListItem;
import com.zhipinyuntu.company.dto.AuditRecordResponse;
import com.zhipinyuntu.company.dto.CompanyResponse;
import com.zhipinyuntu.company.dto.QualFileUrl;
import com.zhipinyuntu.company.error.CompanyErrorCode;
import com.zhipinyuntu.company.repository.CompanyAuditRepository;
import com.zhipinyuntu.company.repository.CompanyRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.List;
import java.util.Locale;

/**
 * 管理端企业认证审核业务（ADM-AUD-01 ~ ADM-AUD-04，M1_CONTRACTS §2）。
 *
 * <p>审核操作仅允许 REVIEWING 状态（否则 30005）；通过 / 驳回均追加审核记录，
 * 并在事务提交后经 Kafka 通知企业 HR（type={@code COMPANY_AUDIT}）。</p>
 *
 * @author zhipinyuntu
 */
@Service
public class CompanyAuditService {

    /** 通知类型（M1_CONTRACTS §2）。 */
    public static final String NOTIFY_TYPE_COMPANY_AUDIT = "COMPANY_AUDIT";
    /** 审核详情资质文件预签名 URL 有效期（秒）。 */
    public static final int QUAL_FILE_URL_EXPIRY_SECONDS = 600;

    private final CompanyRepository companyRepository;
    private final CompanyAuditRepository auditRepository;
    private final S3StorageClient s3StorageClient;
    private final EventPublisher eventPublisher;

    public CompanyAuditService(CompanyRepository companyRepository,
                               CompanyAuditRepository auditRepository,
                               S3StorageClient s3StorageClient,
                               EventPublisher eventPublisher) {
        this.companyRepository = companyRepository;
        this.auditRepository = auditRepository;
        this.s3StorageClient = s3StorageClient;
        this.eventPublisher = eventPublisher;
    }

    /**
     * 审核队列分页（ADM-AUD-01）：默认 status=REVIEWING、page=1、pageSize=10；keyword 按 name 模糊。
     */
    @Transactional(readOnly = true)
    public PageResult<AuditListItem> listAudits(String statusParam, int pageParam, int pageSizeParam, String keyword) {
        CertStatus status = parseStatus(statusParam);
        int page = PageResult.clampPage(pageParam);
        int pageSize = PageResult.clampPageSize(pageSizeParam, 10);
        String pattern = toLikePattern(keyword);
        long total = companyRepository.countAudits(status.name(), pattern);
        List<AuditListItem> items = total == 0
                ? List.of()
                : companyRepository.listAudits(status.name(), pattern, pageSize, (long) (page - 1) * pageSize);
        return PageResult.of(total, page, pageSize, items);
    }

    /**
     * 审核详情（ADM-AUD-02）：企业资料 + 资质文件预签名 URL（600s）+ 审核记录。
     */
    @Transactional(readOnly = true)
    public AuditDetailResponse getAuditDetail(long companyId) {
        Company company = requireCompany(companyId);
        List<QualFile> qualFiles = company.qualFiles() == null ? List.of() : company.qualFiles();
        List<QualFileUrl> qualFileUrls = qualFiles.stream()
                .filter(qf -> qf != null && qf.fileKey() != null && !qf.fileKey().isBlank())
                .map(qf -> new QualFileUrl(qf.fileKey(), qf.fileName(),
                        s3StorageClient.presignedGetUrl(qf.fileKey(), QUAL_FILE_URL_EXPIRY_SECONDS)))
                .toList();
        List<AuditRecordResponse> audits = auditRepository.findByCompanyId(companyId).stream()
                .map(AuditRecordResponse::from)
                .toList();
        return new AuditDetailResponse(CompanyResponse.from(company), qualFileUrls, audits);
    }

    /**
     * 审核通过（ADM-AUD-03）：仅 REVIEWING → APPROVED，写 audit(APPROVE)，通知 owner。
     */
    @Transactional
    public CompanyResponse approve(long companyId, long adminUid) {
        Company company = companyRepository.findByIdForUpdate(companyId)
                .orElseThrow(() -> new BizException(CompanyErrorCode.COMPANY_NOT_FOUND));
        if (company.certStatus() != CertStatus.REVIEWING) {
            throw new BizException(CompanyErrorCode.COMPANY_AUDIT_STATE_INVALID);
        }
        companyRepository.markApproved(companyId, adminUid);
        auditRepository.insert(companyId, AuditAction.APPROVE.name(), null, adminUid);
        Company updated = requireCompany(companyId);
        notifyAfterCommit(updated.ownerUserId(), "企业认证通过",
                updated.name() + " 的企业认证已通过审核");
        return CompanyResponse.from(updated);
    }

    /**
     * 审核驳回（ADM-AUD-03）：reason 必填；仅 REVIEWING → REJECTED，写 audit(REJECT, reason)，通知 owner。
     */
    @Transactional
    public CompanyResponse reject(long companyId, long adminUid, String reason) {
        String trimmedReason = reason == null ? "" : reason.trim();
        if (trimmedReason.isEmpty()) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "驳回原因不能为空");
        }
        Company company = companyRepository.findByIdForUpdate(companyId)
                .orElseThrow(() -> new BizException(CompanyErrorCode.COMPANY_NOT_FOUND));
        if (company.certStatus() != CertStatus.REVIEWING) {
            throw new BizException(CompanyErrorCode.COMPANY_AUDIT_STATE_INVALID);
        }
        companyRepository.markRejected(companyId, adminUid, trimmedReason);
        auditRepository.insert(companyId, AuditAction.REJECT.name(), trimmedReason, adminUid);
        Company updated = requireCompany(companyId);
        notifyAfterCommit(updated.ownerUserId(), "企业认证被驳回", "驳回原因：" + trimmedReason);
        return CompanyResponse.from(updated);
    }

    /**
     * 事务提交后发送站内信通知（避免事务回滚仍发出通知）；无事务上下文时立即发送。
     */
    private void notifyAfterCommit(long ownerUserId, String title, String content) {
        Runnable send = () -> eventPublisher.notifyUser(ownerUserId, NOTIFY_TYPE_COMPANY_AUDIT, title, content);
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

    private Company requireCompany(long companyId) {
        return companyRepository.findById(companyId)
                .orElseThrow(() -> new BizException(CompanyErrorCode.COMPANY_NOT_FOUND));
    }

    static CertStatus parseStatus(String statusParam) {
        if (statusParam == null || statusParam.isBlank()) {
            return CertStatus.REVIEWING;
        }
        try {
            return CertStatus.valueOf(statusParam.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "认证状态参数不合法");
        }
    }

    /**
     * keyword 转 ILIKE 模糊模式（转义 % _ \，空关键字返回 null 表示不过滤）。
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
