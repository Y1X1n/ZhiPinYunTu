package com.zhipinyuntu.job.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.zhipinyuntu.common.error.BizException;
import com.zhipinyuntu.common.error.CommonErrorCode;
import com.zhipinyuntu.common.result.PageResult;
import com.zhipinyuntu.job.cache.JobCache;
import com.zhipinyuntu.job.client.AiClient;
import com.zhipinyuntu.job.client.AiVectorClient;
import com.zhipinyuntu.job.client.CompanyClient;
import com.zhipinyuntu.job.client.RiskClient;
import com.zhipinyuntu.job.domain.Job;
import com.zhipinyuntu.job.domain.JobReview;
import com.zhipinyuntu.job.domain.JobStatus;
import com.zhipinyuntu.job.dto.CreateJobRequest;
import com.zhipinyuntu.job.dto.GenerateResponse;
import com.zhipinyuntu.job.dto.JobDetailResponse;
import com.zhipinyuntu.job.dto.JobManageCard;
import com.zhipinyuntu.job.dto.UpdateJobRequest;
import com.zhipinyuntu.job.error.JobErrorCode;
import com.zhipinyuntu.job.repository.JobRepository;
import com.zhipinyuntu.job.repository.JobReviewRepository;
import com.zhipinyuntu.job.search.JobSearchService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;

/**
 * 职位 HR 侧业务（HR-JOB-01 ~ HR-JOB-04，M1_CONTRACTS §4）。
 *
 * <p>状态机：DRAFT →(submit)→ REVIEWING →(approve)→ PUBLISHED / →(reject)→ REJECTED（可编辑后重新 submit）；
 * PUBLISHED ⇄ PAUSED（PAUSED → PUBLISHED 的恢复招聘在企业已冻结时拒绝 → 30013）；PUBLISHED / PAUSED →(offline)→ OFFLINE。</p>
 *
 * <p>M5_CONTRACTS §1.3：HR 归属校验从「{@code job.hrUserId == uid}」改为「{@code job.companyId == 当前 HR 所属 companyId}」
 * （经 company-service {@code /api/company/companies/mine} 转发 HR Authorization 取得，owner 或成员均返回公司）；
 * 同企业成员共享职位列表与管理权限，企业不一致 → 20003；当前 HR 无所属企业时写操作 → 40012、{@code mine} 返回空分页。
 * 创建职位时 {@code hr_user_id} 仍记录创建者 uid、{@code company_id} 为当前公司。非法状态流转返回 40011。</p>
 *
 * <p>外部副作用（ES 同步、Redis 缓存失效）在事务提交后执行：仅 PUBLISHED 写入 ES 索引，
 * 暂停 / 下线时从 ES 删除文档并失效详情缓存，保证搜索与详情秒级反映最新状态。</p>
 *
 * @author zhipinyuntu
 */
@Service
public class JobService {

    /** 合规检查降级时的审核摘要。 */
    static final String COMPLIANCE_DEGRADED_SUMMARY = "合规检查服务暂不可用，已转人工审核";

    private final JobRepository jobRepository;
    private final JobReviewRepository reviewRepository;
    private final CompanyClient companyClient;
    private final AiClient aiClient;
    private final JobSearchService jobSearchService;
    private final JobCache jobCache;
    private final ObjectMapper objectMapper;
    private final RiskClient riskClient;
    private final ChannelDispatchService channelDispatchService;
    private final AiVectorClient aiVectorClient;

    public JobService(JobRepository jobRepository, JobReviewRepository reviewRepository,
                      CompanyClient companyClient, AiClient aiClient, JobSearchService jobSearchService,
                      JobCache jobCache, ObjectMapper objectMapper, RiskClient riskClient,
                      ChannelDispatchService channelDispatchService, AiVectorClient aiVectorClient) {
        this.jobRepository = jobRepository;
        this.reviewRepository = reviewRepository;
        this.companyClient = companyClient;
        this.aiClient = aiClient;
        this.jobSearchService = jobSearchService;
        this.jobCache = jobCache;
        this.objectMapper = objectMapper;
        this.riskClient = riskClient;
        this.channelDispatchService = channelDispatchService;
        this.aiVectorClient = aiVectorClient;
    }

