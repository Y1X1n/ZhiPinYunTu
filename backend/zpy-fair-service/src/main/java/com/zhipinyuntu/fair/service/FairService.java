package com.zhipinyuntu.fair.service;

import com.zhipinyuntu.common.error.BizException;
import com.zhipinyuntu.common.error.CommonErrorCode;
import com.zhipinyuntu.common.result.PageResult;
import com.zhipinyuntu.fair.client.CompanyClient;
import com.zhipinyuntu.fair.client.JobClient;
import com.zhipinyuntu.fair.domain.FairJob;
import com.zhipinyuntu.fair.domain.FairParticipation;
import com.zhipinyuntu.fair.domain.FairStatus;
import com.zhipinyuntu.fair.domain.FairType;
import com.zhipinyuntu.fair.domain.JobFair;
import com.zhipinyuntu.fair.domain.ParticipationStatus;
import com.zhipinyuntu.fair.dto.CompanyBrief;
import com.zhipinyuntu.fair.dto.FairDetailResponse;
import com.zhipinyuntu.fair.dto.FairJobBrief;
import com.zhipinyuntu.fair.dto.FairListItem;
import com.zhipinyuntu.fair.dto.LinkJobResponse;
import com.zhipinyuntu.fair.dto.MyFairDetailResponse;
import com.zhipinyuntu.fair.dto.MyFairItem;
import com.zhipinyuntu.fair.dto.ParticipationResponse;
import com.zhipinyuntu.fair.error.FairErrorCode;
import com.zhipinyuntu.fair.repository.FairCompanyRepository;
import com.zhipinyuntu.fair.repository.FairJobRepository;
import com.zhipinyuntu.fair.repository.FairRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

/**
 * 招聘会公开接口 + HR 侧业务（M3_CONTRACTS §1）。
 *
 * <p>招聘会状态机：DRAFT →(publish)→ PUBLISHED →(offline)→ OFFLINE；公开接口仅暴露 PUBLISHED。
 * 报名状态机：PENDING →(approve)→ APPROVED / →(reject)→ REJECTED；仅 APPROVED 参展企业可关联
 * 本企业在招（PUBLISHED）职位到 PUBLISHED 状态的招聘会。职位信息通过 job-service 内部快照获取，
 * 列表 / 详情对快照调用失败降级跳过，不阻塞主流程。</p>
 *
 * @author zhipinyuntu
 */
@Service
public class FairService {

    private static final Logger log = LoggerFactory.getLogger(FairService.class);

    /** 职位快照中「招聘中」状态。 */
    static final String JOB_STATUS_PUBLISHED = "PUBLISHED";
    /** 企业认证「已通过」状态。 */
    static final String CERT_STATUS_APPROVED = "APPROVED";

    private final FairRepository fairRepository;
    private final FairCompanyRepository companyRepository;
    private final FairJobRepository fairJobRepository;
    private final CompanyClient companyClient;
    private final JobClient jobClient;

    public FairService(FairRepository fairRepository,
                       FairCompanyRepository companyRepository,
                       FairJobRepository fairJobRepository,
                       CompanyClient companyClient,
                       JobClient jobClient) {
        this.fairRepository = fairRepository;
        this.companyRepository = companyRepository;
        this.fairJobRepository = fairJobRepository;
        this.companyClient = companyClient;
        this.jobClient = jobClient;
    }

    /**
     * 公开招聘会分页列表（GET /api/fair/fairs）：仅 PUBLISHED，start_at DESC；type 可选（CAMPUS / SOCIAL）。
     */
    @Transactional(readOnly = true)
    public PageResult<FairListItem> listPublicFairs(String typeParam, int pageParam, int pageSizeParam) {
        FairType type = parseTypeOrNull(typeParam);
        int page = PageResult.clampPage(pageParam);
        int pageSize = PageResult.clampPageSize(pageSizeParam, 10);
        String typeName = type == null ? null : type.name();
        long total = fairRepository.countPublished(typeName);
        List<FairListItem> items = total == 0
                ? List.of()
                : fairRepository.listPublished(typeName, pageSize, (long) (page - 1) * pageSize);
        return PageResult.of(total, page, pageSize, items);
    }

