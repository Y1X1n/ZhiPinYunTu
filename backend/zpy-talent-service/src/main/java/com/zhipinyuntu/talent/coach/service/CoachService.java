package com.zhipinyuntu.talent.coach.service;

import com.zhipinyuntu.common.error.BizException;
import com.zhipinyuntu.common.error.CommonErrorCode;
import com.zhipinyuntu.common.result.PageResult;
import com.zhipinyuntu.common.storage.S3StorageClient;
import com.zhipinyuntu.common.trace.TraceContext;
import com.zhipinyuntu.talent.audit.TalentAuditService;
import com.zhipinyuntu.talent.auth.TalentAccessGuard;
import com.zhipinyuntu.talent.auth.TalentContext;
import com.zhipinyuntu.talent.auth.TalentPermissionCatalog;
import com.zhipinyuntu.talent.coach.CoachConstants;
import com.zhipinyuntu.talent.rulecfg.RuleConfigValidator;
import com.zhipinyuntu.talent.coach.JsonSupport;
import com.zhipinyuntu.talent.coach.client.CoachAiClient;
import com.zhipinyuntu.talent.coach.domain.CoachSessionRow;
import com.zhipinyuntu.talent.coach.event.CoachEventPublisher;
import com.zhipinyuntu.talent.coach.repository.CoachJdbcRepository;
import com.zhipinyuntu.talent.coach.repository.CoachSessionDocRepository;
import com.zhipinyuntu.talent.config.TalentProperties;
import com.zhipinyuntu.talent.error.TalentErrorCode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

/**
 * COACH 识人模拟对练对外业务服务。
 *
 * <p>严格遵循「AI 扮候选人、真人面试官提问训练」语义与契约 §1.2 时序：
 * 事务外调 AI /coach/turn，PG CAS + Mongo 单文档原子 CAS 追加轮次；隐藏 layerText 仅在 COMPLETED 后复盘返回。</p>
 */
@Service
public class CoachService {

    private static final Logger log = LoggerFactory.getLogger(CoachService.class);

    private final TalentAccessGuard accessGuard;
    private final TalentAuditService auditService;
    private final TalentProperties props;
    private final CoachJdbcRepository repo;
    private final CoachSessionDocRepository docRepo;
    private final CoachAiClient aiClient;
    private final S3StorageClient s3;
    private final CoachEventPublisher eventPublisher;
    private final CoachResumeSanitizer sanitizer;
    private final CoachRuleEngine ruleEngine;
    private final CoachInternalService internalService;
    private final TransactionTemplate transactionTemplate;

    private volatile List<String> cachedUserSensitiveWords = List.of();
    private volatile long userWordsNextFetchAt = 0L;

    public CoachService(TalentAccessGuard accessGuard,
                        TalentAuditService auditService,
                        TalentProperties props,
                        CoachJdbcRepository repo,
                        CoachSessionDocRepository docRepo,
                        CoachAiClient aiClient,
                        S3StorageClient s3,
                        CoachEventPublisher eventPublisher,
                        CoachResumeSanitizer sanitizer,
                        CoachRuleEngine ruleEngine,
                        CoachInternalService internalService,
                        PlatformTransactionManager transactionManager) {
        this.accessGuard = accessGuard;
        this.auditService = auditService;
        this.props = props;
        this.repo = repo;
        this.docRepo = docRepo;
        this.aiClient = aiClient;
        this.s3 = s3;
        this.eventPublisher = eventPublisher;
        this.sanitizer = sanitizer;
        this.ruleEngine = ruleEngine;
        this.internalService = internalService;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
    }

    // ==================================================================
    // 场景与候选人
    // ==================================================================