    /**
     * 新建职位草稿（HR-JOB-01）：校验 HR 已有企业（company-service，无 → 40012），创建 DRAFT；
     * {@code hr_user_id} 记录创建者 uid、{@code company_id} 为当前 HR 所属公司。
     */
    @Transactional
    public JobDetailResponse create(long uid, String authorization, CreateJobRequest request) {
        validateSalary(request.salaryMin(), request.salaryMax());
        CompanyClient.CompanyInfo company = companyClient.fetchMine(authorization)
                .orElseThrow(() -> new BizException(JobErrorCode.JOB_COMPANY_REQUIRED));
        long id = jobRepository.insert(uid, company.id(), company.name(), request.title().trim(),
                trimToNull(request.category()), request.city().trim(), trimToNull(request.workType()),
                request.salaryMin(), request.salaryMax(), Boolean.TRUE.equals(request.salaryNegotiable()),
                trimToNull(request.experience()), trimToNull(request.education()), request.headcount(),
                null, null, JobStatus.DRAFT.name(), request.deadline());
        return JobDetailResponse.from(requireJob(id), null);
    }

    /**
     * 更新职位（HR-JOB-01）：仅 DRAFT / REJECTED 可编辑（否则 40011）；
     * 归属校验按企业（同企业成员均可编辑，跨企业 20003，无企业 40012）。
     */
    @Transactional
    public JobDetailResponse update(long uid, String authorization, long id, UpdateJobRequest request) {
        validateSalary(request.salaryMin(), request.salaryMax());
        Job job = requireJobForUpdate(id);
        requireSameCompany(job, authorization);
        if (!job.status().editable()) {
            throw new BizException(JobErrorCode.JOB_STATE_INVALID);
        }
        JsonNode profile = request.profile() == null ? null : objectMapper.valueToTree(request.profile());
        int updated = jobRepository.updateDraft(id, request.title().trim(), trimToNull(request.category()),
                request.city().trim(), trimToNull(request.workType()), request.salaryMin(), request.salaryMax(),
                Boolean.TRUE.equals(request.salaryNegotiable()), trimToNull(request.experience()),
                trimToNull(request.education()), request.headcount(), trimToNull(request.description()),
                profile, request.deadline());
        if (updated == 0) {
            throw new BizException(JobErrorCode.JOB_STATE_INVALID);
        }
        jobCache.evict(id);
        return JobDetailResponse.from(requireJob(id), reviewRepository.findLatestByJobId(id).orElse(null));
    }

    /**
     * AI 生成职位描述与岗位画像（HR-JOB-02）：调 AI-JOB-01，成功后写入职位 description / profile 并返回。
     * 归属按企业（同企业成员可用，跨企业 20003，无企业 40012）；仅 DRAFT / REJECTED 可生成（否则 40011）；
     * AI 失败 → 40013。行业上下文取自当前 HR 所属企业（归属校验时已获取）。
     */
    public GenerateResponse generate(long uid, String authorization, long id) {
        Job job = requireJob(id);
        CompanyClient.CompanyInfo company = requireSameCompany(job, authorization);
        if (!job.status().editable()) {
            throw new BizException(JobErrorCode.JOB_STATE_INVALID);
        }
        // 行业上下文来自 company-service（当前 HR 所属企业；名称为空时回退职位已存的企业名称快照）
        String companyName = company.name() != null ? company.name() : job.companyName();
        AiClient.JobGenerateResult result = aiClient.generate(new AiClient.GeneratePrompt(
                job.title(), job.category(), job.city(), job.workType(), job.salaryMin(), job.salaryMax(),
                job.experience(), job.education(), job.headcount(), companyName, company.industry()));
        int updated = jobRepository.updateGenerated(id, result.description(), result.profile());
        if (updated == 0) {
            throw new BizException(JobErrorCode.JOB_STATE_INVALID);
        }
        jobCache.evict(id);
        return new GenerateResponse(result.description(), result.profile());
    }