    /**
     * 公开招聘会详情（GET /api/fair/fairs/{id}）：仅 PUBLISHED（否则 42001）；含 APPROVED 参展企业与
     * 已关联且 job-service 快照 status=PUBLISHED 的职位（快照调用失败跳过该职位，不阻塞详情返回）。
     */
    @Transactional(readOnly = true)
    public FairDetailResponse getPublicFairDetail(long fairId) {
        JobFair fair = fairRepository.findById(fairId)
                .filter(f -> f.status() == FairStatus.PUBLISHED)
                .orElseThrow(() -> new BizException(FairErrorCode.FAIR_NOT_FOUND));
        List<CompanyBrief> companies = companyRepository.listApprovedByFair(fairId);
        List<FairJob> links = fairJobRepository.listByFair(fairId);
        List<FairJobBrief> jobs = new ArrayList<>();
        for (FairJob link : links) {
            try {
                Optional<JobClient.JobSnapshot> snapshotOpt = jobClient.fetchSnapshot(link.jobId());
                if (snapshotOpt.isEmpty()) {
                    continue;
                }
                JobClient.JobSnapshot job = snapshotOpt.get();
                if (!JOB_STATUS_PUBLISHED.equals(job.status())) {
                    continue;
                }
                jobs.add(new FairJobBrief(
                        link.jobId(),
                        job.title(),
                        job.companyName(),
                        job.city(),
                        job.category(),
                        job.workType(),
                        job.salaryMin(),
                        job.salaryMax(),
                        Boolean.TRUE.equals(job.salaryNegotiable()),
                        job.experience(),
                        job.education()));
            } catch (RuntimeException ex) {
                // job-service 调用失败：跳过该职位，不阻塞详情返回
                log.warn("获取招聘会关联职位快照失败（已跳过） fairId={} jobId={}: {}",
                        fairId, link.jobId(), ex.toString());
            }
        }
        return new FairDetailResponse(fair.id(), fair.title(), fair.type().name(), fair.startAt(), fair.endAt(),
                fair.location(), fair.onlineUrl(), fair.description(), fair.coverUrl(), companies, jobs);
    }

    /**
     * 报名参展（POST /api/fair/fairs/{id}/apply）：招聘会须 PUBLISHED（不存在 42001，非 PUBLISHED 42002）；
     * 企业须存在且 certStatus=APPROVED（无公司 40012，未认证 30001）；已存在报名记录 → 42004；
     * 新建 PENDING 记录（company_name / applied_by=uid）。
     */
    @Transactional
    public ParticipationResponse apply(long uid, String authorization, long fairId) {
        JobFair fair = requireFair(fairId);
        if (fair.status() != FairStatus.PUBLISHED) {
            throw new BizException(FairErrorCode.FAIR_STATE_INVALID);
        }
        CompanyClient.CompanyInfo company = companyClient.fetchMine(authorization)
                .orElseThrow(() -> new BizException(FairErrorCode.COMPANY_REQUIRED));
        if (!CERT_STATUS_APPROVED.equals(company.certStatus())) {
            throw new BizException(CommonErrorCode.COMPANY_NOT_VERIFIED, "企业未认证，不可报名参展");
        }
        if (companyRepository.findByFairAndCompany(fairId, company.id()).isPresent()) {
            throw new BizException(FairErrorCode.FAIR_PARTICIPATION_EXISTS);
        }
        long id;
        try {
            id = companyRepository.insert(fairId, company.id(), company.name(), uid,
                    ParticipationStatus.PENDING.name());
        } catch (DuplicateKeyException ex) {
            // 并发重复报名：UNIQUE (fair_id, company_id) 兜底
            throw new BizException(FairErrorCode.FAIR_PARTICIPATION_EXISTS);
        }
        FairParticipation created = companyRepository.findById(id)
                .orElseThrow(() -> new IllegalStateException("读取新建参展报名失败 id=" + id));
        return ParticipationResponse.from(created);
    }

    /**
     * 本企业全部招聘会报名记录 + 招聘会概要（GET /api/fair/my-fairs）；HR 尚无企业时返回空分页。
     */
    @Transactional(readOnly = true)
    public PageResult<MyFairItem> myFairs(String authorization, int pageParam, int pageSizeParam) {
        int page = PageResult.clampPage(pageParam);
        int pageSize = PageResult.clampPageSize(pageSizeParam, 10);
        Optional<CompanyClient.CompanyInfo> companyOpt = companyClient.fetchMine(authorization);
        if (companyOpt.isEmpty()) {
            return PageResult.of(0, page, pageSize, List.of());
        }
        long companyId = companyOpt.get().id();
        long total = companyRepository.countByCompanyId(companyId);
        List<MyFairItem> items = total == 0
                ? List.of()
                : companyRepository.listByCompanyId(companyId, pageSize, (long) (page - 1) * pageSize);
        return PageResult.of(total, page, pageSize, items);
    }

