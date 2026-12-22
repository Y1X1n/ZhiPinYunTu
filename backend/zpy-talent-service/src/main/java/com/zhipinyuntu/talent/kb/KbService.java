package com.zhipinyuntu.talent.kb;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.zhipinyuntu.common.error.BizException;
import com.zhipinyuntu.common.error.CommonErrorCode;
import com.zhipinyuntu.common.result.PageResult;
import com.zhipinyuntu.talent.audit.TalentAuditService;
import com.zhipinyuntu.talent.auth.TalentAccessGuard;
import com.zhipinyuntu.talent.auth.TalentContext;
import com.zhipinyuntu.talent.auth.TalentPermissionCatalog;
import com.zhipinyuntu.talent.error.TalentErrorCode;
import com.zhipinyuntu.talent.kb.client.KbAiClient;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

@Service
public class KbService {

    private static final Set<String> PACKAGE_STATUSES = Set.of("DRAFT", "PUBLISHED", "ARCHIVED");
    private static final Set<String> ACTION_TYPES = Set.of(
            "TRAINING", "ROTATION", "PROJECT_STRETCH", "MENTORING");
    private static final Pattern H2_PATTERN = Pattern.compile("(?m)^##(?!#)[ \\t]+(.+?)[ \\t]*$");

    private final KbRepository repository;
    private final TalentAccessGuard guard;
    private final TalentAuditService auditService;
    private final KbPublishValidator publishValidator;
    private final KbVectorSyncService vectorSyncService;
    private final KbAiClient aiClient;
    private final ObjectMapper objectMapper;

    public KbService(KbRepository repository, TalentAccessGuard guard, TalentAuditService auditService,
                     KbPublishValidator publishValidator, KbVectorSyncService vectorSyncService,
                     KbAiClient aiClient, ObjectMapper objectMapper) {
        this.repository = repository;
        this.guard = guard;
        this.auditService = auditService;
        this.publishValidator = publishValidator;
        this.vectorSyncService = vectorSyncService;
        this.aiClient = aiClient;
        this.objectMapper = objectMapper;
    }