    public List<Map<String, Object>> listScenarios(String jobFamily) {
        TalentContext ctx = accessGuard.requireAny(TalentPermissionCatalog.COACH_PRACTICE,
                TalentPermissionCatalog.COACH_VIEW_SELF);
        List<Map<String, Object>> rows = repo.findEnabledScenarios(ctx.companyId(), jobFamily);
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> row : rows) {
            Map<String, Object> m = new LinkedHashMap<>();
            Long kbPackageId = JsonSupport.longOrNull(row.get("kbPackageId"));
            Map<String, Object> pkgInfo = repo.findKbPackageInfo(ctx.companyId(), kbPackageId);
            String kbVersionLabel = null;
            Boolean kbIsLatest = null;
            if (pkgInfo != null) {
                Object vNo = pkgInfo.get("versionNo");
                kbVersionLabel = pkgInfo.get("name") + " v" + vNo;
                Object maxV = pkgInfo.get("maxPublishedVersionNo");
                kbIsLatest = !(vNo instanceof Number a && maxV instanceof Number b && a.intValue() < b.intValue());
                m.put("kbVersionNo", vNo);
                m.put("kbStatus", pkgInfo.get("status"));
            }
            m.put("id", row.get("id"));
            m.put("code", row.get("code"));
            m.put("name", row.get("name"));
            m.put("scenarioType", row.get("scenarioType"));
            m.put("defaultMode", row.get("defaultMode"));
            m.put("jobFamily", row.get("jobFamily"));
            m.put("positionId", row.get("positionId"));
            m.put("positionTitle", repo.findPositionTitle(ctx.companyId(), JsonSupport.longOrNull(row.get("positionId"))));
            m.put("kbPackageId", kbPackageId);
            m.put("kbVersionLabel", kbVersionLabel);
            m.put("kbIsLatest", kbIsLatest);
            m.put("candidateStyle", row.get("candidateStyle"));
            m.put("maxTurns", row.get("maxTurns"));
            m.put("enabled", row.get("enabled"));
            // expectedCheckpoints 仅含 label/checkpointCode/dimensionCode 等考察点元信息，不含隐藏 layerText
            m.put("expectedCheckpoints", safeExpectedCheckpoints(row.get("expectedCheckpoints")));
            out.add(m);
        }
        return out;
    }

    public List<Map<String, Object>> listCandidates(String jobFamily) {
        TalentContext ctx = accessGuard.requireAny(TalentPermissionCatalog.COACH_PRACTICE,
                TalentPermissionCatalog.COACH_VIEW_SELF);
        List<Map<String, Object>> rows = repo.findCandidates(ctx.companyId(), jobFamily);
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> row : rows) {
            out.add(candidateCard(row, ctx.companyId()));
        }
        return out;
    }

    public Map<String, Object> createCandidate(Map<String, Object> body) {
        TalentContext ctx = accessGuard.require(TalentPermissionCatalog.COACH_PRACTICE);
        Map<String, Object> safeBody = body == null ? Map.of() : body;
        String label = JsonSupport.textOrNull(safeBody.get("label"));
        if (label == null || label.isBlank()) {
            throw new BizException(CommonErrorCode.PARAM_MISSING, "候选人 label 不能为空");
        }
        label = label.trim();
        if (label.length() > 60) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "候选人 label 不能超过 60 字");
        }
        String jobFamily = JsonSupport.textOrNull(safeBody.get("jobFamily"));
        if (jobFamily == null || jobFamily.isBlank()) {
            throw new BizException(CommonErrorCode.PARAM_MISSING, "候选人 jobFamily 不能为空");
        }
        jobFamily = jobFamily.trim();
        Long positionId = JsonSupport.longOrNull(safeBody.get("positionId"));
        if (positionId != null && repo.findPositionTitle(ctx.companyId(), positionId) == null) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "positionId 不存在或不属于本企业");
        }

        String code = JsonSupport.textOrDefault(safeBody.get("code"), "CUSTOM_" + UUID.randomUUID()
                .toString().replace("-", "").substring(0, 10)).trim().toUpperCase(Locale.ROOT);
        if (!code.matches("[A-Z0-9_-]{2,40}")) {
            code = "CUSTOM_" + code.replaceAll("[^A-Z0-9_-]", "").substring(0, Math.min(20, code.length()));
            if (code.length() < 4) {
                code = "CUSTOM_" + UUID.randomUUID().toString().replace("-", "").substring(0, 8);
            }
        }

        Map<String, Object> resumeSnapshot = sanitizer.sanitizeResume(safeBody.get("resumeSnapshot"), label, code);
        List<Map<String, Object>> publicFacts = sanitizer.normalizePublicFacts(safeBody.get("publicFacts"), resumeSnapshot);
        Set<String> usedFactKeys = new LinkedHashSet<>();
        for (Map<String, Object> f : publicFacts) {
            usedFactKeys.add(String.valueOf(f.get("factKey")));
        }
        List<Map<String, Object>> hiddenLayers = sanitizer.validateHiddenLayers(safeBody.get("hiddenLayers"), usedFactKeys);
        List<Map<String, Object>> concerns = sanitizer.normalizeConcerns(safeBody.get("attractionConcerns"));
        Long kbPackageId = repo.findDefaultPublishedKbPackageId(ctx.companyId());

        final String codeFinal = code;
        final String labelFinal = label;
        final String jobFamilyFinal = jobFamily;
        Map<String, Object> inserted;
        try {
            inserted = transactionTemplate.execute(st -> {
                long id = repo.insertCandidate(ctx.companyId(), codeFinal, labelFinal, jobFamilyFinal, positionId,
                        resumeSnapshot, publicFacts, hiddenLayers, concerns, kbPackageId, ctx.userId());
                auditService.record(ctx.companyId(), ctx.userId(), "USER", "COACH_CANDIDATE_SAVED",
                        "COACH_CANDIDATE", String.valueOf(id),
                        "新建对练候选人模板 id=" + id + " code=" + codeFinal + " 隐藏层数=" + hiddenLayers.size(), null);
                return repo.findCandidate(ctx.companyId(), id);
            });
        } catch (DuplicateKeyException ex) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "候选人模板 code 在本企业内已存在，请更换 code");
        }
        return candidateCard(inserted, ctx.companyId());
    }

    public Map<String, Object> parseResume(MultipartFile file) {
        accessGuard.require(TalentPermissionCatalog.COACH_PRACTICE);
        if (file == null) {
            throw new BizException(CommonErrorCode.PARAM_MISSING, "缺少必填参数: file");
        }
        if (file.getSize() > CoachConstants.MAX_RESUME_BYTES) {
            throw new BizException(CoachConstants.CODE_FILE_TOO_LARGE, "简历附件大小超出限制（最大 10MB）");
        }
        String original = file.getOriginalFilename() == null ? "" : file.getOriginalFilename().trim();
        String ext = extensionOf(original);
        if (ext == null || !(ext.equals("pdf") || ext.equals("doc") || ext.equals("docx"))) {
            throw new BizException(CommonErrorCode.FILE_TYPE_NOT_ALLOWED, "仅支持 pdf / doc / docx 格式的简历附件");
        }
        byte[] bytes;
        try {
            bytes = file.getBytes();
        } catch (IOException ex) {
            throw new BizException(CoachConstants.CODE_FILE_UPLOAD_FAILED, "读取简历附件失败");
        }
        if (bytes.length == 0) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "简历附件内容为空");
        }
        if (bytes.length > CoachConstants.MAX_RESUME_BYTES) {
            throw new BizException(CoachConstants.CODE_FILE_TOO_LARGE, "简历附件大小超出限制（最大 10MB）");
        }
        if (!magicMatches(ext, bytes)) {
            throw new BizException(CommonErrorCode.FILE_TYPE_NOT_ALLOWED, "文件内容与 pdf / doc / docx 格式不符");
        }

        com.fasterxml.jackson.databind.JsonNode parsedNode;
        try {
            parsedNode = aiClient.parseResume(bytes, "resume." + ext);
        } catch (Exception ex) {
            log.warn("AI 简历解析失败 fileExt={} type={}", ext, ex.getClass().getSimpleName());
            String msg = ext.equals("doc")
                    ? "简历解析失败：旧版 .doc 格式支持有限，请另存为 .docx 或文字版 PDF 后重试"
                    : "简历解析失败，请确认文件为可提取文字的内容后重试";
            throw new BizException(CoachConstants.CODE_RESUME_PARSE_FAILED, msg);
        }
        Map<String, Object> parsedMap = JsonSupport.asMap(JsonSupport.fromTree(parsedNode));
        String candidateCode = sanitizer.newCandidateCode();
        String label = "候选人 " + candidateCode;
        Map<String, Object> resumeSnapshot = sanitizer.sanitizeResume(parsedMap, label, candidateCode);
        List<Map<String, Object>> publicFacts = sanitizer.buildPublicFactsFromResume(resumeSnapshot);
        // 不编造隐藏层数字：留空数组供用户在表单中勾选补充
        List<Map<String, Object>> hiddenLayers = new ArrayList<>();

        Map<String, Object> intent = JsonSupport.asMap(parsedMap.get("intent"));
        String expectedCategory = JsonSupport.textOrDefault(intent.get("expectedCategory"), "");
        String jobFamily = guessJobFamily(expectedCategory + " " + resumeSnapshot.get("summary"));

        Map<String, Object> draft = new LinkedHashMap<>();
        draft.put("code", "CUSTOM_" + candidateCode.replace("-", ""));
        draft.put("label", label);
        draft.put("candidateLabel", label);
        draft.put("candidateCode", candidateCode);
        draft.put("jobFamily", jobFamily);
        draft.put("positionId", null);
        draft.put("resumeSnapshot", resumeSnapshot);
        draft.put("publicFacts", publicFacts);
        draft.put("hiddenLayers", hiddenLayers);
        draft.put("attractionConcerns", new ArrayList<>());
        draft.put("hiddenLayersHint",
                "请在表单勾选并补充「允许追问后透露的 STAR 细节」（S 背景 / T 目标 / A 个人行动 / R 量化结果），未填写部分候选人将按公开简历回答。");

        List<String> warnings = new ArrayList<>();
        warnings.add("已按白名单过滤联系方式、性别、出生日期等敏感信息，姓名统一替换为代号 " + label);
        warnings.add("隐藏 STAR 分层未自动编造（hiddenLayers 为空数组），请确认公开简历摘要并在表单补充隐藏细节后再保存模板");
        if (ext.equals("doc")) {
            warnings.add("旧版 .doc 格式解析兼容性有限，建议优先使用 PDF 或 DOCX");
        }

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("draftProfile", draft);
        data.put("warnings", warnings);
        data.put("resumeSnapshot", resumeSnapshot);
        data.put("publicFacts", publicFacts);
        data.put("hiddenLayers", hiddenLayers);
        return data;
    }

    // ==================================================================
    // 会话创建与查询
    // ==================================================================

    public PageResult<Map<String, Object>> listSessions(String status, int page, int pageSize, String scope) {
        boolean scopeAll = "all".equalsIgnoreCase(scope);
        int p = PageResult.clampPage(page);
        int size = PageResult.clampPageSize(pageSize, 10);
        TalentContext ctx;
        if (scopeAll) {
            ctx = accessGuard.requireAny(TalentPermissionCatalog.COACH_REVIEW_ORG,
                    TalentPermissionCatalog.COACH_REVIEW_ALL);
        } else {
            ctx = accessGuard.requireAny(TalentPermissionCatalog.COACH_VIEW_SELF,
                    TalentPermissionCatalog.COACH_PRACTICE, TalentPermissionCatalog.COACH_REVIEW_ORG,
                    TalentPermissionCatalog.COACH_REVIEW_ALL);
        }
        long total = repo.countSessions(ctx.companyId(), scopeAll, ctx.allCompanyScope(), ctx.orgIds(), ctx.userId(), status);
        if (total == 0) {
            return PageResult.of(0L, p, size, List.of());
        }
        List<CoachSessionRow> rows = repo.findSessions(ctx.companyId(), scopeAll, ctx.allCompanyScope(),
                ctx.orgIds(), ctx.userId(), status, p, size);
        List<Map<String, Object>> items = new ArrayList<>();
        for (CoachSessionRow r : rows) {
            items.add(sessionSummary(r));
        }
        return PageResult.of(total, p, size, items);
    }

    public Map<String, Object> createSession(Map<String, Object> body, String idempotencyHeader) {
        TalentContext ctx = accessGuard.require(TalentPermissionCatalog.COACH_PRACTICE);
        Map<String, Object> safeBody = body == null ? Map.of() : body;
        Long scenarioId = JsonSupport.longOrNull(safeBody.get("scenarioId"));
        if (scenarioId == null) {
            throw new BizException(CommonErrorCode.PARAM_MISSING, "scenarioId 不能为空");
        }
        String idemKey = firstNonBlank(idempotencyHeader, textOrNull(safeBody.get("idempotencyKey")),
                textOrNull(safeBody.get("Idempotency-Key")));
        if (idemKey != null && idemKey.length() > 120) {
            idemKey = idemKey.substring(0, 120);
        }
        final String requestKey = idemKey;

        SessionCreateResult created = transactionTemplate.execute(st -> {
            if (requestKey != null) {
                repo.acquireSessionRequestLock("coach-session:" + ctx.companyId() + ":" + ctx.userId() + ":" + requestKey);
                CoachSessionRow existing = repo.findSessionByClientRequestKey(ctx.companyId(), ctx.userId(), requestKey);
                if (existing != null) {
                    return new SessionCreateResult(existing, false);
                }
            }
            Map<String, Object> scenario = repo.findScenario(ctx.companyId(), scenarioId);
            if (scenario == null || !Boolean.TRUE.equals(scenario.get("enabled"))) {
                throw new BizException(TalentErrorCode.COACH_SCENARIO_DISABLED);
            }
            Long kbPackageId = JsonSupport.longOrNull(scenario.get("kbPackageId"));
            Long ruleConfigId = JsonSupport.longOrNull(scenario.get("ruleConfigId"));
            if (kbPackageId == null || ruleConfigId == null) {
                throw new BizException(TalentErrorCode.TALENT_RULE_CONFIG_MISSING, "场景未绑定锁定知识包或评分规则");
            }

            String lockedRule = repo.findPublishedScoreRule(ctx.companyId(), ruleConfigId);
            if (lockedRule == null || lockedRule.isBlank()) {
                throw new BizException(TalentErrorCode.TALENT_RULE_CONFIG_MISSING, "场景须绑定本企业已发布的对练评分方案");
            }

            var scoreRule = RuleConfigValidator.coachFields(JsonSupport.parseMap(lockedRule));
            var errors = RuleConfigValidator.validate("COACH_SCORE", scoreRule);
            if (!errors.isEmpty()) {
                throw new BizException(TalentErrorCode.TALENT_RULE_CONFIG_MISSING, "评分规则不可用，请重新发布：" + errors.get(0));
            }

            Long candidateProfileId = JsonSupport.longOrNull(safeBody.get("candidateProfileId"));
            Map<String, Object> customResume = safeBody.get("customResumeSnapshot") instanceof Map<?, ?>
                    ? JsonSupport.asMap(safeBody.get("customResumeSnapshot"))
                    : (safeBody.get("resumeSnapshot") instanceof Map<?, ?>
                    ? JsonSupport.asMap(safeBody.get("resumeSnapshot")) : null);

            String resumeSource;
            Long storedCandidateId = null;
            Map<String, Object> resumeSnapshot;
            Map<String, Object> personaSnapshot;
            Map<String, Object> candidateRow = null;

            if (candidateProfileId != null) {
                candidateRow = repo.findCandidate(ctx.companyId(), candidateProfileId);
                if (candidateRow == null) {
                    throw new BizException(TalentErrorCode.COACH_SCENARIO_DISABLED, "候选人模板不存在或不可用");
                }
            } else if (customResume != null && !customResume.isEmpty()) {
                candidateRow = null;
            } else {
                List<Map<String, Object>> cands = repo.findCandidates(ctx.companyId(),
                        JsonSupport.textOrNull(scenario.get("jobFamily")));
                if (cands.isEmpty()) {
                    cands = repo.findCandidates(ctx.companyId(), null);
                }
                if (cands.isEmpty()) {
                    throw new BizException(TalentErrorCode.COACH_SCENARIO_DISABLED, "暂无可用候选人模板，请先初始化种子或上传简历");
                }
                candidateRow = cands.get(0);
            }

            String candidateStyle = JsonSupport.textOrDefault(scenario.get("candidateStyle"), "CONCISE");
            String personaStyleText = personaStyleText(candidateStyle);

            if (candidateRow != null) {
                resumeSource = "TEMPLATE";
                storedCandidateId = JsonSupport.longOrNull(candidateRow.get("id"));
                String label = JsonSupport.textOrDefault(candidateRow.get("label"), "候选人");
                String code = JsonSupport.textOrDefault(candidateRow.get("code"), "CAND");
                resumeSnapshot = sanitizer.sanitizeResume(candidateRow.get("resumeSnapshot"), label, code);
                List<Map<String, Object>> publicFacts = JsonSupport.asListOfMaps(candidateRow.get("publicFacts"));
                List<Map<String, Object>> hiddenLayers = JsonSupport.asListOfMaps(candidateRow.get("hiddenLayers"));
                List<Map<String, Object>> concerns = JsonSupport.asListOfMaps(candidateRow.get("attractionConcerns"));
                personaSnapshot = new LinkedHashMap<>();
                personaSnapshot.put("label", label);
                personaSnapshot.put("candidateLabel", label);
                personaSnapshot.put("code", code);
                personaSnapshot.put("jobFamily", candidateRow.get("jobFamily"));
                personaSnapshot.put("positionId", candidateRow.get("positionId"));
                personaSnapshot.put("persona", personaStyleText);
                personaSnapshot.put("candidateStyle", candidateStyle);
                personaSnapshot.put("publicFacts", publicFacts);
                personaSnapshot.put("hiddenLayers", hiddenLayers);
                personaSnapshot.put("attractionConcerns", concerns);
            } else {
                resumeSource = "UPLOAD".equalsIgnoreCase(textOrNull(safeBody.get("resumeSource"))) ? "UPLOAD" : "CUSTOM";
                String code = sanitizer.newCandidateCode();
                String label = JsonSupport.textOrDefault(safeBody.get("candidateLabel"), "候选人 " + code);
                resumeSnapshot = sanitizer.sanitizeResume(customResume, label, code);
                List<Map<String, Object>> publicFacts = sanitizer.normalizePublicFacts(safeBody.get("publicFacts"), resumeSnapshot);
                Set<String> pubKeys = new LinkedHashSet<>();
                for (Map<String, Object> f : publicFacts) {
                    pubKeys.add(String.valueOf(f.get("factKey")));
                }
                List<Map<String, Object>> hiddenLayers = sanitizer.validateHiddenLayers(
                        safeBody.get("hiddenLayers") != null ? safeBody.get("hiddenLayers") : customResume.get("hiddenLayers"), pubKeys);
                List<Map<String, Object>> concerns = sanitizer.normalizeConcerns(safeBody.get("attractionConcerns"));
                personaSnapshot = new LinkedHashMap<>();
                personaSnapshot.put("label", label);
                personaSnapshot.put("candidateLabel", label);
                personaSnapshot.put("code", code);
                personaSnapshot.put("jobFamily", scenario.get("jobFamily"));
                personaSnapshot.put("positionId", scenario.get("positionId"));
                personaSnapshot.put("persona", personaStyleText);
                personaSnapshot.put("candidateStyle", candidateStyle);
                personaSnapshot.put("publicFacts", publicFacts);
                personaSnapshot.put("hiddenLayers", hiddenLayers);
                personaSnapshot.put("attractionConcerns", concerns);
            }

            String mode = JsonSupport.textOrDefault(safeBody.get("mode"),
                    JsonSupport.textOrDefault(scenario.get("defaultMode"), "FREE")).toUpperCase(Locale.ROOT);
            if (!mode.equals("FREE") && !mode.equals("GUIDED")) {
                mode = "FREE";
            }
            int maxTurns = scenario.get("maxTurns") instanceof Number n ? n.intValue() : 24;
            Integer requestedMax = JsonSupport.intOrNull(safeBody.get("maxTurns"));
            if (requestedMax != null && requestedMax >= 6 && requestedMax <= 40) {
                maxTurns = requestedMax;
            }

            Long positionId = JsonSupport.longOrNull(scenario.get("positionId"));
            if (positionId == null) {
                positionId = JsonSupport.longOrNull(personaSnapshot.get("positionId"));
            }
            String positionTitle = repo.findPositionTitle(ctx.companyId(), positionId);
            if (positionTitle == null) {
                positionTitle = JsonSupport.textOrDefault(scenario.get("jobFamily"), "综合") + "岗位";
            }

            Map<String, Object> scenarioSnapshot = new LinkedHashMap<>();
            scenarioSnapshot.put("scenarioId", scenario.get("id"));
            scenarioSnapshot.put("code", scenario.get("code"));
            scenarioSnapshot.put("name", scenario.get("name"));
            scenarioSnapshot.put("scenarioName", scenario.get("name"));
            scenarioSnapshot.put("scenarioType", scenario.get("scenarioType"));
            scenarioSnapshot.put("defaultMode", scenario.get("defaultMode"));
            scenarioSnapshot.put("jobFamily", scenario.get("jobFamily"));
            scenarioSnapshot.put("positionId", positionId);
            scenarioSnapshot.put("positionTitle", positionTitle);
            scenarioSnapshot.put("candidateStyle", candidateStyle);
            scenarioSnapshot.put("expectedCheckpoints", scenario.get("expectedCheckpoints"));
            scenarioSnapshot.put("maxTurns", maxTurns);
            scenarioSnapshot.put("mode", mode);
            scenarioSnapshot.put("kbPackageId", kbPackageId);
            scenarioSnapshot.put("ruleConfigId", ruleConfigId);
            scenarioSnapshot.put("lockedScoreRule", scoreRule);
            scenarioSnapshot.put("scoreRuleVersion", 2);
            scenarioSnapshot.put("matcherVersion", CoachRuleEngine.MATCHER_VERSION);
            if (requestKey != null) {
                scenarioSnapshot.put("clientRequestKey", requestKey);
            }

            Long orgId = repo.findOrgIdOfUser(ctx.companyId(), ctx.userId());
            CoachSessionRow row = repo.insertSession(ctx.companyId(), ctx.userId(), orgId, scenarioId,
                    storedCandidateId, resumeSource, resumeSnapshot, kbPackageId, ruleConfigId,
                    scenarioSnapshot, personaSnapshot, mode, maxTurns, TraceContext.currentOrCreate());
            auditService.record(ctx.companyId(), ctx.userId(), "USER", "COACH_SESSION_CREATED",
                    "COACH_SESSION", String.valueOf(row.id()),
                    "创建对练会话 sessionId=" + row.id() + " scenarioId=" + scenarioId + " mode=" + mode, null);
            return new SessionCreateResult(row, true);
        });

        if (created == null) {
            throw new BizException(CommonErrorCode.INTERNAL_ERROR);
        }
        try {
            docRepo.ensureSessionDoc(created.row().id(), ctx.companyId(), ctx.userId());
        } catch (RuntimeException ex) {
            log.warn("初始化 Mongo 对练文档失败（将在读取时自愈） sessionId={} type={}",
                    created.row().id(), ex.getClass().getSimpleName());
        }
        return sessionSummary(created.row());
    }

    public Map<String, Object> startSession(long sessionId) {
        TalentContext ctx = accessGuard.requireAny(TalentPermissionCatalog.COACH_PRACTICE,
                TalentPermissionCatalog.COACH_VIEW_SELF);
        CoachSessionRow session = requireSessionInTenant(ctx.companyId(), sessionId);
        requireOwner(session, ctx.userId());

        if (CoachConstants.ST_READY.equals(session.status())) {
            transactionTemplate.execute(st -> {
                int n = repo.casStartSession(sessionId, session.version());
                if (n != 1) {
                    CoachSessionRow now = repo.findSession(ctx.companyId(), sessionId);
                    if (now == null || !CoachConstants.ST_IN_PROGRESS.equals(now.status())) {
                        throw new BizException(CommonErrorCode.CONCURRENT_CONFLICT);
                    }
                }
                return null;
            });
        } else if (!CoachConstants.ST_IN_PROGRESS.equals(session.status())) {
            throw new BizException(TalentErrorCode.COACH_SESSION_STATE_INVALID, "当前会话状态不允许开始（仅 READY / IN_PROGRESS 可进入）");
        }
        return buildSessionView(requireSessionInTenant(ctx.companyId(), sessionId));
    }

    public Map<String, Object> getSession(long sessionId) {
        TalentContext ctx = accessGuard.requireAny(TalentPermissionCatalog.COACH_VIEW_SELF,
                TalentPermissionCatalog.COACH_PRACTICE, TalentPermissionCatalog.COACH_REVIEW_ORG,
                TalentPermissionCatalog.COACH_REVIEW_ALL);
        CoachSessionRow session = requireSessionInTenant(ctx.companyId(), sessionId);
        requireSessionReadAccess(ctx, session);
        return buildSessionView(session);
    }

    // ==================================================================
    // 语音转写
    // ==================================================================

    public Map<String, Object> transcribe(long sessionId, MultipartFile file) {
        TalentContext ctx = accessGuard.require(TalentPermissionCatalog.COACH_PRACTICE);
        CoachSessionRow session = requireSessionInTenant(ctx.companyId(), sessionId);
        requireOwner(session, ctx.userId());

        if (file == null) {
            throw new BizException(CommonErrorCode.PARAM_MISSING, "缺少必填参数: file");
        }
        long maxBytes = props.getMaxAudioBytes() > 0 ? props.getMaxAudioBytes() : 5L * 1024 * 1024;
        if (file.getSize() > maxBytes) {
            throw new BizException(CoachConstants.CODE_FILE_TOO_LARGE, "录音文件大小超出限制（最大 5MB）");
        }
        String original = file.getOriginalFilename() == null ? "" : file.getOriginalFilename().trim();
        if (!"wav".equals(extensionOf(original))) {
            throw new BizException(CommonErrorCode.FILE_TYPE_NOT_ALLOWED, "录音文件仅支持 WAV 格式");
        }
        byte[] bytes;
        try {
            bytes = file.getBytes();
        } catch (IOException ex) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "读取录音文件失败");
        }
        if (bytes.length == 0) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "录音文件内容为空");
        }
        if (bytes.length > maxBytes) {
            throw new BizException(CoachConstants.CODE_FILE_TOO_LARGE, "录音文件大小超出限制（最大 5MB）");
        }
        if (!isWavHeader(bytes)) {
            throw new BizException(CommonErrorCode.FILE_TYPE_NOT_ALLOWED, "录音文件不是有效的 WAV（RIFF/WAVE）文件");
        }
        Long durationMs = wavDurationMs(bytes);
        if (durationMs != null && durationMs > CoachConstants.MAX_AUDIO_DURATION_MS) {
            throw new BizException(CoachConstants.CODE_FILE_TOO_LARGE, "录音时长超出限制（最长 120 秒）");
        }

        String audioKey = CoachConstants.AUDIO_KEY_PREFIX + sessionId + "/" + UUID.randomUUID().toString() + ".wav";
        try {
            s3.put(audioKey, bytes, "audio/wav");
        } catch (RuntimeException ex) {
            log.warn("对练录音上传 S3 失败 sessionId={} type={}", sessionId, ex.getClass().getSimpleName());
            throw new BizException(CoachConstants.CODE_FILE_UPLOAD_FAILED, "录音文件存储失败，请重试或改用文字输入");
        }

        CoachAiClient.AsrResult asr;
        try {
            asr = aiClient.asr(bytes, "question.wav");
        } catch (Exception ex) {
            log.warn("对练 ASR 转写失败 sessionId={} type={}（不推进轮次）", sessionId, ex.getClass().getSimpleName());
            throw new BizException(CommonErrorCode.ASR_FAILED, "语音识别失败，请重试录音或改用文字输入提问");
        }
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("audioKey", audioKey);
        data.put("rawAsrText", asr.text());
        data.put("durationMs", durationMs != null ? durationMs : asr.durationMs());
        return data;
    }

    // ==================================================================
    // 对练单轮（核心时序）
    // ==================================================================

    public Map<String, Object> submitTurn(long sessionId, Map<String, Object> body) {
        TalentContext ctx = accessGuard.requireAny(TalentPermissionCatalog.COACH_PRACTICE,
                TalentPermissionCatalog.COACH_VIEW_SELF);
        Map<String, Object> safeBody = body == null ? Map.of() : body;
        CoachSessionRow session = requireSessionInTenant(ctx.companyId(), sessionId);
        requireOwner(session, ctx.userId());

        String clientTurnId = JsonSupport.textOrNull(safeBody.get("clientTurnId"));
        if (clientTurnId == null || clientTurnId.isBlank()) {
            throw new BizException(CommonErrorCode.PARAM_MISSING, "clientTurnId 不能为空（请生成 UUID 传入）");
        }
        clientTurnId = clientTurnId.trim();
        if (clientTurnId.length() > 64) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "clientTurnId 长度不能超过 64 字符");
        }

        Map<String, Object> doc = docRepo.findOrInitDoc(sessionId, ctx.companyId(), ctx.userId());
        // 1) 幂等优先：已存在 clientTurnId 直接返回已存轮次（不调 AI、不加 turn_count）
        Map<String, Object> existingTurn = CoachSessionDocRepository.findTurnByClientTurnId(doc, clientTurnId);
        if (existingTurn != null) {
            CoachSessionRow fresh = repo.findSession(ctx.companyId(), sessionId);
            return turnResponse(fresh != null ? fresh : session, existingTurn, null, true);
        }

        // 状态与轮数校验
        if (!CoachConstants.ST_READY.equals(session.status()) && !CoachConstants.ST_IN_PROGRESS.equals(session.status())) {
            throw new BizException(TalentErrorCode.COACH_SESSION_STATE_INVALID, "当前状态不允许发送对练轮次（仅 READY / IN_PROGRESS 可提问）");
        }
        Map<String, Object> scenarioSnapshot = JsonSupport.parseMap(session.scenarioSnapshotJson());
        int maxTurns = intOrDefault(scenarioSnapshot.get("maxTurns"), 24);
        int currentTurnCount = session.turnCount() == null ? 0 : session.turnCount();
        if (currentTurnCount >= maxTurns) {
            throw new BizException(CommonErrorCode.INVALID_STATE_TRANSITION, "已达到本场最大提问轮数上限（" + maxTurns + " 轮）");
        }
        Integer expectedTurnCountParam = JsonSupport.intOrNull(safeBody.get("expectedTurnCount"));
        if (expectedTurnCountParam != null && expectedTurnCountParam != currentTurnCount) {
            throw new BizException(TalentErrorCode.COACH_TURN_CONFLICT, "轮次计数不一致（当前 " + currentTurnCount + " 轮），请刷新会话后重试");
        }

        String text = JsonSupport.textOrDefault(safeBody.get("text"), null);
        if (text == null || text.isBlank()) {
            text = JsonSupport.textOrNull(safeBody.get("question"));
        }
        if (text == null || text.isBlank()) {
            throw new BizException(CommonErrorCode.PARAM_MISSING, "提问文本 text 不能为空");
        }
        text = text.trim();
        if (text.length() > CoachConstants.MAX_QUESTION_CHARS) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "单次提问过长（超过 2000 字），请拆分为多个焦点分轮提问");
        }

        String inputChannel = "VOICE".equalsIgnoreCase(textOrNull(safeBody.get("channel"))) ? "VOICE" : "TEXT";
        String rawAsrText = textOrNull(safeBody.get("rawAsrText"));
        if (rawAsrText != null && !rawAsrText.isBlank()) {
            inputChannel = "VOICE";
        } else if (rawAsrText != null) {
            rawAsrText = null;
        }
        String audioKey = textOrNull(safeBody.get("audioKey"));
        if (audioKey != null) {
            audioKey = audioKey.trim();
            if (audioKey.isEmpty()) {
                audioKey = null;
            }
        }
        if (audioKey != null && !isValidSessionKey(sessionId, audioKey, false)) {
            throw new BizException(TalentErrorCode.COACH_AUDIO_INVALID);
        }

        Map<String, Object> personaSnapshot = JsonSupport.parseMap(session.candidatePersonaSnapshotJson());
        List<Map<String, Object>> hiddenLayers = JsonSupport.asListOfMaps(personaSnapshot.get("hiddenLayers"));
        List<Map<String, Object>> publicFacts = JsonSupport.asListOfMaps(personaSnapshot.get("publicFacts"));
        List<Map<String, Object>> concerns = JsonSupport.asListOfMaps(personaSnapshot.get("attractionConcerns"));

        // 2) 触发词解锁 + 合规检测
        Map<String, List<Pattern>> extraTriggerPatterns = loadExtraStarPatterns(ctx.companyId(), session.kbPackageId());
        List<String> ruleTags = ruleEngine.matchTriggerTags(text, extraTriggerPatterns);
        List<String> starStageHits = ruleEngine.starStageHitsFromTags(ruleTags);
        List<Map<String, Object>> newlyUnlocked = ruleEngine.findNewlyUnlockedLayers(hiddenLayers,
                CoachSessionDocRepository.unlockedFactKeysOf(doc), ruleTags);

        List<String> userSensitiveWords = getUserSensitiveWords();
        List<String> forbiddenPromises = loadForbiddenPromises(ctx.companyId(), session.kbPackageId());
        CoachRuleEngine.ComplianceResult compliance = ruleEngine.detectCompliance(text, userSensitiveWords, forbiddenPromises);

        Set<String> previousUnlocked = CoachSessionDocRepository.unlockedFactKeysOf(doc);
        Set<String> unlockedSet = ruleEngine.mergeUnlockedFactKeys(previousUnlocked, hiddenLayers, newlyUnlocked);
        Set<String> unlockedFactKeysForResponse = new LinkedHashSet<>(unlockedSet);

        // 3) 物理裁剪 unlockedLayers（只含已解锁 factKey 的 {factKey, triggerTags, layerText}）+ 知识检索
        List<Map<String, Object>> unlockedLayers = ruleEngine.unlockedLayersForAi(hiddenLayers, unlockedSet);
        KnowledgeBundle kb = searchKnowledge(ctx.companyId(), session.kbPackageId(), text,
                JsonSupport.textOrDefault(scenarioSnapshot.get("jobFamily"), null));

        Set<String> publicFactKeys = new LinkedHashSet<>();
        for (Map<String, Object> f : publicFacts) {
            String fk = textOrNull(f.get("factKey"));
            if (fk != null) {
                publicFactKeys.add(fk);
            }
        }

        String positionTitle = JsonSupport.textOrDefault(scenarioSnapshot.get("positionTitle"),
                repo.findPositionTitle(ctx.companyId(), JsonSupport.longOrNull(scenarioSnapshot.get("positionId"))));

        Map<String, Object> turn;
        if (props.isOfflineRuleMode()) {
            turn = buildOfflineTurn(sessionId, currentTurnCount + 1, clientTurnId, inputChannel, text, rawAsrText,
                    audioKey, ruleTags, starStageHits, compliance, newlyUnlocked, concerns, scenarioSnapshot, currentTurnCount);
        } else {
            // 4) 事务外调 AI /api/ai/coach/turn（45s 超时）——任何失败抛 44005，不落轮次
            Map<String, Object> aiReq = new LinkedHashMap<>();
            aiReq.put("traceId", TraceContext.currentOrCreate());
            aiReq.put("sessionId", sessionId);
            aiReq.put("jobFamily", JsonSupport.textOrDefault(scenarioSnapshot.get("jobFamily"), "投行"));
            aiReq.put("positionTitle", positionTitle == null ? "岗位候选人" : positionTitle);
            aiReq.put("kbPackageId", session.kbPackageId());
            aiReq.put("sanitizedResume", JsonSupport.parseMap(session.resumeSnapshotJson()));
            aiReq.put("persona", JsonSupport.textOrDefault(personaSnapshot.get("persona"),
                    personaStyleText(JsonSupport.textOrDefault(scenarioSnapshot.get("candidateStyle"), "CONCISE"))));
            aiReq.put("publicFacts", publicFacts);
            aiReq.put("unlockedLayers", unlockedLayers);
            aiReq.put("unlockedFactKeys", new ArrayList<>(unlockedSet));
            aiReq.put("revealedFactKeys", new ArrayList<>(CoachSessionDocRepository.revealedFactKeysOf(doc)));
            aiReq.put("history", buildHistory(doc));
            aiReq.put("currentQuestion", text);
            aiReq.put("candidateConcerns", concerns);
            aiReq.put("knowledgeSnippets", kb.snippets());
            aiReq.put("retrievalModeHint", kb.retrievalModeHint());

            com.fasterxml.jackson.databind.JsonNode aiResp;
            try {
                aiResp = aiClient.coachTurn(aiReq);
            } catch (Exception ex) {
                log.warn("AI coach/turn 调用失败 sessionId={} turnNo={} type={}（本轮不落库，保留重发）",
                        sessionId, currentTurnCount + 1, ex.getClass().getSimpleName());
                throw new BizException(TalentErrorCode.COACH_CANDIDATE_REPLY_FAILED);
            }

            String answerText = aiResp.path("answerText").asText("").trim();
            if (answerText.isEmpty() || answerText.length() > 1200) {
                throw new BizException(TalentErrorCode.COACH_CANDIDATE_REPLY_FAILED);
            }
            String candidateQuestion = null;
            if (aiResp.hasNonNull("candidateQuestion") && aiResp.get("candidateQuestion").isTextual()) {
                String q = aiResp.get("candidateQuestion").asText().trim();
                candidateQuestion = q.isEmpty() ? null : q;
            }
            Set<String> allowedFactKeys = new LinkedHashSet<>(unlockedSet);
            allowedFactKeys.addAll(publicFactKeys);
            List<String> usedFactKeys = new ArrayList<>();
            if (aiResp.path("usedFactKeys").isArray()) {
                for (com.fasterxml.jackson.databind.JsonNode n : aiResp.path("usedFactKeys")) {
                    String fk = n.asText(null);
                    if (fk != null && allowedFactKeys.contains(fk) && !usedFactKeys.contains(fk)) {
                        usedFactKeys.add(fk);
                    }
                }
            }
            List<String> intentTags = new ArrayList<>();
            if (aiResp.path("intentTags").isArray()) {
                for (com.fasterxml.jackson.databind.JsonNode n : aiResp.path("intentTags")) {
                    if (n.isTextual()) {
                        intentTags.add(n.asText());
                    }
                }
            }

            turn = baseTurnMap(sessionId, currentTurnCount + 1, clientTurnId,
                    inputChannel, text, rawAsrText, audioKey, ruleTags, starStageHits, compliance);
            turn.put("candidateText", answerText);
            turn.put("candidateQuestion", candidateQuestion);
            turn.put("ttsAvailable", !answerText.isBlank());
            turn.put("usedFactKeys", usedFactKeys);
            turn.put("responseSource", "LLM");
            turn.put("intentTags", intentTags);
            turn.put("retrievalMode", aiResp.path("retrievalMode").asText(kb.retrievalModeHint()));
            if (aiResp.get("guardReport") != null && aiResp.get("guardReport").isObject()) {
                turn.put("guardReport", JsonSupport.asMap(JsonSupport.fromTree(aiResp.get("guardReport"))));
            }
        }

        // 5) 原子持久化：PG 短事务 CAS + Mongo 单文档 CAS（同事务回滚保障）
        Set<String> revealedSet = new LinkedHashSet<>(CoachSessionDocRepository.revealedFactKeysOf(doc));
        for (String fk : JsonSupport.toStringList(turn.get("usedFactKeys"))) {
            revealedSet.add(fk);
        }
        Set<String> finalUnlocked = new LinkedHashSet<>(unlockedSet);
        for (String fk : JsonSupport.toStringList(turn.get("usedFactKeys"))) {
            finalUnlocked.add(fk);
        }

        List<Map<String, Object>> allTurns = new ArrayList<>(CoachSessionDocRepository.turnsOf(doc));
        allTurns.add(turn);
        Map<String, Object> ruleMetrics = ruleEngine.computeRuleMetrics(allTurns, 10, 10);

        boolean reachedMax = (currentTurnCount + 1) >= maxTurns;
        String reportToken = reachedMax ? UUID.randomUUID().toString() : null;
        final Map<String, Object> turnToSave = turn;
        final List<String> unlockedList = new ArrayList<>(finalUnlocked);
        final List<String> revealedList = new ArrayList<>(revealedSet);
        final String ruleMetricsJson = JsonSupport.toJson(ruleMetrics);

        transactionTemplate.execute(st -> {
            int pgUpdated = repo.casApplyTurn(sessionId, currentTurnCount, session.version(), reachedMax,
                    reportToken, ruleMetricsJson);
            if (pgUpdated != 1) {
                throw new BizException(TalentErrorCode.COACH_TURN_CONFLICT);
            }
            boolean mongoOk = docRepo.appendTurnCas(sessionId, currentTurnCount, turnToSave, unlockedList, revealedList);
            if (!mongoOk) {
                // 抛异常使 PG 短事务回滚，Mongo 单文档 CAS 本身未写入，前端可用同 clientTurnId 重发
                throw new BizException(TalentErrorCode.COACH_TURN_CONFLICT);
            }
            return null;
        });

        // 6) 提交后处理自动结束与报告触发
        if (reachedMax) {
            if (props.isOfflineRuleMode()) {
                internalService.completeWithOfflineReport(sessionId, reportToken);
            } else {
                eventPublisher.publishCompleted(sessionId, reportToken);
            }
        }
        CoachSessionRow after = requireSessionInTenant(ctx.companyId(), sessionId);
        String ruleHint = buildRuleHint(session.mode(), compliance, allTurns);
        return turnResponse(after, turnToSave, ruleHint, false);
    }

    // ==================================================================
    // TTS / 音频下载
    // ==================================================================

    public byte[] tts(long sessionId, Map<String, Object> body) {
        TalentContext ctx = accessGuard.requireAny(TalentPermissionCatalog.COACH_PRACTICE,
                TalentPermissionCatalog.COACH_VIEW_SELF, TalentPermissionCatalog.COACH_REVIEW_ORG,
                TalentPermissionCatalog.COACH_REVIEW_ALL);
        CoachSessionRow session = requireSessionInTenant(ctx.companyId(), sessionId);
        requireSessionReadAccess(ctx, session);

        Integer turnNo = body == null ? null : JsonSupport.intOrNull(body.get("turnNo"));
        if (turnNo == null) {
            throw new BizException(CommonErrorCode.PARAM_MISSING, "turnNo 不能为空");
        }
        Map<String, Object> doc = docRepo.findOrInitDoc(sessionId, ctx.companyId(), session.interviewerUserId());
        Map<String, Object> turn = CoachSessionDocRepository.findTurnByTurnNo(doc, turnNo);
        if (turn == null) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "未找到指定轮次的对练记录");
        }
        String text = textOrNull(turn.get("candidateText"));
        if (text == null || text.isBlank()) {
            throw new BizException(CoachConstants.CODE_TTS_FAILED, "该轮没有可朗读的候选人回答文本");
        }
        if (props.isOfflineRuleMode()) {
            throw new BizException(CoachConstants.CODE_TTS_FAILED, "离线规则模式未启用语音合成服务，请直接阅读文字回答");
        }

        String voiceId = body.get("voiceId") == null ? "stella" : String.valueOf(body.get("voiceId"));
        String cacheKey = CoachConstants.TTS_KEY_PREFIX + sessionId + "/" + turnNo + ".wav";
        try {
            byte[] cached = s3.get(cacheKey);
            if (cached != null && cached.length > 0) {
                return cached;
            }
        } catch (RuntimeException ignored) {
            // 缓存未命中或读取异常 → 调 AI TTS 合成
        }

        byte[] wav;
        try {
            wav = aiClient.tts(text, voiceId);
        } catch (Exception ex) {
            log.warn("AI TTS 合成失败 sessionId={} turnNo={} type={}", sessionId, turnNo, ex.getClass().getSimpleName());
            throw new BizException(CoachConstants.CODE_TTS_FAILED, "语音合成服务暂不可用，请稍后重试或直接阅读文字");
        }
        try {
            s3.put(cacheKey, wav, "audio/wav");
        } catch (RuntimeException ex) {
            log.warn("TTS 缓存写入 S3 失败（忽略，不影响本次返回） sessionId={} turnNo={}", sessionId, turnNo);
        }
        return wav;
    }

    public AudioPayload audio(long sessionId, String key, String kind) {
        TalentContext ctx = accessGuard.requireAny(TalentPermissionCatalog.COACH_VIEW_SELF,
                TalentPermissionCatalog.COACH_PRACTICE, TalentPermissionCatalog.COACH_REVIEW_ORG,
                TalentPermissionCatalog.COACH_REVIEW_ALL);
        CoachSessionRow session = requireSessionInTenant(ctx.companyId(), sessionId);
        requireSessionReadAccess(ctx, session);

        if (!isValidSessionKey(sessionId, key, true)) {
            throw new BizException(TalentErrorCode.COACH_AUDIO_INVALID);
        }
        byte[] data;
        try {
            data = s3.get(key);
        } catch (RuntimeException ex) {
            log.warn("读取对练音频失败 sessionId={} type={}", sessionId, ex.getClass().getSimpleName());
            throw new BizException(TalentErrorCode.COACH_AUDIO_INVALID, "音频文件不存在或读取失败");
        }
        if (data == null || data.length == 0) {
            throw new BizException(TalentErrorCode.COACH_AUDIO_INVALID, "音频文件内容为空或已被清理");
        }
        String contentType = key.toLowerCase(Locale.ROOT).endsWith(".wav") ? "audio/wav" : "application/octet-stream";
        return new AudioPayload(contentType, data);
    }

    public record AudioPayload(String contentType, byte[] data) {
    }

    // ==================================================================
    // finish / abort / retry / resume
    // ==================================================================

    public Map<String, Object> finish(long sessionId, Map<String, Object> body) {
        TalentContext ctx = accessGuard.requireAny(TalentPermissionCatalog.COACH_PRACTICE,
                TalentPermissionCatalog.COACH_VIEW_SELF);
        CoachSessionRow session = requireSessionInTenant(ctx.companyId(), sessionId);
        requireOwner(session, ctx.userId());

        // 重复点击幂等：已在生成中或已完成直接返回当前状态，不覆盖 token / 报告
        if (CoachConstants.ST_GENERATING_REPORT.equals(session.status())
                || CoachConstants.ST_COMPLETED.equals(session.status())) {
            return statusView(session);
        }
        if (!CoachConstants.ST_READY.equals(session.status()) && !CoachConstants.ST_IN_PROGRESS.equals(session.status())) {
            throw new BizException(TalentErrorCode.COACH_SESSION_STATE_INVALID, "当前会话状态不允许结束并生成报告");
        }
        int turnCount = session.turnCount() == null ? 0 : session.turnCount();
        if (turnCount < 2) {
            throw new BizException(TalentErrorCode.COACH_TURNS_INSUFFICIENT);
        }
        Long expectedVersion = JsonSupport.longOrNull(body == null ? null : body.get("expectedVersion"));
        if (expectedVersion != null && expectedVersion != session.version()) {
            throw new BizException(CommonErrorCode.CONCURRENT_CONFLICT, "会话版本已变化，请刷新后重试");
        }

        String token = UUID.randomUUID().toString();
        Boolean started = transactionTemplate.execute(st -> {
            int n = repo.casBeginReport(sessionId, expectedVersion != null ? expectedVersion : session.version(), token);
            if (n != 1) {
                return false;
            }
            auditService.record(ctx.companyId(), ctx.userId(), "USER", "COACH_SESSION_FINISHED",
                    "COACH_SESSION", String.valueOf(sessionId),
                    "结束对练并发起报告生成 sessionId=" + sessionId + " turnCount=" + turnCount, null);
            return true;
        });
        if (!Boolean.TRUE.equals(started)) {
            CoachSessionRow now = requireSessionInTenant(ctx.companyId(), sessionId);
            if (CoachConstants.ST_GENERATING_REPORT.equals(now.status()) || CoachConstants.ST_COMPLETED.equals(now.status())) {
                return statusView(now);
            }
            throw new BizException(CommonErrorCode.CONCURRENT_CONFLICT);
        }

        if (props.isOfflineRuleMode()) {
            internalService.completeWithOfflineReport(sessionId, token);
            return statusView(requireSessionInTenant(ctx.companyId(), sessionId));
        }
        // 事务提交后发送 Kafka（Hub 消费后拉 eval-input、调 AI evaluate、回写 report-result）
        eventPublisher.publishCompleted(sessionId, token);
        return statusView(requireSessionInTenant(ctx.companyId(), sessionId));
    }

    public Map<String, Object> abort(long sessionId, Map<String, Object> body) {
        TalentContext ctx = accessGuard.requireAny(TalentPermissionCatalog.COACH_PRACTICE,
                TalentPermissionCatalog.COACH_VIEW_SELF);
        CoachSessionRow session = requireSessionInTenant(ctx.companyId(), sessionId);
        requireOwner(session, ctx.userId());

        if (CoachConstants.ST_ABORTED.equals(session.status())) {
            return statusView(session);
        }
        if (CoachConstants.ST_COMPLETED.equals(session.status())) {
            throw new BizException(TalentErrorCode.COACH_SESSION_STATE_INVALID, "已完成评分的会话不能放弃，可前往报告页复盘");
        }
        Long expectedVersion = JsonSupport.longOrNull(body == null ? null : body.get("expectedVersion"));
        if (expectedVersion != null && expectedVersion != session.version()) {
            throw new BizException(CommonErrorCode.CONCURRENT_CONFLICT, "会话版本已变化，请刷新后重试");
        }
        Boolean ok = transactionTemplate.execute(st -> {
            int n = repo.casAbort(sessionId, expectedVersion != null ? expectedVersion : session.version());
            if (n != 1) {
                return false;
            }
            auditService.record(ctx.companyId(), ctx.userId(), "USER", "COACH_SESSION_ABORTED",
                    "COACH_SESSION", String.valueOf(sessionId),
                    "放弃对练 sessionId=" + sessionId + " turnCount=" + session.turnCount(), null);
            return true;
        });
        if (!Boolean.TRUE.equals(ok)) {
            CoachSessionRow now = requireSessionInTenant(ctx.companyId(), sessionId);
            if (CoachConstants.ST_ABORTED.equals(now.status())) {
                return statusView(now);
            }
            throw new BizException(TalentErrorCode.COACH_SESSION_STATE_INVALID);
        }
        return statusView(requireSessionInTenant(ctx.companyId(), sessionId));
    }

    public Map<String, Object> retryReport(long sessionId) {
        TalentContext ctx = accessGuard.requireAny(TalentPermissionCatalog.COACH_PRACTICE,
                TalentPermissionCatalog.COACH_VIEW_SELF);
        CoachSessionRow session = requireSessionInTenant(ctx.companyId(), sessionId);
        requireOwner(session, ctx.userId());

        if (CoachConstants.ST_GENERATING_REPORT.equals(session.status())) {
            return statusView(session);
        }
        if (!CoachConstants.ST_REPORT_FAILED.equals(session.status())) {
            throw new BizException(TalentErrorCode.COACH_SESSION_STATE_INVALID,
                    CoachConstants.ST_COMPLETED.equals(session.status())
                            ? "报告已生成完成，不可重复覆盖生成" : "仅报告生成失败（REPORT_FAILED）状态可重新生成报告");
        }
        int turnCount = session.turnCount() == null ? 0 : session.turnCount();
        if (turnCount < 2) {
            throw new BizException(TalentErrorCode.COACH_TURNS_INSUFFICIENT);
        }
        String token = UUID.randomUUID().toString();
        Boolean ok = transactionTemplate.execute(st -> {
            int n = repo.casRetryReport(sessionId, token);
            if (n != 1) {
                return false;
            }
            auditService.record(ctx.companyId(), ctx.userId(), "USER", "COACH_REPORT_RETRY",
                    "COACH_SESSION", String.valueOf(sessionId),
                    "重试生成对练报告 sessionId=" + sessionId, null);
            return true;
        });
        if (!Boolean.TRUE.equals(ok)) {
            CoachSessionRow now = requireSessionInTenant(ctx.companyId(), sessionId);
            if (CoachConstants.ST_GENERATING_REPORT.equals(now.status())) {
                return statusView(now);
            }
            throw new BizException(CommonErrorCode.CONCURRENT_CONFLICT);
        }
        if (props.isOfflineRuleMode()) {
            internalService.completeWithOfflineReport(sessionId, token);
            return statusView(requireSessionInTenant(ctx.companyId(), sessionId));
        }
        eventPublisher.publishCompleted(sessionId, token);
        return statusView(requireSessionInTenant(ctx.companyId(), sessionId));
    }

    public Map<String, Object> resumeReport(long sessionId, Map<String, Object> body) {
        TalentContext ctx = accessGuard.requireAny(TalentPermissionCatalog.COACH_PRACTICE,
                TalentPermissionCatalog.COACH_VIEW_SELF);
        CoachSessionRow session = requireSessionInTenant(ctx.companyId(), sessionId);
        requireOwner(session, ctx.userId());

        if (!CoachConstants.ST_REPORT_FAILED.equals(session.status())) {
            throw new BizException(TalentErrorCode.COACH_SESSION_STATE_INVALID, "仅报告生成失败（REPORT_FAILED）状态可返回继续对练");
        }
        Long expectedVersion = JsonSupport.longOrNull(body == null ? null : body.get("expectedVersion"));
        if (expectedVersion != null && expectedVersion != session.version()) {
            throw new BizException(CommonErrorCode.CONCURRENT_CONFLICT, "会话版本已变化，请刷新后重试");
        }
        Boolean ok = transactionTemplate.execute(st -> {
            int n = repo.casResumeReport(sessionId, expectedVersion != null ? expectedVersion : session.version());
            if (n != 1) {
                return false;
            }
            auditService.record(ctx.companyId(), ctx.userId(), "USER", "COACH_REPORT_RESUME",
                    "COACH_SESSION", String.valueOf(sessionId),
                    "报告失败后返回继续对练（保留轮次） sessionId=" + sessionId + " turnCount=" + session.turnCount(), null);
            return true;
        });
        if (!Boolean.TRUE.equals(ok)) {
            throw new BizException(CommonErrorCode.CONCURRENT_CONFLICT);
        }
        // 保留轮次与 active_report_token 已清空/状态已切换，迟到旧 token 回写将被拒绝
        return statusView(requireSessionInTenant(ctx.companyId(), sessionId));
    }

    // ==================================================================
    // 报告与人工复核
    // ==================================================================

    public Map<String, Object> getReport(long sessionId) {
        TalentContext ctx = accessGuard.requireAny(TalentPermissionCatalog.COACH_VIEW_SELF,
                TalentPermissionCatalog.COACH_PRACTICE, TalentPermissionCatalog.COACH_REVIEW_ORG,
                TalentPermissionCatalog.COACH_REVIEW_ALL);
        CoachSessionRow session = requireSessionInTenant(ctx.companyId(), sessionId);
        requireSessionReadAccess(ctx, session);

        boolean done = "DONE".equals(session.reportStatus()) && session.reportJson() != null;
        Map<String, Object> report = done ? JsonSupport.parseMap(session.reportJson()) : null;

        Object dimensionScores = List.of();
        if (done && session.dimensionScoresJson() != null && !session.dimensionScoresJson().isBlank()) {
            dimensionScores = JsonSupport.parseList(session.dimensionScoresJson());
        } else if (done && report != null && report.get("dimensionScores") instanceof List<?>) {
            dimensionScores = report.get("dimensionScores");
        }

        Map<String, Object> ruleMetrics = session.ruleMetricsJson() != null
                ? JsonSupport.parseMap(session.ruleMetricsJson()) : new LinkedHashMap<>();
        Map<String, Object> guardReport = session.guardReportJson() != null
                ? JsonSupport.parseMap(session.guardReportJson()) : null;

        Map<String, Object> doc = docRepo.findOrInitDoc(sessionId, session.companyId(), session.interviewerUserId());
        Set<String> unlockedSet = CoachSessionDocRepository.unlockedFactKeysOf(doc);
        Map<String, Object> persona = JsonSupport.parseMap(session.candidatePersonaSnapshotJson());
        List<Map<String, Object>> hiddenLayers = JsonSupport.asListOfMaps(persona.get("hiddenLayers"));
        // COMPLETED 后允许复盘查看 layerText；未 COMPLETED 绝不返回任何 layerText 字段
        boolean allowLayerText = CoachConstants.ST_COMPLETED.equals(session.status());
        List<Map<String, Object>> revealedPlaybook = ruleEngine.revealedPlaybook(hiddenLayers, unlockedSet,
                CoachSessionDocRepository.turnsOf(doc), allowLayerText);

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("sessionId", session.id());
        data.put("id", session.id());
        data.put("status", session.status());
        data.put("reportStatus", session.reportStatus());
        data.put("overallScore", done ? session.overallScore() : null);
        data.put("dimensionScores", dimensionScores);
        data.put("report", report);
        data.put("ruleMetrics", ruleMetrics);
        data.put("guardReport", guardReport);
        data.put("reviews", repo.listReviews(sessionId));
        data.put("revealedPlaybook", revealedPlaybook);
        data.put("boundaryNotice", CoachConstants.BOUNDARY_NOTICE);
        data.put("model", session.aiModel());
        data.put("promptVersion", session.promptVersion());
        data.put("traceId", session.traceId());
        data.put("errorMessage", session.errorMessage());
        data.put("permissionNotice", CoachConstants.PERMISSION_NOTICE);
        Map<String, Object> modelMeta = new LinkedHashMap<>();
        modelMeta.put("model", session.aiModel());
        modelMeta.put("promptVersion", session.promptVersion());
        modelMeta.put("traceId", session.traceId());
        data.put("modelMeta", modelMeta);
        return data;
    }

    public Map<String, Object> addReview(long sessionId, Map<String, Object> body) {
        TalentContext ctx = accessGuard.require(TalentPermissionCatalog.COACH_REVIEW_FEEDBACK);
        Map<String, Object> safeBody = body == null ? Map.of() : body;
        CoachSessionRow session = requireSessionInTenant(ctx.companyId(), sessionId);

        if (!ctx.allCompanyScope() && session.orgId() != null && !ctx.canAccessOrg(session.orgId())) {
            throw new BizException(CommonErrorCode.FORBIDDEN, "超出复核权限的数据范围");
        }
        if (!"DONE".equals(session.reportStatus()) || !CoachConstants.ST_COMPLETED.equals(session.status())) {
            throw new BizException(TalentErrorCode.COACH_REPORT_NOT_READY, "仅已生成完成（DONE）的报告可添加人工复核");
        }

        String scope = JsonSupport.textOrDefault(safeBody.get("reviewScope"), "OVERALL").toUpperCase(Locale.ROOT);
        if (!scope.equals("OVERALL") && !scope.equals("DIMENSION")) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "reviewScope 须为 OVERALL 或 DIMENSION");
        }
        String dimensionCode = null;
        if ("DIMENSION".equals(scope)) {
            dimensionCode = textOrNull(safeBody.get("dimensionCode"));
            if (dimensionCode == null || dimensionCode.isBlank()) {
                throw new BizException(CommonErrorCode.PARAM_MISSING, "按维度复核时 dimensionCode 不能为空");
            }
            dimensionCode = dimensionCode.trim();
            if (!CoachConstants.DIMENSION_CODES.contains(dimensionCode)) {
                throw new BizException(CommonErrorCode.PARAM_INVALID, "dimensionCode 不属于 5 个固定反馈维度");
            }
        }

        BigDecimal reviewScore = null;
        Object scoreObj = safeBody.get("reviewScore");
        if (scoreObj != null && !(scoreObj instanceof String s && s.isBlank())) {
            if (!(scoreObj instanceof Number) && !(scoreObj instanceof String)) {
                throw new BizException(CommonErrorCode.PARAM_INVALID, "reviewScore 必须为数字");
            }
            try {
                reviewScore = new BigDecimal(String.valueOf(scoreObj).trim()).setScale(1, java.math.RoundingMode.HALF_UP);
            } catch (NumberFormatException ex) {
                throw new BizException(CommonErrorCode.PARAM_INVALID, "reviewScore 必须为数字");
            }
            if (reviewScore.compareTo(BigDecimal.ZERO) < 0 || reviewScore.compareTo(new BigDecimal("100")) > 0) {
                throw new BizException(CommonErrorCode.PARAM_INVALID, "reviewScore 须在 0–100 分之间");
            }
        }

        String comment = textOrNull(safeBody.get("comment"));
        if (comment == null || comment.isBlank()) {
            throw new BizException(CommonErrorCode.PARAM_MISSING, "复核意见 comment 不能为空");
        }
        comment = comment.trim();
        if (comment.length() > 1000) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "复核意见 comment 不能超过 1000 字");
        }

        Long expectedVersion = JsonSupport.longOrNull(safeBody.get("expectedVersion"));
        if (expectedVersion != null && expectedVersion != session.version()) {
            throw new BizException(CommonErrorCode.CONCURRENT_CONFLICT, "会话版本已变化，请刷新后重试");
        }

        BigDecimal originalScore = session.overallScore();
        if (dimensionCode != null && session.dimensionScoresJson() != null) {
            for (Map<String, Object> ds : JsonSupport.parseListOfMaps(session.dimensionScoresJson())) {
                if (dimensionCode.equals(ds.get("dimensionCode"))) {
                    Object val = ds.get("adjustedScore") != null ? ds.get("adjustedScore") : ds.get("rawScore");
                    if (val != null) {
                        originalScore = ruleEngine.toBigDecimal(val);
                    }
                    break;
                }
            }
        }

        final BigDecimal reviewScoreFinal = reviewScore;
        final BigDecimal originalScoreFinal = originalScore;
        final String dimFinal = dimensionCode;
        final String scopeFinal = scope;
        final String commentFinal = comment;
        return transactionTemplate.execute(st -> {
            Map<String, Object> inserted = repo.insertReview(ctx.companyId(), sessionId, ctx.userId(),
                    scopeFinal, dimFinal, originalScoreFinal, reviewScoreFinal, commentFinal);
            // 只追加表 13 与审计，绝不修改 report_json
            auditService.record(ctx.companyId(), ctx.userId(), "USER", "COACH_REPORT_REVIEWED",
                    "COACH_SESSION", String.valueOf(sessionId),
                    "追加人工复核 sessionId=" + sessionId + " scope=" + scopeFinal
                            + (dimFinal != null ? " dim=" + dimFinal : ""), null);
            return inserted;
        });
    }

    // ==================================================================
    // 内部辅助
    // ==================================================================

    private CoachSessionRow requireSessionInTenant(long companyId, long sessionId) {
        CoachSessionRow row = repo.findSession(companyId, sessionId);
        if (row == null) {
            throw new BizException(TalentErrorCode.COACH_SESSION_NOT_FOUND);
        }
        return row;
    }

    private void requireOwner(CoachSessionRow session, long userId) {
        if (session.interviewerUserId() == null || session.interviewerUserId() != userId) {
            throw new BizException(CommonErrorCode.FORBIDDEN, "只能操作本人的对练会话");
        }
    }

    private void requireSessionReadAccess(TalentContext ctx, CoachSessionRow session) {
        if (session.interviewerUserId() != null && session.interviewerUserId() == ctx.userId()) {
            return;
        }
        if (!CoachConstants.ST_COMPLETED.equals(session.status())) {
            throw new BizException(CommonErrorCode.FORBIDDEN, "对练未完成前仅本人可查看，管理者仅可查看已完成报告");
        }
        TalentContext reviewCtx;
        try {
            reviewCtx = accessGuard.requireAny(TalentPermissionCatalog.COACH_REVIEW_ORG,
                    TalentPermissionCatalog.COACH_REVIEW_ALL);
        } catch (BizException ex) {
            throw new BizException(CommonErrorCode.FORBIDDEN, "无权限查看他人对练会话");
        }
        if (!reviewCtx.canAccessOrg(session.orgId())) {
            throw new BizException(CommonErrorCode.FORBIDDEN, "该对练会话超出您的部门管辖范围");
        }
    }

    private Map<String, Object> buildSessionView(CoachSessionRow session) {
        Map<String, Object> scenarioSnapshot = JsonSupport.parseMap(session.scenarioSnapshotJson());
        Map<String, Object> personaSnapshot = JsonSupport.parseMap(session.candidatePersonaSnapshotJson());
        Map<String, Object> resume = JsonSupport.parseMap(session.resumeSnapshotJson());
        // 防御性去除任何可能的隐藏剧本字段
        resume.remove("hiddenLayers");
        resume.remove("hidden_layers");

        Map<String, Object> doc = docRepo.findOrInitDoc(session.id(), session.companyId(), session.interviewerUserId());
        List<Map<String, Object>> mongoTurns = new ArrayList<>(CoachSessionDocRepository.turnsOf(doc));
        mongoTurns.sort(Comparator.comparingInt(t -> {
            Integer n = JsonSupport.intOrNull(t.get("turnNo"));
            return n == null ? Integer.MAX_VALUE : n;
        }));
        List<Map<String, Object>> turnViews = new ArrayList<>();
        for (Map<String, Object> t : mongoTurns) {
            turnViews.add(ruleEngine.turnView(t));
        }
        Set<String> unlockedSet = CoachSessionDocRepository.unlockedFactKeysOf(doc);

        List<String> brief = new ArrayList<>();
        for (Map<String, Object> cp : JsonSupport.asListOfMaps(scenarioSnapshot.get("expectedCheckpoints"))) {
            String label = textOrNull(cp.get("label"));
            if (label != null && !brief.contains(label)) {
                brief.add(label);
            }
        }

        Map<String, Object> v = new LinkedHashMap<>();
        v.put("id", session.id());
        v.put("scenarioId", session.scenarioId());
        v.put("scenarioName", JsonSupport.textOrDefault(scenarioSnapshot.get("name"), "对练场景"));
        v.put("scenarioType", scenarioSnapshot.get("scenarioType"));
        v.put("jobFamily", scenarioSnapshot.get("jobFamily"));
        v.put("candidateLabel", JsonSupport.textOrDefault(personaSnapshot.get("label"), "候选人"));
        v.put("mode", session.mode());
        v.put("status", session.status());
        v.put("reportStatus", session.reportStatus());
        v.put("turnCount", session.turnCount());
        v.put("maxTurns", intOrDefault(scenarioSnapshot.get("maxTurns"), 24));
        v.put("version", session.version());
        v.put("overallScore", session.overallScore());
        v.put("kbPackageId", session.kbPackageId());
        v.put("ruleConfigId", session.ruleConfigId());
        v.put("publicResume", resume);
        v.put("positionTitle", JsonSupport.textOrDefault(scenarioSnapshot.get("positionTitle"), "岗位"));
        v.put("expectedCompetencyBrief", brief);
        v.put("turns", turnViews);
        v.put("unlockedFactKeys", new ArrayList<>(unlockedSet));
        v.put("startedAt", session.startedAt() == null ? null : session.startedAt().toString());
        v.put("completedAt", session.completedAt() == null ? null : session.completedAt().toString());
        v.put("interviewerUserId", session.interviewerUserId());
        v.put("orgId", session.orgId());
        v.put("createdAt", session.createdAt() == null ? null : session.createdAt().toString());
        v.put("boundaryNotice", CoachConstants.BOUNDARY_NOTICE);

        // C01 防剧透：仅 COMPLETED 状态允许附带揭示剧本，进行中一律不返回该字段
        if (CoachConstants.ST_COMPLETED.equals(session.status())) {
            List<Map<String, Object>> playbook = ruleEngine.revealedPlaybook(
                    JsonSupport.asListOfMaps(personaSnapshot.get("hiddenLayers")), unlockedSet, mongoTurns, true);
            v.put("releasedPlaybook", playbook);
            v.put("revealedPlaybook", playbook);
        }
        return v;
    }

    private Map<String, Object> sessionSummary(CoachSessionRow r) {
        Map<String, Object> scenarioSnapshot = JsonSupport.parseMap(r.scenarioSnapshotJson());
        Map<String, Object> persona = JsonSupport.parseMap(r.candidatePersonaSnapshotJson());
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", r.id());
        m.put("scenarioId", r.scenarioId());
        m.put("scenarioName", JsonSupport.textOrDefault(scenarioSnapshot.get("name"), "对练场景"));
        m.put("candidateLabel", JsonSupport.textOrDefault(persona.get("label"), "候选人"));
        m.put("mode", r.mode());
        m.put("status", r.status());
        m.put("reportStatus", r.reportStatus());
        m.put("turnCount", r.turnCount());
        m.put("maxTurns", intOrDefault(scenarioSnapshot.get("maxTurns"), 24));
        m.put("version", r.version());
        m.put("overallScore", r.overallScore());
        m.put("interviewerUserId", r.interviewerUserId());
        m.put("orgId", r.orgId());
        m.put("createdAt", r.createdAt() == null ? null : r.createdAt().toString());
        m.put("startedAt", r.startedAt() == null ? null : r.startedAt().toString());
        m.put("completedAt", r.completedAt() == null ? null : r.completedAt().toString());
        return m;
    }

    private Map<String, Object> statusView(CoachSessionRow r) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", r.id());
        m.put("status", r.status());
        m.put("reportStatus", r.reportStatus());
        m.put("version", r.version());
        m.put("turnCount", r.turnCount());
        if (r.errorMessage() != null) {
            m.put("errorMessage", r.errorMessage());
        }
        return m;
    }

    private Map<String, Object> turnResponse(CoachSessionRow session, Map<String, Object> turn,
                                             String ruleHint, boolean idempotentReplay) {
        int turnCount = session.turnCount() == null ? 0 : session.turnCount();
        int maxTurns = intOrDefault(JsonSupport.parseMap(session.scenarioSnapshotJson()).get("maxTurns"), 24);
        Map<String, Object> turnView = ruleEngine.turnView(turn);
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("turnNo", turn.get("turnNo"));
        data.put("sessionStatus", session.status());
        data.put("status", session.status());
        data.put("reportStatus", session.reportStatus());
        data.put("turnCount", turnCount);
        data.put("maxTurns", maxTurns);
        data.put("remainingTurns", Math.max(0, maxTurns - turnCount));
        data.put("ruleHint", ruleHint);
        data.put("turn", turnView);
        // 契约 §7.2.3 兼容辅助字段
        Map<String, Object> candidate = new LinkedHashMap<>();
        candidate.put("text", turn.get("candidateText"));
        candidate.put("question", turn.get("candidateQuestion"));
        candidate.put("ttsAvailable", turnView.get("ttsAvailable"));
        data.put("candidate", candidate);
        Map<String, Object> ruleSignals = new LinkedHashMap<>();
        ruleSignals.put("starStageHits", JsonSupport.toStringList(turn.get("starStageHits")));
        ruleSignals.put("ruleTags", JsonSupport.toStringList(turn.get("ruleTags")));
        ruleSignals.put("complianceHits", JsonSupport.toStringList(turn.get("complianceHits")));
        ruleSignals.put("suggestedFocusHint", ruleHint);
        data.put("ruleSignals", ruleSignals);
        data.put("idempotentReplay", idempotentReplay);
        return data;
    }

    private Map<String, Object> buildOfflineTurn(long sessionId, int turnNo, String clientTurnId,
                                                 String inputChannel, String text, String rawAsrText,
                                                 String audioKey, List<String> ruleTags, List<String> starStageHits,
                                                 CoachRuleEngine.ComplianceResult compliance,
                                                 List<Map<String, Object>> newlyUnlocked,
                                                 List<Map<String, Object>> concerns,
                                                 Map<String, Object> scenarioSnapshot, int previousTurnCount) {
        String answerText;
        List<String> usedFactKeys = new ArrayList<>();
        List<String> intentTags = new ArrayList<>();
        if (compliance.sensitiveHitCount() > 0) {
            answerText = CoachConstants.OFFLINE_COMPLIANCE_DEFLECT;
            intentTags.add("CLARIFY");
        } else if (!newlyUnlocked.isEmpty()) {
            StringBuilder sb = new StringBuilder();
            for (Map<String, Object> l : newlyUnlocked) {
                String lt = textOrNull(l.get("layerText"));
                if (lt != null && !lt.isBlank()) {
                    if (sb.length() > 0) {
                        sb.append("\n");
                    }
                    sb.append(lt);
                    usedFactKeys.add(String.valueOf(l.get("factKey")));
                }
            }
            answerText = sb.length() > 0 ? sb.toString() : CoachConstants.OFFLINE_BRIDGE_ANSWERS.get(previousTurnCount % 4);
            intentTags.add("DETAIL");
        } else {
            answerText = CoachConstants.OFFLINE_BRIDGE_ANSWERS.get(previousTurnCount % 4);
            intentTags.add("BRIEF");
        }

        String candidateQuestion = null;
        boolean hasAttraction = !concerns.isEmpty()
                || List.of("ATTRACTION_MIXED", "MIXED_FULL").contains(textOrNull(scenarioSnapshot.get("scenarioType")));
        if ((previousTurnCount == 2 || turnNo == 2) && hasAttraction) {
            if (!concerns.isEmpty()) {
                candidateQuestion = JsonSupport.textOrDefault(concerns.get(0).get("questionHint"),
                        concerns.get(0).get("question") != null ? String.valueOf(concerns.get(0).get("question")) : null);
            } else {
                candidateQuestion = "想请教一下，团队对新人的培养带教和项目成长路径是怎么安排的？";
            }
            if (candidateQuestion != null) {
                intentTags.add("ASK_BACK");
            }
        }

        Map<String, Object> turn = baseTurnMap(sessionId, turnNo, clientTurnId,
                inputChannel, text, rawAsrText, audioKey, ruleTags, starStageHits, compliance);
        // 契约 §1.2 离线规则模式：Mongo 该轮 channel="RULE_TEMPLATE"，responseSource="RULE_TEMPLATE"
        turn.put("channel", "RULE_TEMPLATE");
        turn.put("candidateText", answerText);
        turn.put("candidateQuestion", candidateQuestion);
        turn.put("ttsAvailable", !answerText.isBlank());
        turn.put("usedFactKeys", usedFactKeys);
        turn.put("responseSource", "RULE_TEMPLATE");
        turn.put("intentTags", intentTags);
        turn.put("retrievalMode", "OFFLINE_RULE_MODE");
        return turn;
    }

    private Map<String, Object> baseTurnMap(long sessionId, int turnNo, String clientTurnId,
                                            String inputChannel, String text, String rawAsrText,
                                            String audioKey, List<String> ruleTags, List<String> starStageHits,
                                            CoachRuleEngine.ComplianceResult compliance) {
        boolean corrected = rawAsrText != null && !rawAsrText.trim().equals(text);
        String audioOrigin = audioKey != null || "VOICE".equals(inputChannel) ? "RECORDED" : "TEXT";
        Map<String, Object> turn = new LinkedHashMap<>();
        turn.put("turnNo", turnNo);
        turn.put("sessionId", sessionId);
        turn.put("clientTurnId", clientTurnId);
        turn.put("channel", inputChannel);
        turn.put("inputChannel", inputChannel);
        turn.put("text", text);
        turn.put("rawAsrText", rawAsrText);
        turn.put("asrCorrected", corrected);
        turn.put("audioKey", audioKey);
        turn.put("audioOrigin", audioOrigin);
        turn.put("ruleTags", new ArrayList<>(ruleTags));
        turn.put("starStageHits", new ArrayList<>(starStageHits));
        turn.put("complianceHits", new ArrayList<>(compliance.complianceHits()));
        turn.put("sensitiveHitCount", compliance.sensitiveHitCount());
        turn.put("promiseHitCount", compliance.promiseHitCount());
        turn.put("occurredAt", OffsetDateTime.now().toString());
        return turn;
    }

    private String buildRuleHint(String mode,
                                 CoachRuleEngine.ComplianceResult compliance,
                                 List<Map<String, Object>> allTurns) {
        if (!compliance.complianceHits().isEmpty()) {
            return "合规提醒：刚才的提问命中了敏感个人信息或过度承诺风险信号，正式面试中应避免，建议回到岗位能力与项目事实。";
        }
        if (!"GUIDED".equals(mode)) {
            return null;
        }
        Set<String> cumulative = new LinkedHashSet<>();
        for (Map<String, Object> t : allTurns) {
            cumulative.addAll(JsonSupport.toStringList(t.get("starStageHits")));
        }
        if (!cumulative.contains("A")) {
            return "规则提示（不含答案）：可继续追问候选人「你本人具体做了什么」，区分个人分工与团队成果。";
        }
        if (!cumulative.contains("R")) {
            return "规则提示（不含答案）：可继续追问可验证的结果与量化指标口径。";
        }
        return "规则提示：已覆盖个人行动与结果信号，可补充方案取舍原因或结合候选人反问做总结回应。";
    }

    private Map<String, Object> candidateCard(Map<String, Object> row, long companyId) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", row.get("id"));
        m.put("code", row.get("code"));
        m.put("label", row.get("label"));
        m.put("jobFamily", row.get("jobFamily"));
        m.put("positionId", row.get("positionId"));
        m.put("positionTitle", repo.findPositionTitle(companyId, JsonSupport.longOrNull(row.get("positionId"))));
        // 绝不返回 hiddenLayers / hidden_layers / layerText
        Map<String, Object> resume = JsonSupport.asMap(row.get("resumeSnapshot"));
        resume.remove("hiddenLayers");
        resume.remove("hidden_layers");
        m.put("resumeSnapshot", resume);
        m.put("publicFacts", row.get("publicFacts"));
        m.put("attractionConcerns", row.get("attractionConcerns"));
        Object hidden = row.get("hiddenLayers");
        m.put("hiddenLayerCount", hidden instanceof List<?> list ? list.size() : 0);
        return m;
    }

    private List<Map<String, Object>> safeExpectedCheckpoints(Object raw) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> cp : JsonSupport.asListOfMaps(raw)) {
            Map<String, Object> safe = new LinkedHashMap<>();
            safe.put("checkpointCode", cp.get("checkpointCode"));
            safe.put("dimensionCode", cp.get("dimensionCode"));
            safe.put("label", cp.get("label"));
            safe.put("isRequired", cp.get("isRequired"));
            safe.put("itemCode", cp.get("itemCode"));
            out.add(safe);
        }
        return out;
    }

    private List<Map<String, Object>> buildHistory(Map<String, Object> doc) {
        List<Map<String, Object>> turns = CoachSessionDocRepository.turnsOf(doc);
        int from = Math.max(0, turns.size() - 8);
        List<Map<String, Object>> history = new ArrayList<>();
        for (int i = from; i < turns.size(); i++) {
            Map<String, Object> t = turns.get(i);
            String q = textOrNull(t.get("text"));
            String a = textOrNull(t.get("candidateText"));
            if (q != null) {
                history.add(CoachConstants.<String, Object>orderedMap("role", "INTERVIEWER", "text", q));
            }
            if (a != null) {
                history.add(CoachConstants.<String, Object>orderedMap("role", "CANDIDATE", "text", a));
            }
        }
        return history;
    }

    private record KnowledgeBundle(List<Map<String, Object>> snippets, String retrievalModeHint) {
    }

    private KnowledgeBundle searchKnowledge(long companyId, long packageId, String queryText, String jobFamily) {
        List<Map<String, Object>> snippets = new ArrayList<>();
        try {
            Map<String, Object> req = new LinkedHashMap<>();
            req.put("companyId", companyId);
            req.put("packageId", packageId);
            req.put("queryText", queryText);
            req.put("kbTypes", List.of("STAR_METHOD", "COMPETENCY", "ATTRACTION"));
            if (jobFamily != null && !jobFamily.isBlank()) {
                req.put("jobFamily", jobFamily);
            }
            req.put("topK", 4);
            com.fasterxml.jackson.databind.JsonNode resp = aiClient.kbSearch(req);
            String mode = resp == null ? "" : resp.path("retrievalMode").asText("");
            com.fasterxml.jackson.databind.JsonNode items = resp == null ? null : resp.get("items");
            if ("VECTOR".equals(mode) && items != null && items.isArray()) {
                for (com.fasterxml.jackson.databind.JsonNode item : items) {
                    if (snippets.size() >= 4) {
                        break;
                    }
                    Map<String, Object> s = new LinkedHashMap<>();
                    s.put("itemCode", item.path("itemCode").asText(null));
                    s.put("kbType", item.path("kbType").asText(null));
                    s.put("title", item.path("title").asText(null));
                    String content = item.path("snippet").asText("");
                    s.put("content", content);
                    snippets.add(s);
                }
                return new KnowledgeBundle(snippets, "VECTOR");
            }
        } catch (Exception ex) {
            log.info("知识向量检索不可用，降级 PG 词匹配 companyId={} type={}", companyId, ex.getClass().getSimpleName());
        }
        // PG 降级：词匹配排序后取前 4 条，标 DB_FALLBACK；异常时给空数组不阻断对练
        try {
            List<Map<String, Object>> items = repo.findKbItems(companyId, packageId,
                    List.of("STAR_METHOD", "COMPETENCY", "ATTRACTION"), true);
            items = lexicalRank(items, queryText, jobFamily);
            return new KnowledgeBundle(ruleEngine.fallbackKnowledgeSnippets(items, 4), "DB_FALLBACK");
        } catch (Exception ex) {
            log.warn("PG 知识降级查询失败（知识片段置空，不阻断对练） companyId={} type={}", companyId, ex.getClass().getSimpleName());
            return new KnowledgeBundle(new ArrayList<>(), "DB_FALLBACK");
        }
    }

    private List<Map<String, Object>> lexicalRank(List<Map<String, Object>> items, String query, String jobFamily) {
        if (items == null || items.isEmpty()) {
            return new ArrayList<>();
        }
        List<String> tokens = lexicalTokens(query);
        List<Map<String, Object>> sorted = new ArrayList<>(items);
        Map<Map<String, Object>, Integer> scores = new LinkedHashMap<>();
        for (Map<String, Object> item : items) {
            String hay = String.valueOf(item.get("title")) + " " + String.valueOf(item.get("content"));
            int score = 0;
            for (String t : tokens) {
                if (hay.contains(t)) {
                    score += 2;
                }
            }
            Object jf = item.get("jobFamily");
            if (jobFamily != null && (jf == null || jobFamily.equals(jf))) {
                score += 1;
            }
            scores.put(item, score);
        }
        sorted.sort((a, b) -> Integer.compare(scores.get(b), scores.get(a)));
        return sorted;
    }

    private List<String> lexicalTokens(String query) {
        Set<String> out = new LinkedHashSet<>();
        if (query == null) {
            return new ArrayList<>();
        }
        String clean = query.replaceAll("[^\\u4e00-\\u9fa5A-Za-z0-9]", "");
        for (int i = 0; i + 2 <= clean.length(); i++) {
            String gram = clean.substring(i, i + 2);
            if (!Set.of("一下", "这个", "什么", "可以", "请介", "介绍", "说说").contains(gram)) {
                out.add(gram);
            }
        }
        return new ArrayList<>(out);
    }

    private List<String> getUserSensitiveWords() {
        long now = System.currentTimeMillis();
        if (now < userWordsNextFetchAt) {
            return cachedUserSensitiveWords;
        }
        try {
            List<String> fetched = aiClient.fetchUserSensitiveWords();
            if (fetched != null) {
                cachedUserSensitiveWords = List.copyOf(fetched);
                userWordsNextFetchAt = now + 60_000L;
            } else {
                // 远端失败：保留已有缓存（若有）并 30s 后再尝试，期间只用本地禁问表
                userWordsNextFetchAt = now + 30_000L;
            }
        } catch (Exception ex) {
            userWordsNextFetchAt = now + 30_000L;
        }
        return cachedUserSensitiveWords;
    }

    private Map<String, List<Pattern>> loadExtraStarPatterns(long companyId, long kbPackageId) {
        Map<String, List<Pattern>> map = new LinkedHashMap<>();
        try {
            List<Map<String, Object>> items = repo.findKbItems(companyId, kbPackageId, List.of("STAR_METHOD"), true);
            for (Map<String, Object> item : items) {
                Map<String, Object> structured = JsonSupport.asMap(item.get("structured"));
                String stage = JsonSupport.textOrDefault(structured.get("stage"),
                        stageFromItemCode(JsonSupport.textOrDefault(item.get("itemCode"), "")));
                String tag = switch (stage.toUpperCase(Locale.ROOT)) {
                    case "S", "S_BACKGROUND" -> "S_BACKGROUND";
                    case "T", "T_GOAL" -> "T_GOAL";
                    case "A", "A_PERSONAL_ACTION" -> "A_PERSONAL_ACTION";
                    case "R", "R_QUANTIFIED_RESULT" -> "R_QUANTIFIED_RESULT";
                    case "TRADEOFF", "TRADEOFF_DECISION" -> "TRADEOFF";
                    case "MIXED" -> JsonSupport.textOrDefault(item.get("itemCode"), "").startsWith("STAR-D-")
                            ? "TRADEOFF" : null;
                    default -> null;
                };
                if (tag == null) {
                    continue;
                }
                List<String> keywords = JsonSupport.toStringList(structured.get("triggerKeywords"));
                for (String kw : keywords) {
                    if (kw == null || kw.isBlank()) {
                        continue;
                    }
                    Pattern p = safeCompile(kw);
                    if (p != null) {
                        map.computeIfAbsent(tag, k -> new ArrayList<>()).add(p);
                    }
                }
            }
        } catch (Exception ex) {
            log.warn("读取 STAR 触发词知识条目失败，使用默认触发词常量 type={}", ex.getClass().getSimpleName());
        }
        return map;
    }

    private List<String> loadForbiddenPromises(long companyId, long kbPackageId) {
        Set<String> promises = new LinkedHashSet<>(CoachConstants.DEFAULT_FORBIDDEN_PROMISES);
        try {
            List<Map<String, Object>> items = repo.findKbItems(companyId, kbPackageId, List.of("ATTRACTION"), true);
            for (Map<String, Object> item : items) {
                Map<String, Object> structured = JsonSupport.asMap(item.get("structured"));
                for (String p : JsonSupport.toStringList(structured.get("forbiddenPromises"))) {
                    if (!p.isBlank()) {
                        promises.add(p);
                    }
                }
            }
        } catch (Exception ex) {
            log.warn("读取 ATTRACTION 禁承诺规则失败，使用默认禁承诺正则 type={}", ex.getClass().getSimpleName());
        }
        return new ArrayList<>(promises);
    }

    private Pattern safeCompile(String regex) {
        try {
            return Pattern.compile(regex, Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
        } catch (PatternSyntaxException ex) {
            return Pattern.compile(Pattern.quote(regex), Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
        }
    }

    private String stageFromItemCode(String code) {
        String upper = code.toUpperCase(Locale.ROOT);
        if (upper.contains("STAR-S") || upper.endsWith("-S")) {
            return "S";
        }
        if (upper.contains("STAR-T") || upper.endsWith("-T")) {
            return "T";
        }
        if (upper.contains("STAR-A") || upper.endsWith("-A")) {
            return "A";
        }
        if (upper.contains("STAR-R") || upper.endsWith("-R")) {
            return "R";
        }
        return "";
    }

    /**
     * S3 key 严格校验：必须属于本 session 的前缀、无路径穿越、无反斜杠/控制字符/编码转义字符。
     *
     * @param requireTtsAlso true 时同时允许 talent/coach/tts/{id}/ 前缀；false 仅允许录音前缀
     */
    static boolean isValidSessionKey(long sessionId, String key, boolean requireTtsAlso) {
        if (key == null || key.isBlank()) {
            return false;
        }
        String prefix = CoachConstants.AUDIO_KEY_PREFIX + sessionId + "/";
        if (key.startsWith(prefix)) {
            return isSafeKeyRemainder(key.substring(prefix.length()));
        }
        if (requireTtsAlso) {
            String ttsPrefix = CoachConstants.TTS_KEY_PREFIX + sessionId + "/";
            if (key.startsWith(ttsPrefix)) {
                return isSafeKeyRemainder(key.substring(ttsPrefix.length()));
            }
        }
        return false;
    }

    private static boolean isSafeKeyRemainder(String remainder) {
        if (remainder == null || remainder.isEmpty() || remainder.length() > 120) {
            return false;
        }
        if (remainder.contains("..") || remainder.contains("/") || remainder.contains("\\")
                || remainder.contains("%")) {
            return false;
        }
        for (int i = 0; i < remainder.length(); i++) {
            char c = remainder.charAt(i);
            if (c < 0x20 || c == 0x7f) {
                return false;
            }
        }
        return remainder.matches("[A-Za-z0-9._-]+");
    }

    private static boolean isWavHeader(byte[] data) {
        return data != null && data.length >= 44
                && data[0] == 'R' && data[1] == 'I' && data[2] == 'F' && data[3] == 'F'
                && data[8] == 'W' && data[9] == 'A' && data[10] == 'V' && data[11] == 'E';
    }

    /** 解析 WAV fmt/data chunk 计算毫秒时长（失败返回 null，由 AI durationMs 兜底）。 */
    static Long wavDurationMs(byte[] data) {
        if (!isWavHeader(data)) {
            return null;
        }
        try {
            Long byteRate = null;
            Long dataSize = null;
            int offset = 12;
            while (offset + 8 <= data.length) {
                String id = new String(data, offset, 4, StandardCharsets.US_ASCII);
                long chunkSize = readLeUint32(data, offset + 4);
                if ("fmt ".equals(id) && chunkSize >= 16 && offset + 8 + 16 <= data.length) {
                    byteRate = readLeUint32(data, offset + 8 + 8);
                } else if ("data".equals(id)) {
                    long available = Math.max(0, data.length - (offset + 8L));
                    dataSize = Math.min(chunkSize, available);
                    break;
                }
                long next = offset + 8L + chunkSize + (chunkSize % 2);
                if (next <= offset || next > Integer.MAX_VALUE) {
                    break;
                }
                offset = (int) next;
            }
            if (byteRate != null && byteRate > 0 && dataSize != null) {
                return (dataSize * 1000L + byteRate / 2) / byteRate;
            }
        } catch (RuntimeException ignored) {
        }
        return null;
    }

    private static long readLeUint32(byte[] data, int offset) {
        return ((long) data[offset] & 0xFF)
                | (((long) data[offset + 1] & 0xFF) << 8)
                | (((long) data[offset + 2] & 0xFF) << 16)
                | (((long) data[offset + 3] & 0xFF) << 24);
    }

    private static boolean magicMatches(String ext, byte[] data) {
        return switch (ext) {
            case "pdf" -> data.length >= 5 && data[0] == '%' && data[1] == 'P' && data[2] == 'D'
                    && data[3] == 'F' && data[4] == '-';
            case "docx" -> data.length >= 4 && data[0] == 'P' && data[1] == 'K'
                    && data[2] == 0x03 && data[3] == 0x04;
            case "doc" -> data.length >= 8 && (data[0] & 0xFF) == 0xD0 && (data[1] & 0xFF) == 0xCF
                    && (data[2] & 0xFF) == 0x11 && (data[3] & 0xFF) == 0xE0
                    && (data[4] & 0xFF) == 0xA1 && (data[5] & 0xFF) == 0xB1
                    && (data[6] & 0xFF) == 0x1A && (data[7] & 0xFF) == 0xE1;
            default -> false;
        };
    }

    private static String extensionOf(String filename) {
        int dot = filename.lastIndexOf('.');
        if (dot < 0 || dot == filename.length() - 1) {
            return null;
        }
        return filename.substring(dot + 1).toLowerCase(Locale.ROOT);
    }

    private static String guessJobFamily(String text) {
        if (text == null) {
            return "";
        }
        if (text.contains("投行") || text.contains("承做") || text.contains("IPO")) {
            return "投行";
        }
        if (text.contains("研究") || text.contains("行业") || text.contains("估值")) {
            return "研究";
        }
        if (text.contains("财富") || text.contains("投顾") || text.contains("理财")) {
            return "财富管理";
        }
        if (text.contains("科技") || text.contains("研发") || text.contains("开发") || text.contains("系统")) {
            return "金融科技";
        }
        return "";
    }

    private static String personaStyleText(String style) {
        if (style == null) {
            return "表达简洁保守，先给概括性回答，被追问后才展开个人分工与量化细节";
        }
        return switch (style.toUpperCase(Locale.ROOT)) {
            case "JUMPY" -> "陈述略有跳跃、有时先讲团队成果而省略个人分工，需要面试官追问梳理重点与数据口径";
            case "STRUCTURED" -> "表达有条理、逻辑清晰，但习惯把量化结果留到后面，需要面试官追问核实数字依据";
            default -> "表达简洁保守，先给概括性回答，被追问后才展开个人分工与量化细节";
        };
    }

    private record SessionCreateResult(CoachSessionRow row, boolean created) {
    }

    private static int intOrDefault(Object value, int fallback) {
        Integer n = JsonSupport.intOrNull(value);
        return n == null ? fallback : n;
    }

    private static String textOrNull(Object o) {
        return o == null ? null : String.valueOf(o);
    }

    private static String firstNonBlank(String... values) {
        for (String v : values) {
            if (v != null && !v.isBlank()) {
                return v.trim();
            }
        }
        return null;
    }
}