    /**
     * HR 视角招聘会详情（GET /api/fair/fairs/{fairId}/my-fair）：招聘会信息（公开字段 + status，任意状态可见，
     * 不存在 42001）+ 本企业报名状态（未报名为 null）+ 本企业已关联职位（job-service 快照 title/status，失败跳过）。
     */
    @Transactional(readOnly = true)
    public MyFairDetailResponse myFair(String authorization, long fairId) {
        JobFair fair = requireFair(fairId);
        CompanyClient.CompanyInfo company = companyClient.fetchMine(authorization).orElse(null);
        FairParticipation participation = null;
        List<MyFairDetailResponse.MyFairJob> jobs = new ArrayList<>();
        if (company != null) {
            participation = companyRepository.findByFairAndCompany(fairId, company.id()).orElse(null);
            for (FairJob link : fairJobRepository.listByFairAndCompany(fairId, company.id())) {
                try {
                    jobClient.fetchSnapshot(link.jobId()).ifPresent(snapshot -> jobs.add(
                            new MyFairDetailResponse.MyFairJob(link.jobId(), snapshot.title(), snapshot.status())));
                } catch (RuntimeException ex) {
                    log.warn("获取招聘会关联职位快照失败（已跳过） fairId={} jobId={}: {}",
                            fairId, link.jobId(), ex.toString());
                }
            }
        }
        FairCompanyRepository.CompanyCounts counts = companyRepository.countsByFair(fairId);
        MyFairDetailResponse.MyFairInfo fairInfo = new MyFairDetailResponse.MyFairInfo(
                fair.id(), fair.title(), fair.type().name(), fair.startAt(), fair.endAt(),
                fair.location(), fair.onlineUrl(), fair.description(), fair.coverUrl(),
                counts.approved(), fair.status().name());
        MyFairDetailResponse.MyFairParticipation participationView = participation == null
                ? null
                : new MyFairDetailResponse.MyFairParticipation(participation.status().name(),
                        participation.rejectReason());
        return new MyFairDetailResponse(fairInfo, participationView, jobs);
    }

    /**
     * 关联职位到招聘会（POST /api/fair/fairs/{fairId}/jobs）：
     * 招聘会不存在 42001；本企业须已报名且 APPROVED（无记录 / 无企业 42003，非 APPROVED 42005）；
     * 招聘会须 PUBLISHED（42002）；职位须存在且 {@code hrUserId==uid && companyId==本企业}（42006）、
     * {@code status==PUBLISHED}（42007）；已关联幂等返回。
     */
    @Transactional
    public LinkJobResponse linkJob(long uid, String authorization, long fairId, Long jobId) {
        if (jobId == null || jobId <= 0L) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "职位ID不合法");
        }
        JobFair fair = requireFair(fairId);
        CompanyClient.CompanyInfo company = companyClient.fetchMine(authorization)
                .orElseThrow(() -> new BizException(FairErrorCode.FAIR_PARTICIPATION_REQUIRED));
        FairParticipation participation = companyRepository.findByFairAndCompany(fairId, company.id())
                .orElseThrow(() -> new BizException(FairErrorCode.FAIR_PARTICIPATION_REQUIRED));
        if (participation.status() != ParticipationStatus.APPROVED) {
            throw new BizException(FairErrorCode.FAIR_PARTICIPATION_STATE_INVALID);
        }
        if (fair.status() != FairStatus.PUBLISHED) {
            throw new BizException(FairErrorCode.FAIR_STATE_INVALID);
        }
        JobClient.JobSnapshot job = jobClient.fetchSnapshot(jobId)
                .orElseThrow(() -> new BizException(FairErrorCode.FAIR_JOB_INVALID));
        if (job.hrUserId() == null || job.hrUserId() != uid || job.companyId() == null
                || job.companyId() != company.id()) {
            throw new BizException(FairErrorCode.FAIR_JOB_INVALID);
        }
        if (!JOB_STATUS_PUBLISHED.equals(job.status())) {
            throw new BizException(FairErrorCode.FAIR_JOB_NOT_PUBLISHED);
        }
        fairJobRepository.insertIfAbsent(fairId, company.id(), jobId);
        return new LinkJobResponse(fairId, jobId);
    }

    /**
     * 解除本企业职位关联（DELETE /api/fair/fairs/{fairId}/jobs/{jobId}）：无关联 / 无企业时幂等成功。
     */
    @Transactional
    public LinkJobResponse unlinkJob(String authorization, long fairId, long jobId) {
        companyClient.fetchMine(authorization)
                .ifPresent(company -> fairJobRepository.delete(fairId, company.id(), jobId));
        return new LinkJobResponse(fairId, jobId);
    }

    private JobFair requireFair(long fairId) {
        return fairRepository.findById(fairId)
                .orElseThrow(() -> new BizException(FairErrorCode.FAIR_NOT_FOUND));
    }

    /**
     * 解析招聘会类型参数：空 / 缺省返回 null（不过滤）；非法值 → 10002。
     */
    static FairType parseTypeOrNull(String typeParam) {
        if (typeParam == null || typeParam.isBlank()) {
            return null;
        }
        try {
            return FairType.valueOf(typeParam.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "招聘会类型参数不合法");
        }
    }
}