    /**
     * 提交发布（HR-JOB-03）：仅 DRAFT / REJECTED（否则 40011）；公司需 APPROVED（无公司 40012，未认证 30001）；
     * 公司已冻结（APPROVED 且 frozen=true）→ 30013（M6_CONTRACTS §3）；description 非空（否则 10002）；
     * 调 AI-CRC-01 写 job_reviews（decision 空）→ REVIEWING。
     *
     * <p>归属按企业（同企业成员可提交，跨企业 20003）。AI 合规检查失败时降级：riskLevel=null、hitItems=[]、
     * summary 标注降级，仍进入人工审核队列。</p>
     *
     * <p>M7_CONTRACTS §3.1：提交前经 {@link RiskClient} 取 user-service 风控规则做本地敏感词检测（title + 换行 +
     * description 大小写不敏感包含匹配，按词去重）：{@code blockOnHigh=true} 且命中 HIGH 敏感词 → 40015 直接拒绝
     * （不调用 AI、不改职位状态、不写 job_reviews）；否则照旧调用 AI-CRC-01 并合并本地命中（hitItems 追加、
     * riskLevel 取两者最高、summary 追加本地命中说明）；风控规则获取失败降级为不检测。</p>
     */
    @Transactional
    public JobDetailResponse submit(long uid, String authorization, long id) {
        Job job = requireJobForUpdate(id);
        CompanyClient.CompanyInfo company = requireSameCompany(job, authorization);
        if (!job.status().editable()) {
            throw new BizException(JobErrorCode.JOB_STATE_INVALID);
        }
        if (!"APPROVED".equals(company.certStatus())) {
            throw new BizException(CommonErrorCode.COMPANY_NOT_VERIFIED);
        }
        if (company.frozen()) {
            // 企业已冻结：暂不可发布职位（已在架职位不自动下架）
            throw new BizException(JobErrorCode.COMPANY_FROZEN);
        }
        String description = job.description() == null ? "" : job.description().trim();
        if (description.isEmpty()) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "职位描述不能为空，请先补全职位描述");
        }
        // M7_CONTRACTS §3.1 第 2~3 步：本地敏感词检测（风控规则获取失败时降级为不检测）
        List<RiskClient.SensitiveWord> localHits = List.of();
        Optional<RiskClient.RiskRules> rules = riskClient.fetchRules();
        if (rules.isPresent() && rules.get().sensitiveEnabled()) {
            localHits = matchSensitiveWords(job.title(), description, rules.get().words());
            if (rules.get().blockOnHigh()) {
                List<String> blocked = localHits.stream()
                        .filter(hit -> "HIGH".equals(hit.level()))
                        .map(RiskClient.SensitiveWord::word)
                        .toList();
                if (!blocked.isEmpty()) {
                    // 高风险敏感词拦截：不调用 AI、不改状态、不写 job_reviews
                    throw new BizException(JobErrorCode.JOB_SENSITIVE_BLOCKED,
                            "职位内容包含高风险敏感词（" + String.join("、", blocked) + "），请修改后重试");
                }
            }
        }
        // M7_CONTRACTS §3.1 第 4 步：照旧调用 AI-CRC-01（成功/降级逻辑不变）
        Optional<AiClient.ComplianceResult> compliance =
                aiClient.checkCompliance(job.title(), description, job.companyName());
        // M7_CONTRACTS §3.1 第 5 步：合并 AI 与本地结果
        String riskLevel;
        JsonNode hitItems;
        String summary;
        if (compliance.isPresent()) {
            riskLevel = maxRiskLevel(compliance.get().riskLevel(), highestLocalLevel(localHits));
            hitItems = mergeHitItems(compliance.get().hitItems(), localHits);
            String aiSummary = compliance.get().summary();
            if (localHits.isEmpty()) {
                summary = aiSummary;
            } else {
                String localNote = "；本地敏感词检测命中 " + localHits.size() + " 项";
                summary = (aiSummary == null || aiSummary.isBlank()) ? localNote.substring(1) : aiSummary + localNote;
            }
        } else {
            riskLevel = highestLocalLevel(localHits);
            hitItems = mergeHitItems(objectMapper.createArrayNode(), localHits);
            summary = localHits.isEmpty()
                    ? COMPLIANCE_DEGRADED_SUMMARY
                    : COMPLIANCE_DEGRADED_SUMMARY + "（本地敏感词命中 " + localHits.size() + " 项）";
        }
        jobRepository.updateStatus(id, JobStatus.REVIEWING.name(), null);
        long reviewId = reviewRepository.insert(id, riskLevel, hitItems, summary);
        JobReview review = new JobReview(reviewId, id, riskLevel, hitItems, summary, null, null, null, null);
        Job updated = requireJob(id);
        return JobDetailResponse.from(updated, review);
    }

    /**
     * 暂停招聘（HR-JOB-04）：PUBLISHED → PAUSED（否则 40011）；归属按企业（同企业成员可操作，跨企业 20003，无企业 40012）；
     * 事务提交后删除 ES 文档、失效详情缓存，并发送渠道 OFFLINE 推送与删除职位向量（M8_CONTRACTS §5.2 / §5.3）。
     */
    @Transactional
    public JobDetailResponse pause(long uid, String authorization, long id) {
        Job job = requireJobForUpdate(id);
        requireSameCompany(job, authorization);
        if (!job.status().canPause()) {
            throw new BizException(JobErrorCode.JOB_STATE_INVALID);
        }
        jobRepository.updateStatus(id, JobStatus.PAUSED.name(), null);
        Job updated = requireJob(id);
        runAfterCommit(() -> {
            jobCache.evict(id);
            jobSearchService.delete(id);
            channelDispatchService.dispatchOffline(updated);
            aiVectorClient.removeJob(id);
        });
        return JobDetailResponse.from(updated, reviewRepository.findLatestByJobId(id).orElse(null));
    }

    /**
     * 恢复招聘（HR-JOB-04）：PAUSED → PUBLISHED（否则 40011）；归属按企业（同企业成员可操作，跨企业 20003，无企业 40012）；
     * 公司已冻结（frozen=true）→ 30013，不恢复上架（与 {@link #submit} 的冻结校验一致，M6_CONTRACTS §3）；
     * 事务提交后失效缓存、写 ES 索引，并发送渠道 PUBLISH 推送与写入职位向量（M8_CONTRACTS §5.2 / §5.3）。
     */
    @Transactional
    public JobDetailResponse resume(long uid, String authorization, long id) {
        Job job = requireJobForUpdate(id);
        CompanyClient.CompanyInfo company = requireSameCompany(job, authorization);
        if (!job.status().canResume()) {
            throw new BizException(JobErrorCode.JOB_STATE_INVALID);
        }
        if (company.frozen()) {
            // 企业已冻结：暂停中的职位不可恢复上架（重新对外可见等同发布）
            throw new BizException(JobErrorCode.COMPANY_FROZEN);
        }
        jobRepository.updateStatus(id, JobStatus.PUBLISHED.name(), null);
        Job updated = requireJob(id);
        runAfterCommit(() -> {
            jobCache.evict(id);
            jobSearchService.index(updated);
            channelDispatchService.dispatchPublish(updated);
            aiVectorClient.embedJob(updated);
        });
        return JobDetailResponse.from(updated, reviewRepository.findLatestByJobId(id).orElse(null));
    }

    /**
     * HR 下线职位（HR-JOB-04）：PUBLISHED / PAUSED → OFFLINE（否则 40011）；归属按企业（同企业成员可操作，
     * 跨企业 20003，无企业 40012）；删除 ES 文档并失效缓存，同时发送渠道 OFFLINE 推送与删除职位向量（M8_CONTRACTS §5.2 / §5.3）。
     */
    @Transactional
    public JobDetailResponse offline(long uid, String authorization, long id) {
        Job job = requireJobForUpdate(id);
        requireSameCompany(job, authorization);
        if (!job.status().canOffline()) {
            throw new BizException(JobErrorCode.JOB_STATE_INVALID);
        }
        jobRepository.updateStatus(id, JobStatus.OFFLINE.name(), null);
        Job updated = requireJob(id);
        runAfterCommit(() -> {
            jobCache.evict(id);
            jobSearchService.delete(id);
            channelDispatchService.dispatchOffline(updated);
            aiVectorClient.removeJob(id);
        });
        return JobDetailResponse.from(updated, reviewRepository.findLatestByJobId(id).orElse(null));
    }

    /**
     * 当前 HR 所属企业的职位分页（HR-JOB-04，M5_CONTRACTS §1.3）：按 {@code company_id} 过滤（同企业成员共享），
     * 可按状态筛选；当前 HR 无所属企业时返回空分页。
     */
    @Transactional(readOnly = true)
    public PageResult<JobManageCard> listMine(long uid, String authorization, String statusParam,
                                              int pageParam, int pageSizeParam) {
        String status = (statusParam == null || statusParam.isBlank()) ? null : JobStatus.parse(statusParam).name();
        int page = PageResult.clampPage(pageParam);
        int pageSize = PageResult.clampPageSize(pageSizeParam, 10);
        Long myCompanyId = companyClient.fetchMine(authorization)
                .map(CompanyClient.CompanyInfo::id)
                .orElse(null);
        if (myCompanyId == null) {
            // 当前 HR 无所属企业（非 owner 且非任何企业成员）：空分页
            return PageResult.of(0, page, pageSize, List.of());
        }
        long total = jobRepository.countByCompany(myCompanyId, status);
        List<JobManageCard> items = total == 0
                ? List.of()
                : jobRepository.listByCompany(myCompanyId, status, pageSize, (long) (page - 1) * pageSize);
        return PageResult.of(total, page, pageSize, items);
    }

    /**
     * 职位详情（HR-JOB-04）：含 description / profile / 最新 review；
     * 归属按企业（同企业成员可查看，跨企业 / 无企业 20003；不存在 40010）。
     */
    @Transactional(readOnly = true)
    public JobDetailResponse manage(long uid, String authorization, long id) {
        Job job = requireJob(id);
        Optional<CompanyClient.CompanyInfo> company = companyClient.fetchMine(authorization);
        if (company.isEmpty() || job.companyId() != company.get().id()) {
            throw new BizException(CommonErrorCode.FORBIDDEN);
        }
        return JobDetailResponse.from(job, reviewRepository.findLatestByJobId(id).orElse(null));
    }

    // ------------------------------------------------------------------ 内部工具

    private Job requireJob(long id) {
        return jobRepository.findById(id)
                .orElseThrow(() -> new BizException(JobErrorCode.JOB_NOT_FOUND));
    }

    private Job requireJobForUpdate(long id) {
        return jobRepository.findByIdForUpdate(id)
                .orElseThrow(() -> new BizException(JobErrorCode.JOB_NOT_FOUND));
    }

    /**
     * 企业归属校验（M5_CONTRACTS §1.3）：当前 HR 所属企业（owner 或成员均返回）须与职位所属企业一致。
     *
     * @return 当前 HR 所属企业信息（供后续认证状态 / 行业上下文复用）
     * @throws BizException 40012：当前 HR 无所属企业；20003：职位属于其它企业
     */
    private CompanyClient.CompanyInfo requireSameCompany(Job job, String authorization) {
        CompanyClient.CompanyInfo company = companyClient.fetchMine(authorization)
                .orElseThrow(() -> new BizException(JobErrorCode.JOB_COMPANY_REQUIRED));
        if (job.companyId() != company.id()) {
            throw new BizException(CommonErrorCode.FORBIDDEN);
        }
        return company;
    }

    private static void validateSalary(Integer salaryMin, Integer salaryMax) {
        if (salaryMin != null && salaryMax != null && salaryMin > salaryMax) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "薪资下限不能大于薪资上限");
        }
    }

    // ------------------------------------------------------------------ M7 本地敏感词检测（契约 §3.1）

    /**
     * 本地敏感词匹配：对 {@code title + "\n" + description} 做大小写不敏感包含匹配，按词去重（保留词库顺序）。
     */
    private static List<RiskClient.SensitiveWord> matchSensitiveWords(String title, String description,
                                                                      List<RiskClient.SensitiveWord> words) {
        if (words == null || words.isEmpty()) {
            return List.of();
        }
        String text = ((title == null ? "" : title) + "\n" + (description == null ? "" : description))
                .toLowerCase(Locale.ROOT);
        List<RiskClient.SensitiveWord> hits = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (RiskClient.SensitiveWord word : words) {
            if (word == null || word.word() == null || word.word().isBlank()) {
                continue;
            }
            String key = word.word().toLowerCase(Locale.ROOT);
            if (seen.add(key) && text.contains(key)) {
                hits.add(word);
            }
        }
        return hits;
    }

    /**
     * 本地命中项中的最高风险等级（LOW &lt; MEDIUM &lt; HIGH）；无命中返回 null。
     */
    private static String highestLocalLevel(List<RiskClient.SensitiveWord> localHits) {
        String highest = null;
        for (RiskClient.SensitiveWord hit : localHits) {
            if (highest == null || riskRank(hit.level()) > riskRank(highest)) {
                highest = hit.level();
            }
        }
        return highest;
    }

    /**
     * 合并风险等级：取 AI 等级与本地最高等级的较大者（AI 降级为 null 时取本地最高；两者皆无 → null）。
     */
    private static String maxRiskLevel(String aiLevel, String localHighest) {
        if (localHighest == null) {
            return aiLevel;
        }
        if (aiLevel == null) {
            return localHighest;
        }
        return riskRank(aiLevel) >= riskRank(localHighest) ? aiLevel : localHighest;
    }

    private static int riskRank(String level) {
        if (level == null) {
            return 0;
        }
        return switch (level.trim().toUpperCase(Locale.ROOT)) {
            case "HIGH" -> 3;
            case "MEDIUM" -> 2;
            case "LOW" -> 1;
            default -> 0;
        };
    }

    /**
     * 合并命中项：本地命中追加到 AI hitItems（AI 降级时基于空数组）；与 AI 已有 keyword（忽略大小写）重复的不追加。
     */
    private JsonNode mergeHitItems(JsonNode aiHitItems, List<RiskClient.SensitiveWord> localHits) {
        if (localHits.isEmpty()) {
            return aiHitItems;
        }
        ArrayNode merged = objectMapper.createArrayNode();
        Set<String> existingKeywords = new HashSet<>();
        if (aiHitItems != null && aiHitItems.isArray()) {
            for (JsonNode item : aiHitItems) {
                merged.add(item);
                if (item != null && item.isObject()) {
                    String keyword = item.path("keyword").asText("");
                    if (!keyword.isBlank()) {
                        existingKeywords.add(keyword.toLowerCase(Locale.ROOT));
                    }
                }
            }
        }
        for (RiskClient.SensitiveWord hit : localHits) {
            String key = hit.word().toLowerCase(Locale.ROOT);
            if (!existingKeywords.add(key)) {
                continue;
            }
            ObjectNode item = objectMapper.createObjectNode();
            item.put("category", hit.category());
            item.put("keyword", hit.word());
            item.put("reason", "命中平台敏感词库（" + levelLabel(hit.level()) + "）");
            merged.add(item);
        }
        return merged;
    }

    private static String levelLabel(String level) {
        return switch (level == null ? "" : level.trim().toUpperCase(Locale.ROOT)) {
            case "HIGH" -> "高风险";
            case "MEDIUM" -> "中风险";
            case "LOW" -> "低风险";
            default -> "低风险";
        };
    }

    private static String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    /**
     * 事务提交后执行（避免事务回滚仍产生外部副作用）；无事务上下文时立即执行。
     */
    private static void runAfterCommit(Runnable action) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    action.run();
                }
            });
        } else {
            action.run();
        }
    }
}
