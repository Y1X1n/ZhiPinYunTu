package com.zhipinyuntu.talent.inventory.importing;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.zhipinyuntu.common.error.BizException;
import com.zhipinyuntu.common.error.CommonErrorCode;
import com.zhipinyuntu.common.error.ErrorCode;
import com.zhipinyuntu.common.result.PageResult;
import com.zhipinyuntu.common.storage.S3StorageClient;
import com.zhipinyuntu.talent.audit.TalentAuditService;
import com.zhipinyuntu.talent.auth.TalentAccessGuard;
import com.zhipinyuntu.talent.auth.TalentContext;
import com.zhipinyuntu.talent.auth.TalentPermissionCatalog;
import com.zhipinyuntu.talent.error.TalentErrorCode;
import com.zhipinyuntu.talent.inventory.core.model.InventoryRefData;
import com.zhipinyuntu.talent.inventory.core.model.IssueDraft;
import com.zhipinyuntu.talent.inventory.core.model.LevelInfo;
import com.zhipinyuntu.talent.inventory.core.model.OrgInfo;
import com.zhipinyuntu.talent.inventory.core.model.PositionInfo;
import com.zhipinyuntu.talent.inventory.core.model.RawRowRecord;
import com.zhipinyuntu.talent.inventory.core.model.RuleSettings;
import com.zhipinyuntu.talent.inventory.core.parser.InventoryParseException;
import com.zhipinyuntu.talent.inventory.core.parser.InventoryParser;
import com.zhipinyuntu.talent.inventory.core.parser.ParsedWorkbook;
import com.zhipinyuntu.talent.inventory.core.parser.SampleWorkbookFactory;
import com.zhipinyuntu.talent.inventory.core.rule.InventoryRuleEngine;
import com.zhipinyuntu.talent.inventory.core.rule.RuleEvalResult;
import com.zhipinyuntu.talent.inventory.core.stats.InventoryStatsCalculator;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;

/**
 * 盘点导入/校验/查询/统计/导出应用服务（仅依赖自有 Repository + 纯内核，便于 Mockito 纯单测）。
 */
@Service
public class InventoryImportService {

    private static final Logger log = LoggerFactory.getLogger(InventoryImportService.class);

    public static final String XLSX_MIME = "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet";
    private static final Set<String> LOCKED_STATUSES = Set.of("PENDING_APPROVAL", "APPROVED", "ARCHIVED");
    private static final Set<String> EXPORT_TYPES = Set.of("issues", "reconcile", "distribution", "official");
    private static final TypeReference<Map<String, Object>> MAP_TYPE = new TypeReference<>() {
    };

    private static final List<String[]> SAMPLE_ORGS = List.of(
            new String[]{"IB", "投行部"},
            new String[]{"RS", "研究部"},
            new String[]{"WM", "财富管理部"},
            new String[]{"FT", "金融科技部"},
            new String[]{"RC", "风控合规部"},
            new String[]{"HRD", "人力资源部"}
    );

    /** 样包 8 个岗位：code, name, orgCode, jobFamily, keyPosition, minSuccessors */
    private static final List<Object[]> SAMPLE_POSITIONS = List.of(
            new Object[]{"IB-EXEC", "投行承做岗", "IB", "投行", true, 2},
            new Object[]{"IB-PM", "投行项目负责人岗", "IB", "投行", true, 2},
            new Object[]{"RS-LEAD", "资深研究负责人岗", "RS", "研究", true, 2},
            new Object[]{"RS-ANALYST", "行业研究岗", "RS", "研究", false, 0},
            new Object[]{"WM-ADVISOR", "财富管理投顾岗", "WM", "财富管理", true, 2},
            new Object[]{"FT-DEV", "金融科技研发岗", "FT", "金融科技", false, 0},
            new Object[]{"RC-COMPLY", "合规管理岗", "RC", "风控合规", false, 0},
            new Object[]{"HR-SPECIALIST", "人力资源专员岗", "HRD", "职能管理", false, 0}
    );

    @org.springframework.beans.factory.annotation.Value("${zpy.talent.pause-duplicate-groups:false}")
    private boolean pauseDuplicateGroups;

    private final InventoryImportRepository repo;
    private final InventoryParser parser;
    private final SampleWorkbookFactory sampleFactory;
    private final InventoryRuleEngine ruleEngine;
    private final InventoryStatsCalculator statsCalculator;
    private final TalentAccessGuard guard;
    private final TalentAuditService auditService;
    private final ObjectProvider<S3StorageClient> s3Provider;
    private final ObjectProvider<StringRedisTemplate> redisProvider;
    private final ObjectMapper objectMapper;
    private final TransactionTemplate txTemplate;

    public InventoryImportService(InventoryImportRepository repo,
                                  InventoryParser parser,
                                  SampleWorkbookFactory sampleFactory,
                                  InventoryRuleEngine ruleEngine,
                                  InventoryStatsCalculator statsCalculator,
                                  TalentAccessGuard guard,
                                  TalentAuditService auditService,
                                  PlatformTransactionManager transactionManager,
                                  ObjectProvider<S3StorageClient> s3Provider,
                                  ObjectProvider<StringRedisTemplate> redisProvider,
                                  ObjectMapper objectMapper) {
        this.repo = repo;
        this.parser = parser;
        this.sampleFactory = sampleFactory;
        this.ruleEngine = ruleEngine;
        this.statsCalculator = statsCalculator;
        this.guard = guard;
        this.auditService = auditService;
        this.s3Provider = s3Provider;
        this.redisProvider = redisProvider;
        this.objectMapper = objectMapper;
        this.txTemplate = new TransactionTemplate(transactionManager);
    }

    public record UploadFile(String fileName, byte[] bytes) {
    }

    public record BinaryPayload(byte[] bytes, String contentType, String fileName) {
    }

    private record CodeMsg(int code, String message) implements ErrorCode {
    }

    // ==================================================================
    // 1. 批次列表
    // ==================================================================

    public PageResult<Map<String, Object>> listBatches(String status, String keyword, int page, int pageSize) {
        TalentContext ctx = guard.require(TalentPermissionCatalog.INV_VIEW);
        return repo.findBatchPage(ctx.companyId(), ctx, status, keyword, page, pageSize);
    }

    // ==================================================================
    // 2. 创建批次
    // ==================================================================