    public PageResult<Map<String, Object>> listPackages(String status, Integer page, Integer pageSize) {
        TalentContext ctx = guard.require(TalentPermissionCatalog.KB_VIEW);
        boolean canManage = ctx.hasPermission(TalentPermissionCatalog.KB_MANAGE);
        String effectiveStatus = status == null || status.isBlank() ? null : status.trim().toUpperCase(Locale.ROOT);
        if (effectiveStatus != null && !PACKAGE_STATUSES.contains(effectiveStatus)) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "status 仅允许 DRAFT/PUBLISHED/ARCHIVED");
        }
        if (!canManage) {
            effectiveStatus = "PUBLISHED";
        }
        int p = PageResult.clampPage(page == null ? 1 : page);
        int size = PageResult.clampPageSize(pageSize == null ? 10 : pageSize, 10);
        long total = repository.countPackages(ctx.companyId(), effectiveStatus);
        List<Map<String, Object>> items = total == 0 ? List.of()
                : repository.findPackages(ctx.companyId(), effectiveStatus, (p - 1) * size, size)
                .stream().map(this::toPackageMap).toList();
        return PageResult.of(total, p, size, items);
    }

    @Transactional
    public Map<String, Object> createPackage(Map<String, Object> body) {
        TalentContext ctx = guard.require(TalentPermissionCatalog.KB_MANAGE);
        Map<String, Object> safeBody = body == null ? Map.of() : body;
        String name = text(safeBody.get("name"));
        if (name == null || name.isBlank()) {
            throw new BizException(CommonErrorCode.PARAM_MISSING, "知识包名称 name 必填");
        }
        name = name.trim();
        if (name.length() > 100) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "知识包名称不能超过 100 字");
        }
        Long fromPackageId = toLongOrNull(safeBody.get("fromPackageId"));
        String remark = text(safeBody.get("remark"));

        repository.lockAdvisory("talent-kb-package-version:" + ctx.companyId());
        if (fromPackageId != null) {
            requirePackage(ctx.companyId(), fromPackageId, false);
        }
        int versionNo = repository.nextPackageVersion(ctx.companyId());
        long id = repository.insertPackage(ctx.companyId(), versionNo, name, remark, fromPackageId, ctx.userId());
        if (fromPackageId != null) {
            repository.copyItems(ctx.companyId(), fromPackageId, id);
        }
        auditService.record(ctx.companyId(), "KB_PACKAGE_CREATE", "KB_PACKAGE", String.valueOf(id),
                "新建草稿知识包 v" + versionNo + (fromPackageId == null ? "" : "，复制自包 " + fromPackageId));
        return toPackageMap(requirePackage(ctx.companyId(), id, false));
    }

    public Map<String, Object> getPackage(long id) {
        TalentContext ctx = guard.require(TalentPermissionCatalog.KB_VIEW);
        KbRepository.PackageRow pkg = requirePackage(ctx.companyId(), id, false);
        checkPackageVisible(ctx, pkg);
        List<KbRepository.ItemRow> rows = repository.findItems(ctx.companyId(), id, false);
        Map<String, Object> coachConfig = activeCoachConfig(ctx.companyId());
        List<String> errors = publishValidator.validate(rows, coachConfig);

        Map<String, Object> grouped = new LinkedHashMap<>();
        for (KbRepository.ItemRow row : rows) {
            @SuppressWarnings("unchecked")
            List<Map<String, Object>> bucket = (List<Map<String, Object>>) grouped.computeIfAbsent(
                    row.kbType(), k -> new ArrayList<Map<String, Object>>());
            bucket.add(toItemMap(row));
        }

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("package", toPackageMap(pkg));
        result.put("items", rows.stream().map(this::toItemMap).toList());
        result.put("groupedItems", grouped);
        result.put("validationErrors", errors);
        result.put("canPublish", "DRAFT".equals(pkg.status()) && errors.isEmpty());
        return result;
    }

    @Transactional
    public Map<String, Object> updatePackage(long id, Map<String, Object> body) {
        TalentContext ctx = guard.require(TalentPermissionCatalog.KB_MANAGE);
        Map<String, Object> safeBody = body == null ? Map.of() : body;
        KbRepository.PackageRow pkg = requirePackage(ctx.companyId(), id, true);
        if (!"DRAFT".equals(pkg.status())) {
            throw new BizException(TalentErrorCode.TALENT_KB_STATE_INVALID, "仅 DRAFT 草稿知识包可修改基本信息");
        }
        long expectedVersion = requireExpectedVersion(safeBody, "version");
        if (expectedVersion != pkg.version()) {
            throw new BizException(CommonErrorCode.CONCURRENT_CONFLICT);
        }
        String name = safeBody.containsKey("name") ? text(safeBody.get("name")) : pkg.name();
        if (name == null || name.isBlank() || name.length() > 100) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "知识包名称必填且不超过 100 字");
        }
        String remark = safeBody.containsKey("remark") ? text(safeBody.get("remark")) : pkg.remark();
        boolean isDefault = safeBody.containsKey("isDefault")
                ? toBoolean(safeBody.get("isDefault")) : pkg.isDefault();
        int updated = repository.updatePackageDraft(ctx.companyId(), id, name.trim(), remark, isDefault, expectedVersion);
        if (updated != 1) {
            throw new BizException(CommonErrorCode.CONCURRENT_CONFLICT);
        }
        auditService.record(ctx.companyId(), "KB_PACKAGE_UPDATE", "KB_PACKAGE", String.valueOf(id),
                "更新草稿知识包基本信息");
        return toPackageMap(requirePackage(ctx.companyId(), id, false));
    }

    @Transactional
    public Map<String, Object> createItem(long packageId, Map<String, Object> body) {
        TalentContext ctx = guard.require(TalentPermissionCatalog.KB_MANAGE);
        Map<String, Object> safeBody = body == null ? Map.of() : body;
        KbRepository.PackageRow pkg = requirePackage(ctx.companyId(), packageId, true);
        if (!"DRAFT".equals(pkg.status())) {
            throw new BizException(TalentErrorCode.TALENT_KB_STATE_INVALID, "仅 DRAFT 草稿知识包可新增条目");
        }
        KbRepository.ItemFields fields = buildCreateFields(ctx.companyId(), safeBody);
        if (repository.existsItemCode(packageId, fields.itemCode(), null)) {
            throw new BizException(TalentErrorCode.TALENT_ITEM_CODE_DUPLICATE,
                    "条目编码 " + fields.itemCode() + " 在该知识包内已存在");
        }
        long id;
        try {
            id = repository.insertItem(ctx.companyId(), packageId, fields);
        } catch (DuplicateKeyException ex) {
            throw new BizException(TalentErrorCode.TALENT_ITEM_CODE_DUPLICATE,
                    "条目编码 " + fields.itemCode() + " 在该知识包内已存在");
        }
        auditService.record(ctx.companyId(), "KB_ITEM_CREATE", "KB_ITEM", String.valueOf(id),
                "新增知识条目 " + fields.itemCode() + " (" + fields.kbType() + ")");
        return toItemMap(repository.findItem(ctx.companyId(), id, false).orElseThrow());
    }

    @Transactional
    public Map<String, Object> updateItem(long itemId, Map<String, Object> body) {
        TalentContext ctx = guard.require(TalentPermissionCatalog.KB_MANAGE);
        Map<String, Object> safeBody = body == null ? Map.of() : body;
        KbRepository.ItemRow initial = requireItem(ctx.companyId(), itemId, false);
        KbRepository.PackageRow pkg = requirePackage(ctx.companyId(), initial.packageId(), true);
        if (!"DRAFT".equals(pkg.status())) {
            throw new BizException(TalentErrorCode.TALENT_KB_STATE_INVALID, "所属知识包非 DRAFT，不能修改条目");
        }
        KbRepository.ItemRow current = requireItem(ctx.companyId(), itemId, true);
        Long expected = expectedVersionOrNull(safeBody, "version");
        if (expected != null && expected != current.version()) {
            throw new BizException(CommonErrorCode.CONCURRENT_CONFLICT);
        }
        KbRepository.ItemFields merged = mergeItemFields(ctx.companyId(), current, safeBody);
        if (repository.existsItemCode(pkg.id(), merged.itemCode(), itemId)) {
            throw new BizException(TalentErrorCode.TALENT_ITEM_CODE_DUPLICATE,
                    "条目编码 " + merged.itemCode() + " 在该知识包内已存在");
        }
        try {
            repository.updateItem(itemId, merged);
        } catch (DuplicateKeyException ex) {
            throw new BizException(TalentErrorCode.TALENT_ITEM_CODE_DUPLICATE,
                    "条目编码 " + merged.itemCode() + " 在该知识包内已存在");
        }
        auditService.record(ctx.companyId(), "KB_ITEM_UPDATE", "KB_ITEM", String.valueOf(itemId),
                "更新知识条目 " + merged.itemCode());
        return toItemMap(requireItem(ctx.companyId(), itemId, false));
    }

    @Transactional
    public Map<String, Object> deleteItem(long itemId, Long version) {
        TalentContext ctx = guard.require(TalentPermissionCatalog.KB_MANAGE);
        KbRepository.ItemRow current = requireItem(ctx.companyId(), itemId, false);
        KbRepository.PackageRow pkg = requirePackage(ctx.companyId(), current.packageId(), true);
        if (!"DRAFT".equals(pkg.status())) {
            throw new BizException(TalentErrorCode.TALENT_KB_STATE_INVALID, "所属知识包非 DRAFT，不能删除条目");
        }
        KbRepository.ItemRow locked = requireItem(ctx.companyId(), itemId, true);
        if (version != null && version != locked.version()) {
            throw new BizException(CommonErrorCode.CONCURRENT_CONFLICT);
        }
        repository.deleteItem(itemId);
        auditService.record(ctx.companyId(), "KB_ITEM_DELETE", "KB_ITEM", String.valueOf(itemId),
                "删除草稿知识条目 " + locked.itemCode());
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("deleted", true);
        return result;
    }

    @Transactional
    public Map<String, Object> importText(long packageId, Map<String, Object> body) {
        TalentContext ctx = guard.require(TalentPermissionCatalog.KB_MANAGE);
        Map<String, Object> safeBody = body == null ? Map.of() : body;
        KbRepository.PackageRow pkg = requirePackage(ctx.companyId(), packageId, true);
        if (!"DRAFT".equals(pkg.status())) {
            throw new BizException(TalentErrorCode.TALENT_KB_STATE_INVALID, "仅 DRAFT 草稿知识包可导入文本");
        }
        String kbType = text(safeBody.get("kbType"));
        if (kbType == null || kbType.isBlank()) {
            throw new BizException(CommonErrorCode.PARAM_MISSING, "kbType 必填");
        }
        if (!KbPublishValidator.isValidKbType(kbType)) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "kbType 必须是五类知识类型之一");
        }
        String markdown = text(safeBody.get("markdownText"));
        if (markdown == null || markdown.isBlank()) {
            throw new BizException(CommonErrorCode.PARAM_MISSING, "markdownText 不能为空");
        }
        String defaultJobFamily = text(safeBody.get("defaultJobFamily"));

        List<String[]> sections = new ArrayList<>();
        List<String> warnings = new ArrayList<>();
        Matcher matcher = H2_PATTERN.matcher(markdown);
        List<Integer> starts = new ArrayList<>();
        List<Integer> contentStarts = new ArrayList<>();
        List<String> headings = new ArrayList<>();
        while (matcher.find()) {
            starts.add(matcher.start());
            contentStarts.add(matcher.end());
            headings.add(matcher.group(1).trim());
        }
        if (starts.isEmpty()) {
            sections.add(new String[]{kbType + " 文本导入草稿", markdown.trim()});
            warnings.add("未检测到 Markdown 二级标题（## ），已按全文生成 1 段草稿");
        } else {
            for (int i = 0; i < starts.size(); i++) {
                int end = i + 1 < starts.size() ? starts.get(i + 1) : markdown.length();
                String bodyPart = markdown.substring(contentStarts.get(i), end).trim();
                sections.add(new String[]{headings.get(i), bodyPart.isEmpty() ? headings.get(i) : bodyPart});
            }
        }

        int created = 0;
        int skipped = 0;
        Set<String> seenTitles = new HashSet<>();
        String prefix = switch (kbType) {
            case "COMPETENCY" -> "CMP";
            case "STAR_METHOD" -> "STR";
            case "ANCHOR" -> "ANC";
            case "ATTRACTION" -> "ATT";
            case "DEV_MEASURE" -> "DEV";
            default -> "ITM";
        };
        int seq = 1;
        for (String[] section : sections) {
            String title = section[0].length() > 120 ? section[0].substring(0, 120) : section[0];
            if (!seenTitles.add(title)) {
                skipped++;
                warnings.add("跳过重复二级标题段落: " + title);
                continue;
            }
            String itemCode = "IMP-" + prefix + "-" + String.format(Locale.ROOT, "%03d", seq++);
            while (repository.existsItemCode(packageId, itemCode, null)) {
                itemCode = "IMP-" + prefix + "-" + String.format(Locale.ROOT, "%03d", seq++);
            }
            String dimensionCode = text(safeBody.get("dimensionCode"));
            KbRepository.ItemFields fields = new KbRepository.ItemFields(itemCode, kbType, title,
                    defaultJobFamily, null, null, dimensionCode, section[1],
                    writeJson(Map.of("needsStructuredFill", true, "importSource", "MARKDOWN_H2")),
                    null, true);
            repository.insertItem(ctx.companyId(), packageId, fields);
            created++;
        }
        warnings.add("导入条目均为纯文本草稿（needsStructuredFill=true），发布前请补齐结构化字段");
        auditService.record(ctx.companyId(), "KB_IMPORT_TEXT", "KB_PACKAGE", String.valueOf(packageId),
                "Markdown 导入草稿条目 " + created + " 条，跳过 " + skipped + " 条");
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("createdCount", created);
        result.put("skippedCount", skipped);
        result.put("warnings", warnings);
        return result;
    }

    public Map<String, Object> previewSearch(long packageId, Map<String, Object> body) {
        TalentContext ctx = guard.require(TalentPermissionCatalog.KB_MANAGE);
        Map<String, Object> safeBody = body == null ? Map.of() : body;
        KbRepository.PackageRow pkg = requirePackage(ctx.companyId(), packageId, false);
        String queryText = text(safeBody.get("queryText"));
        if (queryText == null || queryText.isBlank()) {
            throw new BizException(CommonErrorCode.PARAM_MISSING, "queryText 不能为空");
        }
        queryText = queryText.trim();
        if (queryText.length() > 2000) {
            queryText = queryText.substring(0, 2000);
        }

        List<String> kbTypes = resolveKbTypes(safeBody);
        String jobFamily = text(safeBody.get("jobFamily"));
        int topK = clampTopK(safeBody.get("topK"), 5);
        List<KbRepository.ItemRow> pgItems = repository.findItems(ctx.companyId(), packageId, true);

        if ("DRAFT".equals(pkg.status())) {
            List<Map<String, Object>> lexical = lexicalRank(pgItems, queryText, kbTypes, jobFamily, topK,
                    "PG_DRAFT_LEXICAL");
            Map<String, Object> result = new LinkedHashMap<>();
            result.put("items", lexical);
            result.put("retrievalMode", "PG_DRAFT_LEXICAL");
            result.put("packageStatus", pkg.status());
            return result;
        }

        if ("PUBLISHED".equals(pkg.status())) {
            try {
                JsonNode aiResult = aiClient.search(ctx.companyId(), packageId, queryText, kbTypes, jobFamily, topK);
                String mode = aiResult == null ? "" : aiResult.path("retrievalMode").asText("");
                if ("VECTOR".equals(mode) && aiResult.path("items").isArray()) {
                    Map<Long, KbRepository.ItemRow> byId = new HashMap<>();
                    for (KbRepository.ItemRow item : pgItems) {
                        byId.put(item.id(), item);
                    }
                    List<Map<String, Object>> items = new ArrayList<>();
                    for (JsonNode node : aiResult.path("items")) {
                        if (items.size() >= topK) {
                            break;
                        }
                        long itemId = node.path("itemId").asLong(0L);
                        KbRepository.ItemRow fallbackRow = byId.get(itemId);
                        Map<String, Object> row = new LinkedHashMap<>();
                        row.put("itemId", itemId);
                        row.put("itemCode", textOr(node.path("itemCode").asText(null),
                                fallbackRow == null ? "" : fallbackRow.itemCode()));
                        row.put("kbType", textOr(node.path("kbType").asText(null),
                                fallbackRow == null ? "" : fallbackRow.kbType()));
                        row.put("title", textOr(node.path("title").asText(null),
                                fallbackRow == null ? "" : fallbackRow.title()));
                        row.put("snippet", textOr(node.path("snippet").asText(null),
                                fallbackRow == null ? "" : abbreviate(fallbackRow.content(), 120)));
                        row.put("score", node.path("score").isNumber() ? node.path("score").asDouble() : 0.0d);
                        row.put("source", "VECTOR");
                        items.add(row);
                    }
                    Map<String, Object> result = new LinkedHashMap<>();
                    result.put("items", items);
                    result.put("retrievalMode", "VECTOR");
                    result.put("packageStatus", pkg.status());
                    return result;
                }
            } catch (Exception ex) {
                // 已发布包向量服务失败时降级 PG 本地词匹配，如实标 DB_FALLBACK。
            }
            List<Map<String, Object>> fallback = lexicalRank(pgItems, queryText, kbTypes, jobFamily, topK,
                    "DB_FALLBACK");
            Map<String, Object> result = new LinkedHashMap<>();
            result.put("items", fallback);
            result.put("retrievalMode", "DB_FALLBACK");
            result.put("packageStatus", pkg.status());
            return result;
        }

        List<Map<String, Object>> archivedLocal = lexicalRank(pgItems, queryText, kbTypes, jobFamily, topK,
                "DB_FALLBACK");
        Map<String, Object> archivedResult = new LinkedHashMap<>();
        archivedResult.put("items", archivedLocal);
        archivedResult.put("retrievalMode", "DB_FALLBACK");
        archivedResult.put("packageStatus", pkg.status());
        return archivedResult;
    }

    @Transactional
    public Map<String, Object> publishPackage(long id, Map<String, Object> body) {
        TalentContext ctx = guard.require(TalentPermissionCatalog.KB_PUBLISH);
        KbRepository.PackageRow pkg = requirePackage(ctx.companyId(), id, true);
        if (!"DRAFT".equals(pkg.status())) {
            throw new BizException(TalentErrorCode.TALENT_KB_STATE_INVALID, "仅 DRAFT 草稿知识包可发布");
        }
        List<KbRepository.ItemRow> items = repository.findItems(ctx.companyId(), id, false);
        List<String> errors = publishValidator.validate(items, activeCoachConfig(ctx.companyId()));
        if (!errors.isEmpty()) {
            throw new BizException(TalentErrorCode.TALENT_KB_PUBLISH_INVALID, String.join("；", errors));
        }
        boolean isDefault = body != null && body.get("isDefault") != null
                ? toBoolean(body.get("isDefault")) : pkg.isDefault();
        if (isDefault) {
            repository.clearOtherDefaults(ctx.companyId(), id);
        }
        int updated = repository.publishPackage(ctx.companyId(), id, isDefault, ctx.userId());
        if (updated != 1) {
            throw new BizException(CommonErrorCode.CONCURRENT_CONFLICT);
        }
        auditService.record(ctx.companyId(), "KB_PACKAGE_PUBLISH", "KB_PACKAGE", String.valueOf(id),
                "发布知识包 v" + pkg.versionNo() + (isDefault ? " 并设为默认包" : ""));
        vectorSyncService.syncAfterCommit(ctx.companyId(), id);
        return toPackageMap(requirePackage(ctx.companyId(), id, false));
    }

    @Transactional
    public Map<String, Object> archivePackage(long id, Map<String, Object> body) {
        TalentContext ctx = guard.require(TalentPermissionCatalog.KB_PUBLISH);
        KbRepository.PackageRow pkg = requirePackage(ctx.companyId(), id, true);
        if (!"PUBLISHED".equals(pkg.status())) {
            throw new BizException(TalentErrorCode.TALENT_KB_STATE_INVALID, "仅 PUBLISHED 已发布知识包可归档");
        }
        if (pkg.isDefault()) {
            throw new BizException(TalentErrorCode.TALENT_KB_STATE_INVALID,
                    "默认知识包不可归档，请先将其他已发布知识包设为默认");
        }
        long expectedVersion = requireExpectedVersion(body == null ? Map.of() : body, "version");
        if (expectedVersion != pkg.version()) {
            throw new BizException(CommonErrorCode.CONCURRENT_CONFLICT);
        }
        int updated = repository.archivePackage(ctx.companyId(), id, expectedVersion);
        if (updated != 1) {
            throw new BizException(CommonErrorCode.CONCURRENT_CONFLICT);
        }
        auditService.record(ctx.companyId(), "KB_PACKAGE_ARCHIVE", "KB_PACKAGE", String.valueOf(id),
                "归档知识包 v" + pkg.versionNo());
        return toPackageMap(requirePackage(ctx.companyId(), id, false));
    }

    public Map<String, Object> diff(long id, long otherId) {
        TalentContext ctx = guard.require(TalentPermissionCatalog.KB_VIEW);
        KbRepository.PackageRow currentPkg = requirePackage(ctx.companyId(), id, false);
        KbRepository.PackageRow otherPkg = requirePackage(ctx.companyId(), otherId, false);
        checkPackageVisible(ctx, currentPkg);
        checkPackageVisible(ctx, otherPkg);

        Map<String, KbRepository.ItemRow> current = new LinkedHashMap<>();
        for (KbRepository.ItemRow item : repository.findItems(ctx.companyId(), id, false)) {
            current.put(item.itemCode(), item);
        }
        Map<String, KbRepository.ItemRow> other = new LinkedHashMap<>();
        for (KbRepository.ItemRow item : repository.findItems(ctx.companyId(), otherId, false)) {
            other.put(item.itemCode(), item);
        }

        List<Map<String, Object>> added = new ArrayList<>();
        List<Map<String, Object>> removed = new ArrayList<>();
        List<Map<String, Object>> modified = new ArrayList<>();

        for (Map.Entry<String, KbRepository.ItemRow> entry : current.entrySet()) {
            KbRepository.ItemRow otherItem = other.get(entry.getKey());
            if (otherItem == null) {
                added.add(toItemMap(entry.getValue()));
            } else {
                List<String> fields = changedFields(entry.getValue(), otherItem);
                if (!fields.isEmpty()) {
                    Map<String, Object> mod = new LinkedHashMap<>();
                    mod.put("itemCode", entry.getKey());
                    mod.put("fields", fields);
                    mod.put("before", toItemMap(otherItem));
                    mod.put("after", toItemMap(entry.getValue()));
                    modified.add(mod);
                }
            }
        }
        for (Map.Entry<String, KbRepository.ItemRow> entry : other.entrySet()) {
            if (!current.containsKey(entry.getKey())) {
                removed.add(toItemMap(entry.getValue()));
            }
        }

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("basePackageId", otherId);
        result.put("targetPackageId", id);
        result.put("packageId", id);
        result.put("otherId", otherId);
        result.put("addedItems", added);
        result.put("removedItems", removed);
        result.put("modifiedItems", modified);
        result.put("addedCount", added.size());
        result.put("removedCount", removed.size());
        result.put("modifiedCount", modified.size());
        return result;
    }

    /** 非事务方法：同步重灌 Milvus 并返回真实同步成功/失败计数。 */
    public Map<String, Object> rebuildVectors(Map<String, Object> body) {
        TalentContext ctx = guard.require(TalentPermissionCatalog.KB_PUBLISH);
        Long packageId = body == null ? null : toLongOrNull(body.get("packageId"));
        if (packageId == null) {
            throw new BizException(CommonErrorCode.PARAM_MISSING, "packageId 必填");
        }
        requirePackage(ctx.companyId(), packageId, false);
        Map<String, Object> result = vectorSyncService.syncPackageNow(ctx.companyId(), packageId);
        auditService.record(ctx.companyId(), "KB_VECTOR_REBUILD", "KB_PACKAGE", String.valueOf(packageId),
                "向量重灌：启用条目 " + result.get("itemCount") + "，成功 " + result.get("syncedCount")
                        + "，失败 " + result.get("failedCount"));
        return result;
    }

    private KbRepository.ItemFields buildCreateFields(long companyId, Map<String, Object> body) {
        String itemCode = text(body.get("itemCode"));
        String kbType = text(body.get("kbType"));
        String title = text(body.get("title"));
        String content = text(body.get("content"));
        if (itemCode == null || itemCode.isBlank()) {
            throw new BizException(CommonErrorCode.PARAM_MISSING, "itemCode 必填");
        }
        itemCode = itemCode.trim();
        validateItemCode(itemCode);
        if (kbType == null || kbType.isBlank()) {
            throw new BizException(CommonErrorCode.PARAM_MISSING, "kbType 必填");
        }
        if (!KbPublishValidator.isValidKbType(kbType)) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "kbType 必须是五类知识类型之一");
        }
        if (title == null || title.isBlank()) {
            throw new BizException(CommonErrorCode.PARAM_MISSING, "条目标题 title 必填");
        }
        if (title.trim().length() > 120) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "条目标题不能超过 120 字");
        }
        if (content == null || content.isBlank()) {
            throw new BizException(CommonErrorCode.PARAM_MISSING, "条目正文 content 不能为空");
        }

        Map<String, Object> structured = readStructuredOrEmpty(body.get("structured"), true);
        validateStructuredShape(kbType, structured);
        String dimensionCode = body.containsKey("dimensionCode")
                ? text(body.get("dimensionCode")) : text(structured.get("dimensionCode"));
        Long positionId = toLongOrNull(body.get("positionId"));
        if (positionId != null && !repository.positionBelongsToCompany(companyId, positionId)) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "positionId 不属于本企业");
        }
        BigDecimal weight = body.get("weight") == null ? null : parseWeight(body.get("weight"));
        boolean enabled = body.containsKey("enabled") ? toBoolean(body.get("enabled")) : true;
        return new KbRepository.ItemFields(itemCode, kbType, title.trim(), text(body.get("jobFamily")),
                text(body.get("jobLevel")), positionId, blankToNull(dimensionCode), content.trim(),
                writeJson(structured), weight, enabled);
    }

    private KbRepository.ItemFields mergeItemFields(long companyId, KbRepository.ItemRow current,
                                                    Map<String, Object> body) {
        String itemCode = body.containsKey("itemCode") ? text(body.get("itemCode")) : current.itemCode();
        if (itemCode == null || itemCode.isBlank()) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "itemCode 不能为空");
        }
        itemCode = itemCode.trim();
        validateItemCode(itemCode);
        String kbType = body.containsKey("kbType") ? text(body.get("kbType")) : current.kbType();
        if (!KbPublishValidator.isValidKbType(kbType)) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "kbType 不合法");
        }
        String title = body.containsKey("title") ? text(body.get("title")) : current.title();
        if (title == null || title.isBlank() || title.trim().length() > 120) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "title 必填且不超过 120 字");
        }
        String content = body.containsKey("content") ? text(body.get("content")) : current.content();
        if (content == null || content.isBlank()) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "content 不能为空");
        }
        Map<String, Object> structured = body.containsKey("structured")
                ? readStructuredOrEmpty(body.get("structured"), false)
                : parseMap(current.structuredJson());
        validateStructuredShape(kbType, structured);

        String jobFamily = body.containsKey("jobFamily") ? text(body.get("jobFamily")) : current.jobFamily();
        String jobLevel = body.containsKey("jobLevel") ? text(body.get("jobLevel")) : current.jobLevel();
        String dimensionCode = body.containsKey("dimensionCode") ? text(body.get("dimensionCode"))
                : current.dimensionCode() != null ? current.dimensionCode() : text(structured.get("dimensionCode"));
        Long positionId = body.containsKey("positionId")
                ? toLongOrNull(body.get("positionId")) : current.positionId();
        if (positionId != null && !repository.positionBelongsToCompany(companyId, positionId)) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "positionId 不属于本企业");
        }
        BigDecimal weight = body.containsKey("weight")
                ? (body.get("weight") == null ? null : parseWeight(body.get("weight"))) : current.weight();
        boolean enabled = body.containsKey("enabled") ? toBoolean(body.get("enabled")) : current.enabled();
        return new KbRepository.ItemFields(itemCode, kbType, title.trim(), blankToNull(jobFamily),
                blankToNull(jobLevel), positionId, blankToNull(dimensionCode), content.trim(),
                writeJson(structured), weight, enabled);
    }

    private void validateStructuredShape(String kbType, Map<String, Object> structured) {
        if (structured.containsKey("dimensionCode") && structured.get("dimensionCode") != null
                && !(structured.get("dimensionCode") instanceof String)) {
            throw new BizException(TalentErrorCode.TALENT_KB_STRUCTURE_INVALID, "structured.dimensionCode 必须为字符串");
        }
        switch (kbType) {
            case "STAR_METHOD" -> {
                Object keywords = structured.get("triggerKeywords");
                if (keywords != null) {
                    if (!(keywords instanceof List<?> list)
                            || list.stream().anyMatch(v -> !(v instanceof String))) {
                        throw new BizException(TalentErrorCode.TALENT_KB_STRUCTURE_INVALID,
                                "structured.triggerKeywords 必须为字符串数组");
                    }
                }
            }
            case "ANCHOR" -> {
                Object levels = structured.get("levels");
                if (levels != null && !(levels instanceof List<?>) && !(levels instanceof Map<?, ?>)) {
                    throw new BizException(TalentErrorCode.TALENT_KB_STRUCTURE_INVALID,
                            "structured.levels 必须为数组或对象");
                }
            }
            case "DEV_MEASURE" -> {
                Object action = structured.get("actionType");
                if (action != null && (!(action instanceof String s) || !ACTION_TYPES.contains(s))) {
                    throw new BizException(TalentErrorCode.TALENT_KB_STRUCTURE_INVALID,
                            "structured.actionType 必须为 TRAINING/ROTATION/PROJECT_STRETCH/MENTORING");
                }
                Object dims = structured.get("targetDimensions");
                if (dims != null && !(dims instanceof List<?>)) {
                    throw new BizException(TalentErrorCode.TALENT_KB_STRUCTURE_INVALID,
                            "structured.targetDimensions 必须为数组");
                }
            }
            default -> {
            }
        }
    }

    private List<Map<String, Object>> lexicalRank(List<KbRepository.ItemRow> rows, String query,
                                                  List<String> kbTypes, String jobFamily, int topK,
                                                  String source) {
        List<Map<String, Object>> scored = new ArrayList<>();
        for (KbRepository.ItemRow item : rows) {
            if (kbTypes != null && !kbTypes.isEmpty() && !kbTypes.contains(item.kbType())) {
                continue;
            }
            if (jobFamily != null && !jobFamily.isBlank() && item.jobFamily() != null
                    && !jobFamily.equals(item.jobFamily())) {
                continue;
            }
            double score = lexicalScore(query, item.title() + "\n" + item.content() + "\n" + item.structuredJson());
            if (score <= 0.0d) {
                continue;
            }
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("itemId", item.id());
            row.put("itemCode", item.itemCode());
            row.put("kbType", item.kbType());
            row.put("title", item.title());
            row.put("snippet", snippet(item.content(), query));
            row.put("score", score);
            row.put("source", source);
            scored.add(row);
        }
        scored.sort((a, b) -> {
            int byScore = Double.compare(((Number) b.get("score")).doubleValue(),
                    ((Number) a.get("score")).doubleValue());
            if (byScore != 0) {
                return byScore;
            }
            return Long.compare(((Number) a.get("itemId")).longValue(), ((Number) b.get("itemId")).longValue());
        });
        return scored.size() > topK ? new ArrayList<>(scored.subList(0, topK)) : scored;
    }

    static double lexicalScore(String queryRaw, String textRaw) {
        String q = queryRaw == null ? "" : queryRaw.trim().toLowerCase(Locale.ROOT);
        String t = textRaw == null ? "" : textRaw.toLowerCase(Locale.ROOT);
        if (q.isEmpty() || t.isEmpty()) {
            return 0.0d;
        }
        if (q.length() == 1) {
            return t.contains(q) ? 1.0d : 0.0d;
        }
        Set<String> qBigrams = bigrams(q);
        Set<String> tBigrams = bigrams(t);
        int hit = 0;
        for (String bg : qBigrams) {
            if (t.contains(bg)) {
                hit++;
            }
        }
        double coverage = qBigrams.isEmpty() ? 0.0d : (double) hit / qBigrams.size();
        int intersection = 0;
        for (String bg : qBigrams) {
            if (tBigrams.contains(bg)) {
                intersection++;
            }
        }
        double dice = (double) (2 * intersection) / (qBigrams.size() + tBigrams.size());
        double score = 0.65d * coverage + 0.35d * dice;
        if (t.contains(q)) {
            score += 0.25d;
        }
        score = Math.min(1.0d, score);
        return Math.round(score * 10000.0d) / 10000.0d;
    }

    private static Set<String> bigrams(String value) {
        Set<String> result = new LinkedHashSet<>();
        for (int i = 0; i + 1 < value.length(); i++) {
            char a = value.charAt(i);
            char b = value.charAt(i + 1);
            if (Character.isWhitespace(a) || Character.isWhitespace(b)) {
                continue;
            }
            result.add(value.substring(i, i + 2));
        }
        return result;
    }

    private static String snippet(String content, String query) {
        if (content == null) {
            return "";
        }
        String lower = content.toLowerCase(Locale.ROOT);
        int idx = lower.indexOf(query.toLowerCase(Locale.ROOT));
        if (idx < 0) {
            return abbreviate(content, 120);
        }
        int start = Math.max(0, idx - 30);
        int end = Math.min(content.length(), idx + query.length() + 70);
        return (start > 0 ? "…" : "") + content.substring(start, end) + (end < content.length() ? "…" : "");
    }

    private static String abbreviate(String text, int max) {
        if (text == null) return "";
        return text.length() <= max ? text : text.substring(0, max) + "…";
    }

    private List<String> resolveKbTypes(Map<String, Object> body) {
        List<String> result = new ArrayList<>();
        Object rawList = body.get("kbTypes");
        if (rawList instanceof List<?> list) {
            for (Object item : list) {
                String type = item == null ? null : String.valueOf(item);
                if (!KbPublishValidator.isValidKbType(type)) {
                    throw new BizException(CommonErrorCode.PARAM_INVALID, "非法 kbType: " + type);
                }
                result.add(type);
            }
        }
        String single = text(body.get("kbType"));
        if (single != null && !single.isBlank()) {
            if (!KbPublishValidator.isValidKbType(single)) {
                throw new BizException(CommonErrorCode.PARAM_INVALID, "非法 kbType: " + single);
            }
            if (!result.contains(single)) {
                result.add(single);
            }
        }
        return result;
    }

    private static int clampTopK(Object raw, int defaultValue) {
        if (raw == null) {
            return defaultValue;
        }
        int value;
        if (raw instanceof Number n) {
            value = n.intValue();
        } else {
            try {
                value = Integer.parseInt(String.valueOf(raw));
            } catch (NumberFormatException ex) {
                throw new BizException(CommonErrorCode.PARAM_INVALID, "topK 必须为整数");
            }
        }
        return Math.max(1, Math.min(20, value));
    }

    private List<String> changedFields(KbRepository.ItemRow a, KbRepository.ItemRow b) {
        List<String> fields = new ArrayList<>();
        if (!java.util.Objects.equals(a.kbType(), b.kbType())) fields.add("kbType");
        if (!java.util.Objects.equals(a.title(), b.title())) fields.add("title");
        if (!java.util.Objects.equals(a.content(), b.content())) fields.add("content");
        if (!parseMap(a.structuredJson()).equals(parseMap(b.structuredJson()))) fields.add("structured");
        if (!java.util.Objects.equals(a.jobFamily(), b.jobFamily())) fields.add("jobFamily");
        if (!java.util.Objects.equals(a.jobLevel(), b.jobLevel())) fields.add("jobLevel");
        if (!java.util.Objects.equals(a.positionId(), b.positionId())) fields.add("positionId");
        if (!java.util.Objects.equals(a.dimensionCode(), b.dimensionCode())) fields.add("dimensionCode");
        boolean weightEqual = a.weight() == null ? b.weight() == null
                : b.weight() != null && a.weight().compareTo(b.weight()) == 0;
        if (!weightEqual) fields.add("weight");
        if (a.enabled() != b.enabled()) fields.add("enabled");
        return fields;
    }

    private Map<String, Object> activeCoachConfig(long companyId) {
        return repository.findActiveRule(companyId, "COACH_SCORE")
                .map(row -> parseMap(row.configJson())).orElse(null);
    }

    private KbRepository.PackageRow requirePackage(long companyId, long id, boolean forUpdate) {
        return repository.findPackage(companyId, id, forUpdate)
                .orElseThrow(() -> new BizException(CommonErrorCode.PARAM_INVALID, "知识包不存在: " + id));
    }

    private KbRepository.ItemRow requireItem(long companyId, long id, boolean forUpdate) {
        return repository.findItem(companyId, id, forUpdate)
                .orElseThrow(() -> new BizException(CommonErrorCode.PARAM_INVALID, "知识条目不存在: " + id));
    }

    private void checkPackageVisible(TalentContext ctx, KbRepository.PackageRow pkg) {
        if (!"PUBLISHED".equals(pkg.status()) && !ctx.hasPermission(TalentPermissionCatalog.KB_MANAGE)) {
            throw new BizException(CommonErrorCode.FORBIDDEN, "非知识管理员仅可查看 PUBLISHED 知识包");
        }
    }

    private Map<String, Object> toPackageMap(KbRepository.PackageRow pkg) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("id", pkg.id());
        map.put("versionNo", pkg.versionNo());
        map.put("name", pkg.name());
        map.put("status", pkg.status());
        map.put("isDefault", pkg.isDefault());
        map.put("itemCount", pkg.itemCount());
        map.put("publishedAt", pkg.publishedAt());
        map.put("remark", pkg.remark());
        map.put("version", pkg.version());
        map.put("baseVersionId", pkg.baseVersionId());
        map.put("createdBy", pkg.createdBy());
        map.put("publishedBy", pkg.publishedBy());
        return map;
    }

    private Map<String, Object> toItemMap(KbRepository.ItemRow item) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("id", item.id());
        map.put("packageId", item.packageId());
        map.put("itemCode", item.itemCode());
        map.put("kbType", item.kbType());
        map.put("title", item.title());
        map.put("jobFamily", item.jobFamily());
        map.put("jobLevel", item.jobLevel());
        map.put("positionId", item.positionId());
        map.put("dimensionCode", item.dimensionCode());
        map.put("content", item.content());
        map.put("structured", parseMap(item.structuredJson()));
        map.put("weight", item.weight());
        map.put("enabled", item.enabled());
        map.put("vectorStatus", item.vectorStatus());
        map.put("version", item.version());
        return map;
    }

    private Map<String, Object> parseMap(String json) {
        if (json == null || json.isBlank()) {
            return new LinkedHashMap<>();
        }
        try {
            Map<String, Object> parsed = objectMapper.readValue(json, new TypeReference<Map<String, Object>>() { });
            return parsed == null ? new LinkedHashMap<>() : parsed;
        } catch (Exception ex) {
            return new LinkedHashMap<>();
        }
    }

    private Map<String, Object> readStructuredOrEmpty(Object raw, boolean emptyIfMissing) {
        if (raw == null) {
            if (emptyIfMissing) {
                return new LinkedHashMap<>();
            }
            throw new BizException(TalentErrorCode.TALENT_KB_STRUCTURE_INVALID, "structured 不能为空");
        }
        if (!(raw instanceof Map<?, ?> map)) {
            throw new BizException(TalentErrorCode.TALENT_KB_STRUCTURE_INVALID, "structured 必须为 JSON 对象");
        }
        Map<String, Object> result = new LinkedHashMap<>();
        for (Map.Entry<?, ?> e : map.entrySet()) {
            result.put(String.valueOf(e.getKey()), e.getValue());
        }
        return result;
    }

    private String writeJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (Exception ex) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "JSON 序列化失败");
        }
    }

    private static void validateItemCode(String code) {
        if (!code.matches("[\\p{L}\\p{N}_-]{2,64}")) {
            throw new BizException(CommonErrorCode.PARAM_INVALID,
                    "itemCode 长度需为 2–64 且仅含字母、数字、下划线或连字符");
        }
    }

    private static BigDecimal parseWeight(Object raw) {
        BigDecimal value = parseDecimalString(raw);
        if (value == null || value.compareTo(BigDecimal.ZERO) < 0
                || value.compareTo(new BigDecimal("9999.99")) > 0) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "weight 必须为 0–9999.99 的数字");
        }
        return value;
    }

    private static BigDecimal parseDecimalString(Object raw) {
        try {
            return raw == null ? null : new BigDecimal(String.valueOf(raw).trim());
        } catch (Exception ex) {
            return null;
        }
    }

    static long requireExpectedVersion(Map<String, Object> body, String primaryKey) {
        Long value = expectedVersionOrNull(body, primaryKey);
        if (value == null) {
            throw new BizException(CommonErrorCode.PARAM_MISSING, primaryKey + " 必填（乐观锁版本）");
        }
        return value;
    }

    static Long expectedVersionOrNull(Map<String, Object> body, String primaryKey) {
        Object raw = body.get(primaryKey);
        if (raw == null) {
            raw = body.get("expectedVersion");
        }
        return raw == null ? null : toLongOrNull(raw);
    }

    static Long toLongOrNull(Object raw) {
        if (raw == null) return null;
        if (raw instanceof Number n) return n.longValue();
        String text = String.valueOf(raw).trim();
        if (text.isEmpty()) return null;
        try {
            return Long.parseLong(text);
        } catch (NumberFormatException ex) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "整数参数格式错误: " + text);
        }
    }

    static boolean toBoolean(Object raw) {
        if (raw instanceof Boolean b) return b;
        if (raw instanceof Number n) return n.intValue() != 0;
        if (raw != null) {
            String s = String.valueOf(raw).trim();
            if ("true".equalsIgnoreCase(s)) return true;
            if ("false".equalsIgnoreCase(s)) return false;
        }
        throw new BizException(CommonErrorCode.PARAM_INVALID, "布尔参数格式错误");
    }

    private static String text(Object raw) {
        return raw == null ? null : String.valueOf(raw);
    }

    private static String blankToNull(String text) {
        return text == null || text.isBlank() ? null : text.trim();
    }

    private static String textOr(String value, String fallback) {
        return value == null || value.isBlank() ? (fallback == null ? "" : fallback) : value;
    }
}