    public Map<String, Object> createBatch(Map<String, Object> body) {
        TalentContext ctx = guard.require(TalentPermissionCatalog.INV_IMPORT);
        Map<String, Object> b = body == null ? Map.of() : body;
        String title = str(b.get("title"));
        if (title == null || title.isBlank()) {
            throw new BizException(CommonErrorCode.PARAM_MISSING, "盘点批次标题不能为空");
        }
        title = InventoryImportRepository.truncate(title.trim(), 120);
        String periodLabel = str(b.get("periodLabel"));
        periodLabel = (periodLabel == null || periodLabel.isBlank())
                ? String.valueOf(LocalDate.now().getYear())
                : InventoryImportRepository.truncate(periodLabel.trim(), 40);

        String scopeMode = str(b.get("scopeMode"));
        scopeMode = scopeMode == null || scopeMode.isBlank() ? null : scopeMode.trim().toUpperCase(Locale.ROOT);
        Long scopeOrgId = toLong(b.get("scopeOrgId"));

        Long resolvedScopeOrgId;
        if ("COMPANY".equals(scopeMode)) {
            if (!ctx.allCompanyScope()) {
                throw new BizException(CommonErrorCode.FORBIDDEN, "业务管理者不能创建全公司范围盘点批次");
            }
            resolvedScopeOrgId = null;
        } else if ("DEPT".equals(scopeMode)) {
            if (scopeOrgId == null || !ctx.canAccessOrg(scopeOrgId)) {
                throw new BizException(CommonErrorCode.FORBIDDEN, "超出您管辖的部门范围");
            }
            resolvedScopeOrgId = scopeOrgId;
        } else {
            if (scopeOrgId != null) {
                if (!ctx.canAccessOrg(scopeOrgId)) {
                    throw new BizException(CommonErrorCode.FORBIDDEN, "超出您管辖的部门范围");
                }
                resolvedScopeOrgId = scopeOrgId;
            } else {
                if (!ctx.allCompanyScope()) {
                    throw new BizException(CommonErrorCode.FORBIDDEN, "业务管理者不能创建全公司范围盘点批次");
                }
                resolvedScopeOrgId = null;
            }
        }

        Long kbPackageId = repo.findDefaultPublishedKbId(ctx.companyId());
        if (kbPackageId == null) {
            throw new BizException(TalentErrorCode.TALENT_KB_STATE_INVALID, "缺少已发布的知识包版本，请先发布知识包");
        }
        Map<String, Object> activeRule = repo.findActiveRuleConfig(ctx.companyId());
        if (activeRule == null || activeRule.get("id") == null) {
            throw new BizException(TalentErrorCode.TALENT_RULE_CONFIG_MISSING);
        }
        long ruleConfigId = ((Number) activeRule.get("id")).longValue();

        String sampleCode = str(b.get("samplePackageCode"));
        if (sampleCode != null && sampleCode.isBlank()) {
            sampleCode = null;
        }
        if (sampleCode != null) {
            sampleCode = sampleCode.trim();
            if (!sampleFactory.sampleCodes().contains(sampleCode)) {
                throw new BizException(TalentErrorCode.INV_SAMPLE_PACKAGE_UNKNOWN);
            }
        }

        final String finalTitle = title;
        final String finalPeriod = periodLabel;
        final Long finalScopeOrgId = resolvedScopeOrgId;
        final String finalSampleCode = sampleCode;
        Long batchId = txTemplate.execute(status -> {
            String batchNo = nextBatchNo(ctx.companyId());
            long id = repo.insertBatch(ctx.companyId(), batchNo, finalTitle, finalScopeOrgId, finalPeriod,
                    kbPackageId, ruleConfigId, ctx.userId());
            auditService.record(ctx.companyId(), ctx.userId(), "USER", "INV_BATCH_CREATE", "INVENTORY_BATCH",
                    String.valueOf(id), "创建盘点批次 " + batchNo + " 状态=DRAFT_IMPORT",
                    Map.of("afterStatus", "DRAFT_IMPORT"));
            return id;
        });
        long id = batchId == null ? 0L : batchId;

        if (finalSampleCode != null) {
            doImport(ctx, id, List.of(), finalSampleCode, null);
        }
        Map<String, Object> created = repo.findBatch(ctx.companyId(), id);
        if (created != null) {
            return created;
        }
        Map<String, Object> fallback = new LinkedHashMap<>();
        fallback.put("id", id);
        fallback.put("title", finalTitle);
        fallback.put("periodLabel", finalPeriod);
        fallback.put("scopeOrgId", finalScopeOrgId);
        fallback.put("status", finalSampleCode != null ? "DATA_CHECKED" : "DRAFT_IMPORT");
        fallback.put("version", 0L);
        return fallback;
    }

    private String nextBatchNo(long companyId) {
        String prefix = "INV-" + LocalDate.now().format(DateTimeFormatter.BASIC_ISO_DATE) + "-";
        for (int i = 0; i < 30; i++) {
            String candidate = prefix + (1000 + ThreadLocalRandom.current().nextInt(9000));
            if (!repo.batchNoExists(companyId, candidate)) {
                return candidate;
            }
        }
        return prefix + String.format("%04d", ThreadLocalRandom.current().nextInt(10000)) + "X";
    }

    // ==================================================================
    // 3-5. 样包与模板下载
    // ==================================================================

    public Map<String, Object> getBatchDetail(long batchId) {
        TalentContext ctx = guard.require(TalentPermissionCatalog.INV_VIEW);
        Map<String, Object> batch = requireBatch(ctx.companyId(), batchId);
        if (!ctx.allCompanyScope()) {
            Long scopeOrgId = toLong(batch.get("scopeOrgId"));
            if (scopeOrgId == null || !ctx.canAccessOrg(scopeOrgId)) {
                throw new BizException(CommonErrorCode.FORBIDDEN, "超出您可查看的部门范围");
            }
        }
        return batch;
    }

    public List<Map<String, Object>> listSamples() {
        guard.require(TalentPermissionCatalog.INV_IMPORT);
        List<Map<String, Object>> out = new ArrayList<>();
        out.add(sampleMeta("NORMAL_SEED", "正常基准样包（120 人全量）",
                "覆盖 6 个部门、8 个岗位的标准花名册、岗位编制上报、关键岗位后备推荐与项目经历数据，用于演示正常导入与对账。",
                List.of("120 名员工底表与 8 个岗位编制上报数据完整", "关键岗位后备与项目历练记录齐全")));
        out.add(sampleMeta("HEADCOUNT_MISSING_ISSUES", "缺漏与人数不一致样包",
                "在基准数据上注入必填字段缺失、工号重复、上报人数不一致与后备员工工号不存在等问题，用于演示阻断级规则与说明流程。",
                List.of("部门编码与绩效等级必填缺失（R01）", "工号重复（R02）与上报人数不一致（R05）", "后备员工工号不在底表（R04）")));
        out.add(sampleMeta("RATIO_SUCCESSOR_ISSUES", "比例与后备梯队异常样包",
                "调整高潜与高绩效占比、部门层级结构及关键岗位后备覆盖，用于演示比例超限、梯队断层与关键岗位后备缺口预警。",
                List.of("高潜与高绩效占比超参考区间（R07）", "部门层级结构异常（R10）", "关键岗位后备覆盖缺口（R09）")));
        return out;
    }

    private static Map<String, Object> sampleMeta(String code, String name, String desc, List<String> highlights) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("code", code);
        m.put("name", name);
        m.put("description", desc);
        m.put("expectedIssueHighlights", highlights);
        return m;
    }

    public BinaryPayload sampleFile(String code) {
        guard.require(TalentPermissionCatalog.INV_IMPORT);
        if (code == null || !sampleFactory.sampleCodes().contains(code)) {
            throw new BizException(TalentErrorCode.INV_SAMPLE_PACKAGE_UNKNOWN);
        }
        try {
            byte[] bytes = sampleFactory.buildSampleXlsx(code);
            return new BinaryPayload(bytes, XLSX_MIME, code + ".xlsx");
        } catch (IllegalArgumentException ex) {
            throw new BizException(TalentErrorCode.INV_SAMPLE_PACKAGE_UNKNOWN);
        }
    }

    public BinaryPayload template(String format) {
        guard.require(TalentPermissionCatalog.INV_IMPORT);
        if (format != null && "csv".equalsIgnoreCase(format.trim())) {
            return new BinaryPayload(sampleFactory.buildTemplateCsvZip(), "application/zip", "inventory-template-csv.zip");
        }
        return new BinaryPayload(sampleFactory.buildTemplateXlsx(), XLSX_MIME, "inventory-template.xlsx");
    }

    // ==================================================================
    // 6. 导入（multipart 与 JSON 样包统一入口）
    // ==================================================================

    public Map<String, Object> importMultipart(long batchId, List<MultipartFile> files, Long expectedVersion) {
        TalentContext ctx = guard.require(TalentPermissionCatalog.INV_IMPORT);
        List<UploadFile> uploads = new ArrayList<>();
        if (files != null) {
            for (MultipartFile f : files) {
                if (f == null) {
                    continue;
                }
                try {
                    String name = f.getOriginalFilename() == null || f.getOriginalFilename().isBlank()
                            ? "upload.bin" : f.getOriginalFilename();
                    uploads.add(new UploadFile(name, f.getBytes()));
                } catch (IOException ex) {
                    throw new BizException(new CodeMsg(TalentErrorCode.INV_FILE_PARSE_FAILED.code(),
                            "读取上传文件失败：" + f.getOriginalFilename()));
                }
            }
        }
        if (uploads.isEmpty()) {
            throw new BizException(TalentErrorCode.INV_IMPORT_EMPTY_OR_UNPARSEABLE, "请至少上传一个 .xlsx 或 .csv 文件");
        }
        return doImport(ctx, batchId, uploads, null, expectedVersion);
    }

    public Map<String, Object> importSample(long batchId, String samplePackageCode, Long expectedVersion) {
        TalentContext ctx = guard.require(TalentPermissionCatalog.INV_IMPORT);
        if (samplePackageCode == null || samplePackageCode.isBlank()) {
            throw new BizException(CommonErrorCode.PARAM_MISSING, "请指定 samplePackageCode 或上传文件");
        }
        return doImport(ctx, batchId, List.of(), samplePackageCode.trim(), expectedVersion);
    }

    private Map<String, Object> doImport(TalentContext ctx, long batchId, List<UploadFile> files,
                                         String samplePackageCode, Long expectedVersion) {
        long cid = ctx.companyId();
        Map<String, Object> batch = requireBatch(cid, batchId);
        assertBatchWriteScope(ctx, batch);
        assertNotLocked(str(batch.get("status")));
        long currentVersion = asLong(batch.get("version"), 0L);
        if (expectedVersion != null && expectedVersion.longValue() != currentVersion) {
            throw new BizException(CommonErrorCode.CONCURRENT_CONFLICT);
        }

        boolean isSample = samplePackageCode != null && !samplePackageCode.isBlank();
        List<UploadFile> effectiveFiles = new ArrayList<>();
        if (isSample) {
            if (!sampleFactory.sampleCodes().contains(samplePackageCode)) {
                throw new BizException(TalentErrorCode.INV_SAMPLE_PACKAGE_UNKNOWN);
            }
            byte[] sampleBytes = sampleFactory.buildSampleXlsx(samplePackageCode);
            effectiveFiles.add(new UploadFile(samplePackageCode + ".xlsx", sampleBytes));
        } else {
            if (files == null || files.isEmpty()) {
                throw new BizException(TalentErrorCode.INV_IMPORT_EMPTY_OR_UNPARSEABLE, "导入文件不能为空");
            }
            effectiveFiles.addAll(files);
        }

        // 先解析全部文件（纯内存，不写库）
        List<ParsedWorkbook> parsedList = new ArrayList<>(effectiveFiles.size());
        List<String> fileRoles = new ArrayList<>(effectiveFiles.size());
        List<RawRowRecord> allRows = new ArrayList<>();
        List<Integer> rowFileIndex = new ArrayList<>();
        Map<String, Integer> mergedRowCounts = new LinkedHashMap<>();
        Set<String> ignoredColumns = new LinkedHashSet<>();
        int ignoredCellCount = 0;
        for (int i = 0; i < effectiveFiles.size(); i++) {
            UploadFile uf = effectiveFiles.get(i);
            ParsedWorkbook pw = parseSafely(uf.fileName(), uf.bytes());
            parsedList.add(pw);
            Set<String> entities = new LinkedHashSet<>();
            for (RawRowRecord r : pw.rows()) {
                allRows.add(r);
                rowFileIndex.add(i);
                entities.add(r.entityType());
            }
            fileRoles.add(entities.size() == 1 ? fileRoleOf(entities.iterator().next()) : "BUNDLE_XLSX");
            for (Map.Entry<String, Integer> e : pw.rowCounts().entrySet()) {
                mergedRowCounts.merge(e.getKey(), e.getValue(), Integer::sum);
            }
            ignoredColumns.addAll(pw.ignoredSensitiveColumns());
            ignoredCellCount += pw.ignoredSensitiveCellCount();
        }
        mergedRowCounts.putIfAbsent("EMPLOYEE", 0);
        int employeeRowCount = (int) allRows.stream().filter(r -> "EMPLOYEE".equals(r.entityType())).count();

        // R12 越界预检：非全公司范围，发现越界部门编码直接整批拒绝（零 staging 写入、零 revision 递增）
        if (!ctx.allCompanyScope()) {
            Set<String> allowedOrgCodes = ctx.orgIds().isEmpty()
                    ? Set.of() : repo.findOrgCodesByIds(cid, ctx.orgIds());
            List<RawRowRecord> empRows = allRows.stream().filter(r -> "EMPLOYEE".equals(r.entityType())).toList();
            Map<String, Integer> outOfScope = ruleEngine.findOutOfScopeOrgRowIndices(empRows, allowedOrgCodes);
            if (outOfScope != null && !outOfScope.isEmpty()) {
                List<String> parts = new ArrayList<>();
                int limit = Math.min(50, outOfScope.size());
                int idx = 0;
                for (Map.Entry<String, Integer> e : outOfScope.entrySet()) {
                    if (idx++ >= limit) {
                        break;
                    }
                    parts.add(e.getKey() + "(第" + e.getValue() + "行)");
                }
                throw new BizException(TalentErrorCode.INV_SCOPE_ROW_FORBIDDEN,
                        "文件包含超出您管辖范围的部门数据（共涉及 " + outOfScope.size() + " 个部门，前 "
                                + limit + " 项）：" + String.join("、", parts));
            }
        }

        final boolean finalIsSample = isSample;
        final String finalSampleCode = isSample ? samplePackageCode : null;
        final int finalIgnoredCellCount = ignoredCellCount;
        Map<String, Object> result = txTemplate.execute(status -> {
            Map<String, Object> locked = repo.lockBatch(cid, batchId);
            if (locked == null) {
                throw new BizException(TalentErrorCode.INV_BATCH_NOT_FOUND);
            }
            assertNotLocked(str(locked.get("status")));
            long lockedVersion = asLong(locked.get("version"), 0L);
            if (expectedVersion != null && expectedVersion.longValue() != lockedVersion) {
                throw new BizException(CommonErrorCode.CONCURRENT_CONFLICT);
            }
            int newRevision = asInt(locked.get("currentRevision"), 0) + 1;
            long ruleConfigId = asLong(locked.get("activeRuleConfigId"), 0L);

            // S3 上传每个文件到独立 key，失败抛 60004 并中止事务
            S3StorageClient s3 = s3Provider == null ? null : s3Provider.getIfAvailable();
            if (s3 == null) {
                throw new BizException(new CodeMsg(60004, "对象存储服务不可用，无法保存导入文件"));
            }
            List<String> s3Keys = new ArrayList<>(effectiveFiles.size());
            for (UploadFile uf : effectiveFiles) {
                String ext = extensionOf(uf.fileName());
                String key = "talent/inventory/" + batchId + "/" + newRevision + "/"
                        + UUID.randomUUID().toString().replace("-", "") + "." + ext;
                try {
                    s3.put(key, uf.bytes(), contentTypeOf(ext));
                } catch (Exception ex) {
                    throw new BizException(new CodeMsg(60004, "盘点文件上传对象存储失败，请稍后重试"));
                }
                s3Keys.add(key);
            }

            // 样包导入专用：确保参考组织与 8 个岗位编码存在（普通上传绝不自动创建）
            if (finalIsSample) {
                ensureSampleReferenceData(cid);
            }

            // 按 file_role 聚合文件元数据（同角色多文件合并到首行，其余写入 row_counts.extraFiles，防 UNIQUE 冲突）
            Map<String, List<Integer>> roleGroups = new LinkedHashMap<>();
            for (int i = 0; i < fileRoles.size(); i++) {
                roleGroups.computeIfAbsent(fileRoles.get(i), k -> new ArrayList<>()).add(i);
            }
            Map<Integer, Long> fileIdxToDbId = new HashMap<>();
            for (Map.Entry<String, List<Integer>> entry : roleGroups.entrySet()) {
                String role = entry.getKey();
                List<Integer> idxList = entry.getValue();
                int firstIdx = idxList.get(0);
                UploadFile firstFile = effectiveFiles.get(firstIdx);
                ParsedWorkbook firstPw = parsedList.get(firstIdx);

                Map<String, Integer> roleRowCounts = new LinkedHashMap<>();
                List<Map<String, Object>> extraFiles = new ArrayList<>();
                Set<String> roleIgnored = new LinkedHashSet<>();
                Set<String> sheetNames = new LinkedHashSet<>();
                for (int idx : idxList) {
                    ParsedWorkbook pw = parsedList.get(idx);
                    for (Map.Entry<String, Integer> rc : pw.rowCounts().entrySet()) {
                        roleRowCounts.merge(rc.getKey(), rc.getValue(), Integer::sum);
                    }
                    roleIgnored.addAll(pw.ignoredSensitiveColumns());
                    for (RawRowRecord r : pw.rows()) {
                        if (r.sheetName() != null) {
                            sheetNames.add(r.sheetName());
                        }
                    }
                    if (idx != firstIdx) {
                        Map<String, Object> extra = new LinkedHashMap<>();
                        extra.put("fileName", effectiveFiles.get(idx).fileName());
                        extra.put("s3Key", s3Keys.get(idx));
                        extra.put("fileHash", InventoryParser.sha256Hex(effectiveFiles.get(idx).bytes()));
                        extra.put("fileSize", effectiveFiles.get(idx).bytes().length);
                        extra.put("rowCounts", pw.rowCounts());
                        extraFiles.add(extra);
                    }
                }
                Map<String, Object> rowCountsJsonMap = new LinkedHashMap<>();
                rowCountsJsonMap.putAll(roleRowCounts);
                rowCountsJsonMap.put("extraFiles", extraFiles);

                long fileRowId = repo.insertFile(cid, batchId, newRevision, role, finalSampleCode,
                        InventoryImportRepository.truncate(firstFile.fileName(), 200), s3Keys.get(firstIdx),
                        InventoryParser.sha256Hex(firstFile.bytes()), firstFile.bytes().length, firstPw.encoding(),
                        writeJson(new ArrayList<>(sheetNames)), writeJson(rowCountsJsonMap),
                        writeJson(new ArrayList<>(roleIgnored)), ctx.userId());
                for (int idx : idxList) {
                    fileIdxToDbId.put(idx, fileRowId);
                }
            }

            // 写入暂存行（rawMap 原样序列化，不修改）
            List<InventoryImportRepository.StagingInsert> stagingInserts = new ArrayList<>(allRows.size());
            for (int i = 0; i < allRows.size(); i++) {
                RawRowRecord r = allRows.get(i);
                long sourceFileId = fileIdxToDbId.get(rowFileIndex.get(i));
                stagingInserts.add(new InventoryImportRepository.StagingInsert(
                        sourceFileId, r.entityType(),
                        r.sheetName() == null ? "" : InventoryImportRepository.truncate(r.sheetName(), 80),
                        r.rowIndex(), r.bizKey(), writeJson(r.rawMap()), writeJson(r.parsedMap())));
            }
            List<Long> stagingIds = repo.insertStagingRows(batchId, newRevision, stagingInserts);
            List<StagingLoc> locs = new ArrayList<>(allRows.size());
            for (int i = 0; i < allRows.size(); i++) {
                RawRowRecord r = allRows.get(i);
                Long sid = i < stagingIds.size() ? stagingIds.get(i) : null;
                locs.add(new StagingLoc(sid, r.entityType(), r.sheetName(), r.rowIndex(), r.bizKey()));
            }

            InventoryRefData ref = loadRef(cid);
            Map<String, RuleSettings> settings = loadSettings(ruleConfigId);
            RuleEvalResult eval = ruleEngine.evaluate(allRows, ref, settings);
            List<InventoryImportRepository.IssueInsert> issueInserts = buildIssueInserts(eval.issues(), locs,
                    CollectionsHelper.orgCodeToId(ref), "OPEN", null);
            repo.insertIssues(cid, batchId, newRevision, ruleConfigId, issueInserts);

            Map<String, Object> stats = statsCalculator.computeStats("RAW", allRows, List.of(), ref);
            Map<String, Object> snapshot = new LinkedHashMap<>(stats);
            snapshot.put("rows", allRows.stream().map(r -> new LinkedHashMap<String, Object>(r.parsedMap())).toList());

            int updated = repo.updateBatchAfterImport(batchId, lockedVersion, newRevision, "DATA_CHECKED",
                    eval.dataHash(), writeJson(snapshot), writeJson(eval.summaryCounts()));
            if (updated == 0) {
                throw new BizException(CommonErrorCode.CONCURRENT_CONFLICT);
            }

            long blockerCount = countSeverity(eval.issues(), "BLOCKER");
            long warningCount = countSeverity(eval.issues(), "WARNING");
            long infoCount = countSeverity(eval.issues(), "INFO");

            auditService.record(cid, ctx.userId(), "USER",
                    finalIsSample ? "INV_IMPORT_SAMPLE" : "INV_IMPORT_FILES", "INVENTORY_BATCH", String.valueOf(batchId),
                    "导入盘点数据 rev=" + newRevision + " 员工行=" + employeeRowCount + " 阻断=" + blockerCount + " 提示=" + warningCount,
                    Map.of("revision", newRevision, "rowCount", allRows.size()));

            Map<String, Object> data = new LinkedHashMap<>();
            data.put("revision", newRevision);
            data.put("batchStatus", "DATA_CHECKED");
            data.put("version", lockedVersion + 1);
            data.put("totalRows", employeeRowCount);
            data.put("entityCounts", mergedRowCounts);
            data.put("blockerCount", (int) blockerCount);
            data.put("warningCount", (int) warningCount);
            data.put("infoCount", (int) infoCount);
            data.put("openWarningCount", (int) warningCount);
            data.put("ignoredSensitiveColumns", new ArrayList<>(ignoredColumns));
            data.put("ignoredSensitiveCellCount", finalIgnoredCellCount);
            data.put("message", "导入完成：第 " + newRevision + " 版，共解析员工底表 " + employeeRowCount
                    + " 行，阻断问题 " + blockerCount + " 项、异常提示 " + warningCount + " 项");
            return data;
        });
        return result == null ? Map.of() : result;
    }

    record StagingLoc(Long id, String entityType, String sheetName, Integer rowIndex, String bizKey) {
    }

    private static final class CollectionsHelper {
        static Map<String, Long> orgCodeToId(InventoryRefData ref) {
            Map<String, Long> m = new HashMap<>();
            for (OrgInfo o : ref.orgs()) {
                m.put(o.orgCode(), o.id());
            }
            return m;
        }
    }

    private ParsedWorkbook parseSafely(String fileName, byte[] bytes) {
        try {
            return parser.parse(fileName, bytes);
        } catch (InventoryParseException ex) {
            throw new BizException(new CodeMsg(ex.code(), ex.getMessage()));
        }
    }

    private void ensureSampleReferenceData(long companyId) {
        for (String[] org : SAMPLE_ORGS) {
            repo.ensureSampleOrg(companyId, org[0], org[1], 1);
        }
        for (Object[] p : SAMPLE_POSITIONS) {
            repo.ensureSamplePosition(companyId, (String) p[0], (String) p[1], (String) p[2], (String) p[3],
                    (Boolean) p[4], (Integer) p[5]);
        }
    }

    private static String fileRoleOf(String entityType) {
        return switch (entityType == null ? "" : entityType) {
            case "EMPLOYEE" -> "ROSTER";
            case "ESTABLISHMENT" -> "ESTABLISHMENT";
            case "SUCCESSOR" -> "SUCCESSOR";
            case "PROJECT" -> "PROJECT";
            case "CONTROL_SUM" -> "CONTROL_SUMMARY";
            default -> "BUNDLE_XLSX";
        };
    }

    private static String extensionOf(String fileName) {
        String ext = "xlsx";
        if (fileName != null) {
            int dot = fileName.lastIndexOf('.');
            if (dot >= 0 && dot < fileName.length() - 1) {
                String cand = fileName.substring(dot + 1).toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]", "");
                if (!cand.isEmpty() && cand.length() <= 10) {
                    ext = cand;
                }
            }
        }
        return ext;
    }

    private static String contentTypeOf(String ext) {
        return switch (ext) {
            case "xlsx" -> XLSX_MIME;
            case "csv" -> "text/csv";
            default -> "application/octet-stream";
        };
    }

    List<InventoryImportRepository.IssueInsert> buildIssueInserts(List<IssueDraft> drafts, List<StagingLoc> locs,
                                                                          Map<String, Long> orgCodeToId, String defaultStatus,
                                                                          Map<String, Map<String, Object>> ackByFp) {
        Map<String, List<StagingLoc>> bySheetRow = new HashMap<>();
        for (StagingLoc loc : locs) {
            if (loc.sheetName() != null && loc.rowIndex() != null) {
                bySheetRow.computeIfAbsent(loc.sheetName() + "#" + loc.rowIndex(), k -> new ArrayList<>()).add(loc);
            }
        }

        // 首次导入与复验共用本次 R02 计算出的完整键，不依赖数据库截断后的 biz_key。
        record Group(String entity, String key) {}
        Map<Group, List<Long>> duplicateIds = new HashMap<>();
        for (IssueDraft draft : drafts) {
            if (!"R02_DUPLICATE_KEY".equals(draft.ruleCode()) || draft.bizKey() == null) continue;
            Long id = findStagingRowId(draft, bySheetRow);
            if (id != null) {
                duplicateIds.computeIfAbsent(new Group(draft.entityType(), draft.bizKey()),
                        ignored -> new ArrayList<>()).add(id);
            }
        }
        if (pauseDuplicateGroups && duplicateIds.values().stream().anyMatch(ids -> ids.size() > 50)) {
            throw new BizException(TalentErrorCode.INV_SUBMIT_PRECONDITION_FAILED, "大重复组暂时只读，请修正重复行后重新导入");
        }
        record Members(long first, int size, String inline) {}
        Map<Group, Members> groups = new HashMap<>();
        duplicateIds.forEach((group, ids) -> groups.put(group, new Members(java.util.Collections.min(ids),
                ids.size(), ids.size() <= 50 ? writeJson(ids) : "[]")));

        List<InventoryImportRepository.IssueInsert> out = new ArrayList<>(drafts.size());
        for (IssueDraft d : drafts) {
            String status = defaultStatus == null ? "OPEN" : defaultStatus;
            Long handledBy = null;
            String handleNote = null;
            String handledAt = null;
            if (ackByFp != null) {
                Map<String, Object> old = ackByFp.get(d.fingerprint());
                if (old != null && !"BLOCKER".equals(d.severity())) {
                    status = "ACKNOWLEDGED";
                    handledBy = toLong(old.get("handledBy"));
                    handleNote = str(old.get("handleNote"));
                    handledAt = str(old.get("handledAt"));
                }
            }

            Long stagingRowId = findStagingRowId(d, bySheetRow);
            Members members = "R02_DUPLICATE_KEY".equals(d.ruleCode()) && stagingRowId != null
                    ? groups.get(new Group(d.entityType(), d.bizKey())) : null;
            Long orgId = d.orgCode() == null ? null : orgCodeToId.get(d.orgCode());
            out.add(new InventoryImportRepository.IssueInsert(
                    d.ruleCode(), d.severity(), d.category(), d.entityType(),
                    stagingRowId, members == null ? "[]" : members.inline(),
                    members == null || pauseDuplicateGroups ? null : members.first(),
                    members == null || pauseDuplicateGroups ? null : members.size(),
                    d.sheetName(), d.rowIndex(), d.bizKey(),
                    orgId, d.fieldName(), d.rawValue(), d.expectedDesc(),
                    d.metricValue(), d.compareValue(), d.detail() == null ? "" : d.detail(),
                    status, d.fingerprint(), handledBy, handleNote, handledAt));
        }
        return out;
    }

    private static Long findStagingRowId(IssueDraft d, Map<String, List<StagingLoc>> bySheetRow) {
        if (d.sheetName() == null || d.rowIndex() == null) {
            return null;
        }
        List<StagingLoc> candidates = bySheetRow.get(d.sheetName() + "#" + d.rowIndex());
        if (candidates == null || candidates.isEmpty()) {
            return null;
        }
        StagingLoc fallback = null;
        for (StagingLoc c : candidates) {
            if (d.entityType() != null && !d.entityType().equals(c.entityType())) {
                continue;
            }
            if (fallback == null) {
                fallback = c;
            }
            if (d.bizKey() == null || Objects.equals(d.bizKey(), c.bizKey())) {
                return c.id();
            }
        }
        if (fallback != null) {
            return fallback.id();
        }
        return candidates.get(0).id();
    }

    // ==================================================================
    // 7. 重新校验（保留非阻断 ACK）
    // ==================================================================

    public Map<String, Object> validateBatch(long batchId, Long expectedVersion) {
        TalentContext ctx = guard.require(TalentPermissionCatalog.INV_IMPORT);
        long cid = ctx.companyId();
        Map<String, Object> batch = requireBatch(cid, batchId);
        assertBatchWriteScope(ctx, batch);
        assertNotLocked(str(batch.get("status")));
        if (asInt(batch.get("currentRevision"), 0) <= 0) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "批次尚未导入数据，请先导入后再执行校验");
        }

        Map<String, Object> result = txTemplate.execute(status -> {
            Map<String, Object> locked = repo.lockBatch(cid, batchId);
            if (locked == null) {
                throw new BizException(TalentErrorCode.INV_BATCH_NOT_FOUND);
            }
            assertNotLocked(str(locked.get("status")));
            long lockedVersion = asLong(locked.get("version"), 0L);
            if (expectedVersion != null && expectedVersion.longValue() != lockedVersion) {
                throw new BizException(CommonErrorCode.CONCURRENT_CONFLICT);
            }
            int rev = asInt(locked.get("currentRevision"), 0);
            long ruleConfigId = asLong(locked.get("activeRuleConfigId"), 0L);

            List<RawRowRecord> rows = repo.loadRawRows(batchId, rev, null);
            InventoryRefData ref = loadRef(cid);
            Map<String, RuleSettings> settings = loadSettings(ruleConfigId);

            List<Map<String, Object>> oldIssues = repo.findRawIssues(batchId, rev);
            Map<String, Map<String, Object>> ackByFp = new HashMap<>();
            for (Map<String, Object> old : oldIssues) {
                if ("ACKNOWLEDGED".equals(old.get("status")) && old.get("fingerprint") != null) {
                    ackByFp.putIfAbsent(String.valueOf(old.get("fingerprint")), old);
                }
            }

            RuleEvalResult eval = ruleEngine.evaluate(rows, ref, settings);
            repo.deleteIssuesForRevision(cid, batchId, rev);

            List<StagingLoc> locs = new ArrayList<>();
            for (Map<String, Object> refRow : repo.findStagingRefs(batchId, rev)) {
                Integer ri = refRow.get("rowIndex") instanceof Number n ? n.intValue() : null;
                String entityType = str(refRow.get("entityType"));
                String bizKey = str(refRow.get("bizKey"));
                locs.add(new StagingLoc(toLong(refRow.get("id")), entityType,
                        str(refRow.get("sheetName")), ri, bizKey));
            }
            List<InventoryImportRepository.IssueInsert> issueInserts = buildIssueInserts(
                    eval.issues(), locs, CollectionsHelper.orgCodeToId(ref), "OPEN", ackByFp);
            repo.insertIssues(cid, batchId, rev, ruleConfigId, issueInserts);

            Map<String, Object> stats = statsCalculator.computeStats("RAW", rows, List.of(), ref);
            Map<String, Object> snapshot = new LinkedHashMap<>(stats);
            snapshot.put("rows", rows.stream().map(r -> new LinkedHashMap<String, Object>(r.parsedMap())).toList());
            int updated = repo.updateBatchAfterValidate(batchId, lockedVersion, eval.dataHash(),
                    writeJson(snapshot), writeJson(eval.summaryCounts()));
            if (updated == 0) {
                throw new BizException(CommonErrorCode.CONCURRENT_CONFLICT);
            }

            long blockerCount = countSeverity(eval.issues(), "BLOCKER");
            long warningCount = countSeverity(eval.issues(), "WARNING");
            long infoCount = countSeverity(eval.issues(), "INFO");
            long openWarningCount = issueInserts.stream()
                    .filter(i -> "WARNING".equals(i.severity()) && "OPEN".equals(i.status())).count();

            auditService.record(cid, ctx.userId(), "USER", "INV_VALIDATE", "INVENTORY_BATCH", String.valueOf(batchId),
                    "重新校验盘点数据 rev=" + rev + " 阻断=" + blockerCount + " 未说明提示=" + openWarningCount, null);

            Map<String, Object> data = new LinkedHashMap<>();
            data.put("revision", rev);
            data.put("blockerCount", (int) blockerCount);
            data.put("warningCount", (int) warningCount);
            data.put("infoCount", (int) infoCount);
            data.put("openWarningCount", (int) openWarningCount);
            data.put("version", lockedVersion + 1);
            return data;
        });
        return result == null ? Map.of() : result;
    }

    private static long countSeverity(Collection<IssueDraft> drafts, String severity) {
        long n = 0;
        for (IssueDraft d : drafts) {
            if (severity.equals(d.severity())) {
                n++;
            }
        }
        return n;
    }

    // ==================================================================
    // 8. 编制对账
    // ==================================================================

    public Map<String, Object> reconcile(long batchId) {
        TalentContext ctx = guard.require(TalentPermissionCatalog.INV_VIEW);
        Map<String, Object> batch = requireBatch(ctx.companyId(), batchId);
        return reconcileData(ctx, batch);
    }

    private Map<String, Object> reconcileData(TalentContext ctx, Map<String, Object> batch) {
        long cid = ctx.companyId();
        long batchId = asLong(batch.get("id"), 0L);
        Long scopeOrgId = toLong(batch.get("scopeOrgId"));
        if (!ctx.allCompanyScope() && scopeOrgId != null && !ctx.canAccessOrg(scopeOrgId)) {
            throw new BizException(CommonErrorCode.FORBIDDEN, "超出可查看的批次范围");
        }
        int rev = asInt(batch.get("currentRevision"), 0);
        InventoryRefData ref = loadRef(cid);
        Map<String, OrgInfo> orgByCode = ref.orgByCode();
        Map<String, PositionInfo> posByCode = ref.positionByCode();

        List<RawRowRecord> rows = rev > 0
                ? repo.loadRawRows(batchId, rev, List.of("EMPLOYEE", "ESTABLISHMENT")) : List.of();
        Set<String> allowedOrgCodes = ctx.allCompanyScope() ? null
                : (ctx.orgIds().isEmpty() ? Set.of() : repo.findOrgCodesByIds(cid, ctx.orgIds()));

        Map<String, RecAccumulator> groups = new TreeMap<>();
        long rosterRows = 0;
        Set<String> distinctEmpNos = new LinkedHashSet<>();
        long reportedTotal = 0;
        long authorizedTotal = 0;

        for (RawRowRecord r : rows) {
            String orgCode = str(r.parsedMap().get("org_code"));
            String orgCodeKey = orgCode == null ? "" : orgCode;
            if (allowedOrgCodes != null && !allowedOrgCodes.contains(orgCodeKey)) {
                continue;
            }
            String positionCode = str(r.parsedMap().get("position_code"));
            String posKey = positionCode == null ? "" : positionCode;
            String groupKey = orgCodeKey + "|" + posKey;
            RecAccumulator acc = groups.computeIfAbsent(groupKey, k -> {
                RecAccumulator a = new RecAccumulator();
                a.orgCode = orgCodeKey;
                OrgInfo oi = orgByCode.get(orgCodeKey);
                a.orgName = oi != null ? oi.orgName() : orgCodeKey;
                a.positionCode = posKey;
                PositionInfo pi = posByCode.get(posKey);
                a.positionName = pi != null ? pi.positionName() : posKey;
                return a;
            });
            if ("EMPLOYEE".equals(r.entityType())) {
                acc.rosterRowCount++;
                rosterRows++;
                String empNo = str(r.parsedMap().get("employee_no"));
                if (empNo != null && !empNo.isBlank()) {
                    acc.empNos.add(empNo);
                    distinctEmpNos.add(empNo);
                }
            } else if ("ESTABLISHMENT".equals(r.entityType())) {
                acc.estRowCount++;
                long rep = asInt(r.parsedMap().get("reported_headcount"), 0);
                long auth = asInt(r.parsedMap().get("authorized_headcount"), 0);
                acc.reportedSum += rep;
                acc.authSum += auth;
                reportedTotal += rep;
                authorizedTotal += auth;
            }
        }

        List<Map<String, Object>> outRows = new ArrayList<>();
        for (RecAccumulator acc : groups.values()) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("orgCode", acc.orgCode);
            m.put("orgName", acc.orgName);
            m.put("positionCode", acc.positionCode);
            m.put("positionName", acc.positionName);
            m.put("rosterRowCount", acc.rosterRowCount);
            m.put("distinctEmployeeCount", acc.empNos.size());
            if (acc.estRowCount > 0) {
                long diff = acc.rosterRowCount - acc.reportedSum;
                m.put("reportedHeadcount", acc.reportedSum);
                m.put("authorizedHeadcount", acc.authSum);
                m.put("diff", diff);
                m.put("mismatch", diff != 0);
            } else {
                m.put("reportedHeadcount", null);
                m.put("authorizedHeadcount", null);
                m.put("diff", null);
                m.put("mismatch", false);
            }
            outRows.add(m);
        }

        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("rosterRows", rosterRows);
        summary.put("distinctEmployees", distinctEmpNos.size());
        summary.put("reportedTotal", reportedTotal);
        summary.put("authorizedTotal", authorizedTotal);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("summary", summary);
        result.put("rows", outRows);
        return result;
    }

    private static final class RecAccumulator {
        String orgCode;
        String orgName;
        String positionCode;
        String positionName;
        long rosterRowCount;
        Set<String> empNos = new LinkedHashSet<>();
        long reportedSum;
        long authSum;
        int estRowCount;
    }

    // ==================================================================
    // 9. 暂存行分页
    // ==================================================================

    public PageResult<Map<String, Object>> stagingRows(long batchId, String entityType, String keyword,
                                                       int page, int pageSize) {
        TalentContext ctx = guard.require(TalentPermissionCatalog.INV_VIEW);
        Map<String, Object> batch = requireBatch(ctx.companyId(), batchId);
        Long scopeOrgId = toLong(batch.get("scopeOrgId"));
        if (!ctx.allCompanyScope() && scopeOrgId != null && !ctx.canAccessOrg(scopeOrgId)) {
            throw new BizException(CommonErrorCode.FORBIDDEN, "超出可查看的批次范围");
        }
        return repo.findStagingPage(ctx.companyId(), batchId, asInt(batch.get("currentRevision"), 0),
                entityType, keyword, ctx.allCompanyScope(), ctx.orgIds(), page, pageSize);
    }

    // ==================================================================
    // 10. 规则问题分页
    // ==================================================================

    public Map<String,Object> relatedRows(long batchId, long issueId, int revision, int page, int pageSize) {
        TalentContext ctx = guard.require(TalentPermissionCatalog.INV_VIEW);
        if (page < 1 || pageSize < 1 || pageSize > 100 || revision <= 0) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "分页参数或批次修订号无效");
        }
        Map<String,Object> batch = requireBatch(ctx.companyId(), batchId);
        Long scope = toLong(batch.get("scopeOrgId"));
        if (!ctx.allCompanyScope() && (ctx.orgIds().isEmpty() || (scope != null && !ctx.canAccessOrg(scope)))) {
            throw new BizException(CommonErrorCode.FORBIDDEN);
        }
        if (revision != asInt(batch.get("currentRevision"),0)) {
            throw new BizException(CommonErrorCode.CONCURRENT_CONFLICT);
        }
        var result = repo.relatedRows(ctx.companyId(),batchId,issueId,revision,page,pageSize,
                ctx.allCompanyScope(),ctx.orgIds());
        if (revision != asInt(requireBatch(ctx.companyId(),batchId).get("currentRevision"),0)) {
            throw new BizException(CommonErrorCode.CONCURRENT_CONFLICT);
        }
        if (result == null) throw new BizException(TalentErrorCode.INV_BATCH_NOT_FOUND);
        return result;
    }

    public PageResult<Map<String, Object>> issues(long batchId, Map<String, String> filters, int page, int pageSize) {
        TalentContext ctx = guard.require(TalentPermissionCatalog.INV_VIEW);
        Map<String, Object> batch = requireBatch(ctx.companyId(), batchId);
        Long scopeOrgId = toLong(batch.get("scopeOrgId"));
        if (!ctx.allCompanyScope() && scopeOrgId != null && !ctx.canAccessOrg(scopeOrgId)) {
            throw new BizException(CommonErrorCode.FORBIDDEN, "超出可查看的批次范围");
        }
        return repo.findIssuePage(batchId, asInt(batch.get("currentRevision"), 0), filters,
                ctx.allCompanyScope(), ctx.orgIds(), page, pageSize);
    }

    // ==================================================================
    // 11. 异常说明（ACK）
    // ==================================================================

    public Map<String, Object> ackIssue(long batchId, long issueId, Map<String, Object> body) {
        TalentContext ctx = guard.require(TalentPermissionCatalog.INV_CALIBRATE);
        Map<String, Object> b = body == null ? Map.of() : body;
        String rawNote = str(b.get("handleNote"));
        Long expectedVersion = toLong(b.get("expectedVersion"));

        long cid = ctx.companyId();
        Map<String, Object> batch = requireBatch(cid, batchId);
        assertBatchWriteScope(ctx, batch);

        Map<String, Object> result = txTemplate.execute(status -> {
            Map<String, Object> locked = repo.lockBatch(cid, batchId);
            if (locked == null) {
                throw new BizException(TalentErrorCode.INV_BATCH_NOT_FOUND);
            }
            assertNotLocked(str(locked.get("status")));
            Map<String, Object> issue = repo.findIssueRow(cid, batchId, issueId);
            if (issue == null || issue.get("id") == null) {
                throw new BizException(CommonErrorCode.PARAM_INVALID, "异常问题不存在或不属于该批次");
            }
            if ("ACKNOWLEDGED".equals(issue.get("status"))) {
                Map<String, Object> existing = repo.findIssueItemById(issueId, ctx.allCompanyScope());
                return existing != null ? existing : issue;
            }

            long lockedVersion = asLong(locked.get("version"), 0L);
            if (expectedVersion != null && expectedVersion.longValue() != lockedVersion) {
                throw new BizException(CommonErrorCode.CONCURRENT_CONFLICT);
            }
            if ("BLOCKER".equals(issue.get("severity"))) {
                throw new BizException(TalentErrorCode.INV_BLOCKER_ACK_FORBIDDEN);
            }
            String note = rawNote == null ? "" : rawNote.trim();
            if (note.length() < 5) {
                throw new BizException(CommonErrorCode.PARAM_INVALID, "处理说明至少填写 5 个字");
            }
            note = InventoryImportRepository.truncate(note, 500);
            repo.updateIssueAck(issueId, ctx.userId(), note);
            int updated = repo.touchBatchVersion(batchId, lockedVersion);
            if (updated == 0) {
                throw new BizException(CommonErrorCode.CONCURRENT_CONFLICT);
            }
            auditService.record(cid, ctx.userId(), "USER", "INV_ISSUE_ACK", "INVENTORY_ISSUE",
                    String.valueOf(issueId), "确认异常说明 issueId=" + issueId,
                    Map.of("afterStatus", "ACKNOWLEDGED"));
            Map<String, Object> updatedItem = repo.findIssueItemById(issueId, ctx.allCompanyScope());
            return updatedItem != null ? updatedItem : issue;
        });
        return result == null ? Map.of() : result;
    }

    // ==================================================================
    // 12. 三口径统计与 13. 后备 succession
    // ==================================================================

    public Map<String, Object> stats(long batchId, String mode) {
        TalentContext ctx = guard.require(TalentPermissionCatalog.INV_VIEW);
        Map<String, Object> batch = requireBatch(ctx.companyId(), batchId);
        Long scopeOrgId = toLong(batch.get("scopeOrgId"));
        if (!ctx.allCompanyScope() && !ctx.canAccessOrg(scopeOrgId)) {
            throw new BizException(CommonErrorCode.FORBIDDEN, "超出可查看的批次统计范围");
        }
        return statsData(ctx, batch, mode);
    }

    private Map<String, Object> statsData(TalentContext ctx, Map<String, Object> batch, String mode) {
        long cid = ctx.companyId();
        long batchId = asLong(batch.get("id"), 0L);
        int rev = asInt(batch.get("currentRevision"), 0);
        String m = mode == null || mode.isBlank() ? "RAW" : mode.trim().toUpperCase(Locale.ROOT);
        InventoryRefData ref = loadRef(cid);
        Map<String, Object> result;
        switch (m) {
            case "RAW", "DEDUP_PREVIEW" -> {
                List<RawRowRecord> rows = rev > 0 ? repo.loadRawRows(batchId, rev, null) : List.of();
                result = statsCalculator.computeStats(m, rows, List.of(), ref);
            }
            case "CALIBRATION_DRAFT" -> {
                List<RawRowRecord> rows = rev > 0 ? repo.loadRawRows(batchId, rev, null) : List.of();
                List<Map<String, Object>> calibrations = rev > 0 ? repo.findCalibrations(cid, batchId, rev) : List.of();
                result = statsCalculator.computeStats("CALIBRATION_DRAFT", rows, calibrations, ref);
            }
            case "OFFICIAL" -> {
                if (!"APPROVED".equals(batch.get("status"))) {
                    throw new BizException(CommonErrorCode.INVALID_STATE_TRANSITION,
                            "仅已审批（APPROVED）批次可查询正式生效口径统计");
                }
                List<Map<String, Object>> officialRows = repo.findOfficialEvalRows(cid, batchId);
                List<RawRowRecord> rawRecords = new ArrayList<>(officialRows.size());
                int idx = 1;
                for (Map<String, Object> o : officialRows) {
                    Map<String, Object> parsed = new LinkedHashMap<>();
                    parsed.put("employee_no", o.get("employeeNo"));
                    parsed.put("display_name", o.get("displayName"));
                    parsed.put("job_level", o.get("jobLevel"));
                    parsed.put("org_code", o.get("orgCode"));
                    parsed.put("position_code", o.get("positionCode"));
                    parsed.put("performance_rating", o.get("performanceRating"));
                    parsed.put("potential_level", o.get("potentialLevel"));
                    parsed.put("readiness", o.get("successorReadiness"));
                    parsed.put("period_label", o.get("periodLabel"));
                    Map<String, String> raw = new LinkedHashMap<>();
                    parsed.forEach((k, v) -> raw.put(k, v == null ? null : String.valueOf(v)));
                    String empNo = str(o.get("employeeNo"));
                    rawRecords.add(new RawRowRecord("EMPLOYEE", "正式评价快照", idx++, empNo, raw, parsed));
                }
                result = statsCalculator.computeStats("OFFICIAL", rawRecords, List.of(), ref);
            }
            default -> throw new BizException(CommonErrorCode.PARAM_INVALID, "不支持的统计口径：" + mode);
        }
        result.put("ruleVersion", batch.get("activeRuleConfigId") == null ? null : String.valueOf(batch.get("activeRuleConfigId")));
        return result;
    }

    @SuppressWarnings("unchecked")
    public Map<String, Object> successors(long batchId) {
        TalentContext ctx = guard.require(TalentPermissionCatalog.INV_VIEW);
        Map<String, Object> batch = requireBatch(ctx.companyId(), batchId);
        Long scopeOrgId = toLong(batch.get("scopeOrgId"));
        if (!ctx.allCompanyScope() && !ctx.canAccessOrg(scopeOrgId)) {
            throw new BizException(CommonErrorCode.FORBIDDEN, "超出可查看的批次范围");
        }
        Map<String, Object> stats = statsData(ctx, batch, "RAW");
        Object succObj = stats.get("succession");
        Map<String, Object> out = new LinkedHashMap<>();
        if (succObj instanceof Map<?, ?> sm) {
            out.put("summary", sm.get("summary"));
            out.put("rows", sm.get("rows"));
        } else {
            out.put("summary", Map.of());
            out.put("rows", List.of());
        }
        return out;
    }

    // ==================================================================
    // 14. CSV 导出（限流 + 审计 + 公式中和）
    // ==================================================================

    @SuppressWarnings("unchecked")
    public BinaryPayload export(long batchId, String type) {
        TalentContext ctx = guard.require(TalentPermissionCatalog.INV_EXPORT);
        long cid = ctx.companyId();
        Map<String, Object> batch = requireBatch(cid, batchId);
        Long scopeOrgId = toLong(batch.get("scopeOrgId"));
        if (!ctx.allCompanyScope() && scopeOrgId != null && !ctx.canAccessOrg(scopeOrgId)) {
            throw new BizException(CommonErrorCode.FORBIDDEN, "超出可导出的批次范围");
        }
        rateLimitExport(ctx);

        String t = type == null || type.isBlank() ? "issues" : type.trim().toLowerCase(Locale.ROOT);
        if (!EXPORT_TYPES.contains(t)) {
            t = "issues";
        }
        final String finalType = t;
        BinaryPayload payload = txTemplate.execute(status -> {
            List<String> headers;
            List<List<Object>> rows = new ArrayList<>();
            switch (finalType) {
                case "reconcile" -> {
                    Map<String, Object> rec = reconcileData(ctx, batch);
                    headers = List.of("部门编码", "部门名称", "岗位编码", "岗位名称", "底表行数", "去重人数",
                            "上报在岗人数", "核定编制人数", "差异", "是否不一致");
                    for (Map<String, Object> r : (List<Map<String, Object>>) rec.get("rows")) {
                        rows.add(listOfNullable(r.get("orgCode"), r.get("orgName"), r.get("positionCode"), r.get("positionName"),
                                r.get("rosterRowCount"), r.get("distinctEmployeeCount"), r.get("reportedHeadcount"),
                                r.get("authorizedHeadcount"), r.get("diff"), Boolean.TRUE.equals(r.get("mismatch")) ? "是" : "否"));
                    }
                }
                case "distribution" -> {
                    Map<String, Object> st = statsData(ctx, batch, "RAW");
                    headers = List.of("分布维度", "等级编码", "等级名称", "人数", "分子", "分母", "占比(%)");
                    appendDistRows(rows, "绩效分布", st.get("perfDist"));
                    appendDistRows(rows, "潜力分布", st.get("potentialDist"));
                }
                case "official" -> {
                    headers = List.of("工号", "姓名", "部门编码", "部门名称", "岗位编码", "岗位名称", "职级",
                            "绩效等级", "潜力等级", "后备准备度", "评价周期");
                    for (Map<String, Object> o : repo.findOfficialEvalRows(cid, batchId)) {
                        rows.add(listOfNullable(o.get("employeeNo"), o.get("displayName"), o.get("orgCode"), o.get("orgName"),
                                o.get("positionCode"), o.get("positionName"), o.get("jobLevel"),
                                o.get("performanceRating"), o.get("potentialLevel"), o.get("successorReadiness"),
                                o.get("periodLabel")));
                    }
                }
                default -> {
                    headers = List.of("规则编码", "规则名称", "严重级别", "问题分类", "Sheet", "行号", "业务键", "字段",
                            "原始值", "期望/参考", "指标值", "对比值", "问题说明", "处理状态", "关联行数");
                    int rev = asInt(batch.get("currentRevision"), 0);
                    for (Map<String, Object> i : repo.findIssueRows(batchId, rev, ctx.allCompanyScope(), ctx.orgIds())) {
                        rows.add(listOfNullable(i.get("ruleCode"), i.get("ruleName"), i.get("severity"), i.get("category"),
                                i.get("sheetName"), i.get("rowIndex"), i.get("bizKey"), i.get("fieldName"),
                                i.get("rawValue"), i.get("expectedDesc"), i.get("metricValue"), i.get("compareValue"),
                                i.get("detail"), i.get("status"), i.get("relatedCount")));
                    }
                }
            }
            byte[] bytes = InventoryCsvExporter.toCsvBytes(headers, rows);
            auditService.record(cid, ctx.userId(), "USER", "INV_EXPORT", "INVENTORY_BATCH", String.valueOf(batchId),
                    "导出盘点CSV type=" + finalType + " 行数=" + rows.size(), null);
            return new BinaryPayload(bytes, "text/csv; charset=UTF-8",
                    "inventory-" + batchId + "-" + finalType + ".csv");
        });
        return payload == null ? new BinaryPayload(new byte[0], "text/csv; charset=UTF-8", "inventory.csv") : payload;
    }

    private static void appendDistRows(List<List<Object>> rows, String dimLabel, Object distObj) {
        if (!(distObj instanceof List<?> list)) {
            return;
        }
        for (Object o : list) {
            if (o instanceof Map<?, ?> m) {
                rows.add(listOfNullable(dimLabel, m.get("key"), m.get("label"), m.get("count"),
                        m.get("numerator"), m.get("denominator"), m.get("pct")));
            }
        }
    }

    private static List<Object> listOfNullable(Object... values) {
        List<Object> l = new ArrayList<>(values.length);
        java.util.Collections.addAll(l, values);
        return l;
    }

    private void rateLimitExport(TalentContext ctx) {
        StringRedisTemplate redis = redisProvider == null ? null : redisProvider.getIfAvailable();
        if (redis == null) {
            return;
        }
        try {
            String key = "talent:inv:export:rate:" + ctx.companyId() + ":" + ctx.userId();
            Long count = redis.opsForValue().increment(key);
            if (count != null && count == 1L) {
                redis.expire(key, Duration.ofSeconds(60));
            }
            if (count != null && count > 10L) {
                throw new BizException(CommonErrorCode.RATE_LIMITED);
            }
        } catch (BizException ex) {
            throw ex;
        } catch (Exception ex) {
            log.warn("导出限流 Redis 访问异常，跳过限流继续导出: {}", ex.getMessage());
        }
    }

    // ==================================================================
    // 公共辅助
    // ==================================================================

    private Map<String, Object> requireBatch(long companyId, long batchId) {
        Map<String, Object> batch = repo.findBatch(companyId, batchId);
        if (batch == null) {
            throw new BizException(TalentErrorCode.INV_BATCH_NOT_FOUND);
        }
        return batch;
    }

    private static void assertNotLocked(String status) {
        if (status != null && LOCKED_STATUSES.contains(status)) {
            throw new BizException(TalentErrorCode.INV_BATCH_LOCKED);
        }
    }

    private static void assertBatchWriteScope(TalentContext ctx, Map<String, Object> batch) {
        Long scopeOrgId = toLong(batch.get("scopeOrgId"));
        if (!ctx.allCompanyScope() && !ctx.canAccessOrg(scopeOrgId)) {
            throw new BizException(CommonErrorCode.FORBIDDEN, "超出可操作的部门范围");
        }
    }

    private InventoryRefData loadRef(long companyId) {
        List<OrgInfo> orgs = repo.loadOrgs(companyId);
        List<PositionInfo> positions = repo.loadPositions(companyId);
        List<LevelInfo> levels = repo.loadLevels(companyId);
        return new InventoryRefData(orgs, positions, levels);
    }

    private Map<String, RuleSettings> loadSettings(long ruleConfigId) {
        if (ruleConfigId <= 0) {
            return RuleSettings.defaults();
        }
        String json = repo.findRuleConfigJson(ruleConfigId);
        if (json == null || json.isBlank()) {
            return RuleSettings.defaults();
        }
        try {
            Map<String, Object> map = objectMapper.readValue(json, MAP_TYPE);
            return RuleSettings.fromConfigJson(map);
        } catch (Exception ex) {
            return RuleSettings.defaults();
        }
    }

    private String writeJson(Object obj) {
        try {
            return objectMapper.writeValueAsString(obj);
        } catch (Exception ex) {
            throw new BizException(CommonErrorCode.INTERNAL_ERROR, "JSON 序列化失败");
        }
    }

    private static String str(Object v) {
        return v == null ? null : String.valueOf(v);
    }

    private static long asLong(Object v, long fallback) {
        if (v instanceof Number n) {
            return n.longValue();
        }
        if (v != null) {
            try {
                return Long.parseLong(String.valueOf(v).trim());
            } catch (NumberFormatException ignored) {
            }
        }
        return fallback;
    }

    private static int asInt(Object v, int fallback) {
        if (v instanceof Number n) {
            return n.intValue();
        }
        if (v != null) {
            try {
                return Integer.parseInt(String.valueOf(v).trim());
            } catch (NumberFormatException ignored) {
            }
        }
        return fallback;
    }

    private static Long toLong(Object v) {
        if (v == null) {
            return null;
        }
        if (v instanceof Number n) {
            return n.longValue();
        }
        String s = String.valueOf(v).trim();
        if (s.isEmpty()) {
            return null;
        }
        try {
            return Long.parseLong(s);
        } catch (NumberFormatException ex) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "数值参数格式错误：" + s);
        }
    }
}
