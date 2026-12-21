package com.zhipinyuntu.user.service;

import com.zhipinyuntu.common.error.BizException;
import com.zhipinyuntu.common.error.CommonErrorCode;
import com.zhipinyuntu.common.result.PageResult;
import com.zhipinyuntu.user.domain.AdminPermissionCatalog;
import com.zhipinyuntu.user.domain.Announcement;
import com.zhipinyuntu.user.domain.DictItem;
import com.zhipinyuntu.user.domain.RiskConfigEntry;
import com.zhipinyuntu.user.domain.SensitiveWord;
import com.zhipinyuntu.user.dto.AnnouncementActiveItem;
import com.zhipinyuntu.user.dto.AnnouncementItem;
import com.zhipinyuntu.user.dto.AnnouncementRequest;
import com.zhipinyuntu.user.dto.BatchSensitiveWordsRequest;
import com.zhipinyuntu.user.dto.BatchSensitiveWordsResponse;
import com.zhipinyuntu.user.dto.CreateDictItemRequest;
import com.zhipinyuntu.user.dto.CreateSensitiveWordRequest;
import com.zhipinyuntu.user.dto.DictItemResponse;
import com.zhipinyuntu.user.dto.DictListResponse;
import com.zhipinyuntu.user.dto.DictTypeItem;
import com.zhipinyuntu.user.dto.RiskConfigResponse;
import com.zhipinyuntu.user.dto.RiskRulesResponse;
import com.zhipinyuntu.user.dto.RiskRulesResponse.RiskRuleWord;
import com.zhipinyuntu.user.dto.SensitiveWordItem;
import com.zhipinyuntu.user.dto.UpdateDictItemRequest;
import com.zhipinyuntu.user.dto.UpdateRiskConfigRequest;
import com.zhipinyuntu.user.dto.UpdateSensitiveWordRequest;
import com.zhipinyuntu.user.error.UserErrorCode;
import com.zhipinyuntu.user.repository.SystemConfigRepository;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 系统配置业务（ADM-SYS-01 / ADM-SYS-02 / ADM-SYS-04，M7_CONTRACTS §2）：
 * 数据字典、公告管理、风控规则配置与敏感词库（含公共读接口与内部敏感词接口数据）。
 *
 * @author zhipinyuntu
 */
@Service
public class SystemConfigService {

    private static final int DEFAULT_PAGE_SIZE = 10;
    private static final int DICT_LABEL_MAX = 50;
    private static final int ANNOUNCEMENT_TITLE_MAX = 100;
    private static final int ANNOUNCEMENT_CONTENT_MAX = 2000;
    private static final int ANNOUNCEMENT_LINK_MAX = 300;
    private static final int WORD_MAX = 50;
    private static final int WORD_CATEGORY_MAX = 20;
    private static final int BATCH_MIN = 1;
    private static final int BATCH_MAX = 200;
    private static final String DEFAULT_WORD_CATEGORY = "违禁词";
    private static final String DEFAULT_WORD_LEVEL = "MEDIUM";
    private static final Set<String> ANNOUNCEMENT_TYPES = Set.of("NOTICE", "BANNER");
    private static final Set<String> WORD_LEVELS = Set.of("HIGH", "MEDIUM", "LOW");
    private static final Map<String, String> DICT_TYPES = AdminPermissionCatalog.DICT_TYPES;

    private final SystemConfigRepository repository;
    private final AdminAuditService adminAuditService;

    public SystemConfigService(SystemConfigRepository repository, AdminAuditService adminAuditService) {
        this.repository = repository;
        this.adminAuditService = adminAuditService;
    }

    // ------------------------------------------------------------------ 数据字典

    /**
     * 管理端字典列表（GET /api/user/admin/system/dicts）：type 空=全部，非法 10002；
     * 类型按目录顺序，类内 sort_order ASC, id ASC。
     */
    @Transactional(readOnly = true)
    public DictListResponse listDicts(String typeParam) {
        String type = normalizeDictTypeOrNull(typeParam);
        List<DictTypeItem> types = DICT_TYPES.entrySet().stream()
                .map(entry -> new DictTypeItem(entry.getKey(), entry.getValue()))
                .toList();
        Map<String, Integer> typeOrder = typeOrder();
        List<DictItemResponse> items = repository.findDictItems(type).stream()
                .sorted(Comparator.comparingInt((DictItem item) -> typeOrder.getOrDefault(item.dictType(), Integer.MAX_VALUE))
                        .thenComparingInt(DictItem::sortOrder)
                        .thenComparingLong(DictItem::id))
                .map(SystemConfigService::toDictItemResponse)
                .toList();
        return new DictListResponse(types, items);
    }

    /**
     * 新增字典项：type 非法 10002；label 去空白 1-50；同类型下 label 重复 10002「该字典项已存在」；
     * sortOrder 缺省取当前类型最大值 + 1；enabled=true。
     */
    @Transactional
    public DictItemResponse createDictItem(long operatorUid, CreateDictItemRequest request) {
        String type = normalizeDictTypeOrNull(request.type());
        if (type == null) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "字典类型不能为空");
        }
        String label = requireDictLabel(request.label());
        if (repository.findDictItemByTypeAndLabel(type, label).isPresent()) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "该字典项已存在");
        }
        int sortOrder = request.sortOrder() != null
                ? request.sortOrder()
                : repository.maxDictSortOrder(type) + 1;
        DictItem created;
        try {
            created = repository.insertDictItem(type, label, sortOrder);
        } catch (DuplicateKeyException ex) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "该字典项已存在");
        }
        adminAuditService.record(operatorUid, AdminAuditService.ACTION_DICT_CREATED, created.id(),
                created.dictType() + ": " + created.label());
        return toDictItemResponse(created);
    }

    /**
     * 修改字典项（部分更新）：不存在 21007；label 重复（排除自身）10002。
     */
    @Transactional
    public DictItemResponse updateDictItem(long operatorUid, long id, UpdateDictItemRequest request) {
        DictItem existing = repository.findDictItemById(id)
                .orElseThrow(() -> new BizException(UserErrorCode.CONFIG_NOT_FOUND));
        String label = existing.label();
        if (request.label() != null) {
            label = requireDictLabel(request.label());
            DictItem duplicate = repository.findDictItemByTypeAndLabel(existing.dictType(), label).orElse(null);
            if (duplicate != null && duplicate.id() != id) {
                throw new BizException(CommonErrorCode.PARAM_INVALID, "该字典项已存在");
            }
        }
        int sortOrder = request.sortOrder() != null ? request.sortOrder() : existing.sortOrder();
        boolean enabled = request.enabled() != null ? request.enabled() : existing.enabled();
        DictItem updated;
        try {
            updated = repository.updateDictItem(id, label, sortOrder, enabled)
                    .orElseThrow(() -> new BizException(UserErrorCode.CONFIG_NOT_FOUND));
        } catch (DuplicateKeyException ex) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "该字典项已存在");
        }
        adminAuditService.record(operatorUid, AdminAuditService.ACTION_DICT_UPDATED, id,
                updated.dictType() + ": " + updated.label());
        return toDictItemResponse(updated);
    }

    /**
     * 删除字典项：不存在 21007。
     */
    @Transactional
    public void deleteDictItem(long operatorUid, long id) {
        DictItem existing = repository.findDictItemById(id)
                .orElseThrow(() -> new BizException(UserErrorCode.CONFIG_NOT_FOUND));
        repository.deleteDictItem(id);
        adminAuditService.record(operatorUid, AdminAuditService.ACTION_DICT_DELETED, id,
                existing.dictType() + ": " + existing.label());
    }

    /**
     * 公共字典（GET /api/user/dicts）：仅启用项；类型顺序固定，类内 sort_order ASC, id ASC；
     * 无启用项的类型返回空数组。
     */
    @Transactional(readOnly = true)
    public Map<String, List<String>> publicDicts() {
        Map<String, List<DictItem>> grouped = new LinkedHashMap<>();
        for (String type : DICT_TYPES.keySet()) {
            grouped.put(type, new ArrayList<>());
        }
        for (DictItem item : repository.findDictItems(null)) {
            if (!item.enabled()) {
                continue;
            }
            List<DictItem> bucket = grouped.get(item.dictType());
            if (bucket != null) {
                bucket.add(item);
            }
        }
        Map<String, List<String>> result = new LinkedHashMap<>();
        Comparator<DictItem> order = Comparator.comparingInt(DictItem::sortOrder).thenComparingLong(DictItem::id);
        for (Map.Entry<String, List<DictItem>> entry : grouped.entrySet()) {
            result.put(entry.getKey(), entry.getValue().stream()
                    .sorted(order)
                    .map(DictItem::label)
                    .toList());
        }
        return result;
    }

    // ------------------------------------------------------------------ 公告

    /**
     * 公告分页列表（created_at DESC, id DESC）：type / enabled 非法 10002；keyword 对 title ILIKE。
     */
    @Transactional(readOnly = true)
    public PageResult<AnnouncementItem> listAnnouncements(String typeParam, String enabledParam, String keyword,
                                                          int pageParam, int pageSizeParam) {
        String type = normalizeAnnouncementTypeFilter(typeParam);
        Boolean enabled = parseBooleanParam(enabledParam);
        String keywordPattern = AdminUserService.toLikePattern(keyword);
        int page = PageResult.clampPage(pageParam);
        int pageSize = PageResult.clampPageSize(pageSizeParam, DEFAULT_PAGE_SIZE);

        long total = repository.countAnnouncements(type, enabled, keywordPattern);
        if (total == 0) {
            return PageResult.of(0, page, pageSize, List.of());
        }
        List<AnnouncementItem> items = repository
                .findAnnouncements(type, enabled, keywordPattern, pageSize, (long) (page - 1) * pageSize)
                .stream()
                .map(AnnouncementItem::from)
                .toList();
        return PageResult.of(total, page, pageSize, items);
    }

    /**
     * 新建公告：title 1-100、content 1-2000、linkUrl ≤300 且以 http:// / https:// / / 开头、
     * endAt 晚于 startAt（均非空时）；type 缺省 NOTICE、enabled 缺省 false、sortOrder 缺省 0；createdBy=当前管理员。
     */
    @Transactional
    public AnnouncementItem createAnnouncement(long adminUid, AnnouncementRequest request) {
        String title = requireAnnouncementTitle(request.title());
        String content = requireAnnouncementContent(request.content());
        String type = normalizeAnnouncementType(request.type(), false);
        String linkUrl = normalizeLinkUrl(request.linkUrl());
        boolean enabled = request.enabled() != null && request.enabled();
        int sortOrder = request.sortOrder() != null ? request.sortOrder() : 0;
        Instant startAt = toInstant(request.startAt());
        Instant endAt = toInstant(request.endAt());
        validateTimeRange(startAt, endAt);
        Announcement created = repository.insertAnnouncement(title, content, type, linkUrl, enabled, sortOrder,
                startAt, endAt, adminUid);
        adminAuditService.record(adminUid, AdminAuditService.ACTION_ANNOUNCEMENT_CREATED, created.id(),
                created.title());
        return AnnouncementItem.from(created);
    }

    /**
     * 编辑公告（全量替换）：title / content / type 必填；linkUrl / startAt / endAt 传 null 表示清空；
     * enabled / sortOrder 缺省沿用原值；不存在 21007；校验同新建。
     */
    @Transactional
    public AnnouncementItem updateAnnouncement(long adminUid, long id, AnnouncementRequest request) {
        Announcement existing = repository.findAnnouncementById(id)
                .orElseThrow(() -> new BizException(UserErrorCode.CONFIG_NOT_FOUND));
        String title = requireAnnouncementTitle(request.title());
        String content = requireAnnouncementContent(request.content());
        String type = normalizeAnnouncementType(request.type(), true);
        String linkUrl = normalizeLinkUrl(request.linkUrl());
        boolean enabled = request.enabled() != null ? request.enabled() : existing.enabled();
        int sortOrder = request.sortOrder() != null ? request.sortOrder() : existing.sortOrder();
        Instant startAt = toInstant(request.startAt());
        Instant endAt = toInstant(request.endAt());
        validateTimeRange(startAt, endAt);
        Announcement updated = repository.updateAnnouncement(id, title, content, type, linkUrl, enabled, sortOrder,
                        startAt, endAt)
                .orElseThrow(() -> new BizException(UserErrorCode.CONFIG_NOT_FOUND));
        adminAuditService.record(adminUid, AdminAuditService.ACTION_ANNOUNCEMENT_UPDATED, id, updated.title());
        return AnnouncementItem.from(updated);
    }

    /**
     * 删除公告：不存在 21007。
     */
    @Transactional
    public void deleteAnnouncement(long adminUid, long id) {
        Announcement existing = repository.findAnnouncementById(id)
                .orElseThrow(() -> new BizException(UserErrorCode.CONFIG_NOT_FOUND));
        repository.deleteAnnouncement(id);
        adminAuditService.record(adminUid, AdminAuditService.ACTION_ANNOUNCEMENT_DELETED, id, existing.title());
    }

    /**
     * 公共生效公告（GET /api/user/announcements/active）：
     * enabled=true 且在生效时间窗口内，排序 sort_order ASC, id DESC。
     */
    @Transactional(readOnly = true)
    public List<AnnouncementActiveItem> activeAnnouncements() {
        return repository.findActiveAnnouncements().stream()
                .map(AnnouncementActiveItem::from)
                .toList();
    }

    // ------------------------------------------------------------------ 风控规则

    /**
     * 读取风控规则配置（GET /api/user/admin/system/risk-config）。
     */
    @Transactional(readOnly = true)
    public RiskConfigResponse getRiskConfig() {
        RiskConfigEntry sensitive = repository.findRiskConfigEntry(RiskConfigEntry.KEY_SENSITIVE_ENABLED)
                .orElse(null);
        RiskConfigEntry block = repository.findRiskConfigEntry(RiskConfigEntry.KEY_BLOCK_ON_HIGH)
                .orElse(null);
        boolean sensitiveEnabled = sensitive != null && Boolean.parseBoolean(sensitive.value());
        boolean blockOnHigh = block != null && Boolean.parseBoolean(block.value());
        Instant updatedAt = maxUpdatedAt(sensitive, block);
        return new RiskConfigResponse(sensitiveEnabled, blockOnHigh, toOffset(updatedAt));
    }

    /**
     * 更新风控规则配置（PUT /api/user/admin/system/risk-config）：两字段均必填（10002）。
     */
    @Transactional
    public RiskConfigResponse updateRiskConfig(long operatorUid, UpdateRiskConfigRequest request) {
        if (request.sensitiveEnabled() == null || request.blockOnHigh() == null) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "sensitiveEnabled 与 blockOnHigh 均为必填");
        }
        repository.upsertRiskConfig(RiskConfigEntry.KEY_SENSITIVE_ENABLED,
                Boolean.toString(request.sensitiveEnabled()));
        repository.upsertRiskConfig(RiskConfigEntry.KEY_BLOCK_ON_HIGH,
                Boolean.toString(request.blockOnHigh()));
        adminAuditService.record(operatorUid, AdminAuditService.ACTION_RISK_CONFIG_UPDATED, null,
                "sensitiveEnabled=" + request.sensitiveEnabled() + ", blockOnHigh=" + request.blockOnHigh());
        return getRiskConfig();
    }

    // ------------------------------------------------------------------ 敏感词

    /**
     * 敏感词分页列表（created_at DESC, id DESC）：level 非法 10002；keyword 对 word ILIKE。
     */
    @Transactional(readOnly = true)
    public PageResult<SensitiveWordItem> listSensitiveWords(String keyword, String levelParam, String enabledParam,
                                                            int pageParam, int pageSizeParam) {
        String level = normalizeWordLevelFilter(levelParam);
        Boolean enabled = parseBooleanParam(enabledParam);
        String keywordPattern = AdminUserService.toLikePattern(keyword);
        int page = PageResult.clampPage(pageParam);
        int pageSize = PageResult.clampPageSize(pageSizeParam, DEFAULT_PAGE_SIZE);

        long total = repository.countSensitiveWords(level, enabled, keywordPattern);
        if (total == 0) {
            return PageResult.of(0, page, pageSize, List.of());
        }
        List<SensitiveWordItem> items = repository
                .findSensitiveWords(level, enabled, keywordPattern, pageSize, (long) (page - 1) * pageSize)
                .stream()
                .map(SensitiveWordItem::from)
                .toList();
        return PageResult.of(total, page, pageSize, items);
    }

    /**
     * 新增敏感词：word 去空白 1-50；category 缺省「违禁词」（≤20）；level 缺省 MEDIUM；
     * word 重复（大小写不敏感）→ 10002「敏感词已存在」。
     */
    @Transactional
    public SensitiveWordItem createSensitiveWord(long operatorUid, CreateSensitiveWordRequest request) {
        String word = requireWord(request.word());
        String category = normalizeCategory(request.category(), true);
        String level = normalizeLevel(request.level(), true);
        if (repository.findSensitiveWordByWordIgnoreCase(word).isPresent()) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "敏感词已存在");
        }
        SensitiveWord created;
        try {
            created = repository.insertSensitiveWord(word, category, level);
        } catch (DuplicateKeyException ex) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "敏感词已存在");
        }
        adminAuditService.record(operatorUid, AdminAuditService.ACTION_SENSITIVE_WORD_CREATED, created.id(),
                created.word());
        return SensitiveWordItem.from(created);
    }

    /**
     * 修改敏感词（部分更新）：不存在 21007；改名重复（排除自身、大小写不敏感）→ 10002「敏感词已存在」。
     */
    @Transactional
    public SensitiveWordItem updateSensitiveWord(long operatorUid, long id, UpdateSensitiveWordRequest request) {
        SensitiveWord existing = repository.findSensitiveWordById(id)
                .orElseThrow(() -> new BizException(UserErrorCode.CONFIG_NOT_FOUND));
        String word = existing.word();
        if (request.word() != null) {
            word = requireWord(request.word());
            SensitiveWord duplicate = repository.findSensitiveWordByWordIgnoreCase(word).orElse(null);
            if (duplicate != null && duplicate.id() != id) {
                throw new BizException(CommonErrorCode.PARAM_INVALID, "敏感词已存在");
            }
        }
        String category = existing.category();
        if (request.category() != null) {
            category = normalizeCategory(request.category(), false);
        }
        String level = existing.level();
        if (request.level() != null) {
            level = normalizeLevel(request.level(), false);
        }
        boolean enabled = request.enabled() != null ? request.enabled() : existing.enabled();
        SensitiveWord updated;
        try {
            updated = repository.updateSensitiveWord(id, word, category, level, enabled)
                    .orElseThrow(() -> new BizException(UserErrorCode.CONFIG_NOT_FOUND));
        } catch (DuplicateKeyException ex) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "敏感词已存在");
        }
        adminAuditService.record(operatorUid, AdminAuditService.ACTION_SENSITIVE_WORD_UPDATED, id, updated.word());
        return SensitiveWordItem.from(updated);
    }

    /**
     * 删除敏感词：不存在 21007。
     */
    @Transactional
    public void deleteSensitiveWord(long operatorUid, long id) {
        SensitiveWord existing = repository.findSensitiveWordById(id)
                .orElseThrow(() -> new BizException(UserErrorCode.CONFIG_NOT_FOUND));
        repository.deleteSensitiveWord(id);
        adminAuditService.record(operatorUid, AdminAuditService.ACTION_SENSITIVE_WORD_DELETED, id, existing.word());
    }

    /**
     * 批量新增敏感词：words 1-200 项（全空 10002）；每项去空白 1-50（空白项忽略）；
     * 请求内去重 + 跳过库中已存在（大小写不敏感）；返回 {@code {created, skipped}}。
     */
    @Transactional
    public BatchSensitiveWordsResponse batchCreateSensitiveWords(long operatorUid,
                                                                 BatchSensitiveWordsRequest request) {
        List<String> rawWords = request.words();
        if (rawWords == null || rawWords.size() < BATCH_MIN || rawWords.size() > BATCH_MAX) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "敏感词列表需为 1-200 项");
        }
        String category = normalizeCategory(request.category(), true);
        String level = normalizeLevel(request.level(), true);

        Set<String> seenLower = new LinkedHashSet<>();
        Map<String, String> uniqueWords = new LinkedHashMap<>();
        int skipped = 0;
        for (String raw : rawWords) {
            String trimmed = raw == null ? "" : raw.trim();
            if (trimmed.isEmpty()) {
                continue;
            }
            if (trimmed.length() > WORD_MAX) {
                throw new BizException(CommonErrorCode.PARAM_INVALID, "敏感词长度需为 1-50 个字符");
            }
            String lower = trimmed.toLowerCase(Locale.ROOT);
            if (!seenLower.add(lower)) {
                skipped++;
                continue;
            }
            uniqueWords.put(lower, trimmed);
        }
        if (uniqueWords.isEmpty()) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "敏感词列表不能为空");
        }
        Set<String> existingLower = repository.findAllWordLowerSet();
        int created = 0;
        for (Map.Entry<String, String> entry : uniqueWords.entrySet()) {
            if (existingLower.contains(entry.getKey())) {
                skipped++;
                continue;
            }
            int inserted = repository.insertSensitiveWordIfAbsentIgnoreCase(entry.getValue(), category, level);
            if (inserted > 0) {
                created++;
            } else {
                skipped++;
            }
        }
        adminAuditService.record(operatorUid, AdminAuditService.ACTION_SENSITIVE_WORDS_BATCH, null,
                "created=" + created + ", skipped=" + skipped);
        return new BatchSensitiveWordsResponse(created, skipped);
    }

    /**
     * 内部敏感词规则（GET /api/user/internal/risk/sensitive-words）：规则配置 + 仅启用词（id ASC）。
     */
    @Transactional(readOnly = true)
    public RiskRulesResponse internalRiskRules() {
        RiskConfigEntry sensitive = repository.findRiskConfigEntry(RiskConfigEntry.KEY_SENSITIVE_ENABLED)
                .orElse(null);
        RiskConfigEntry block = repository.findRiskConfigEntry(RiskConfigEntry.KEY_BLOCK_ON_HIGH)
                .orElse(null);
        boolean sensitiveEnabled = sensitive != null && Boolean.parseBoolean(sensitive.value());
        boolean blockOnHigh = block != null && Boolean.parseBoolean(block.value());
        List<RiskRuleWord> words = repository.findEnabledSensitiveWords().stream()
                .map(word -> new RiskRuleWord(word.word(), word.category(), word.level()))
                .toList();
        return new RiskRulesResponse(sensitiveEnabled, blockOnHigh, words);
    }

    // ------------------------------------------------------------------ helpers

    private static OffsetDateTime toOffset(Instant instant) {
        return instant == null ? null : OffsetDateTime.ofInstant(instant, ZoneId.systemDefault());
    }

    private static Instant toInstant(OffsetDateTime value) {
        return value == null ? null : value.toInstant();
    }

    private static Instant maxUpdatedAt(RiskConfigEntry first, RiskConfigEntry second) {
        Instant max = null;
        for (RiskConfigEntry entry : new RiskConfigEntry[]{first, second}) {
            if (entry != null && entry.updatedAt() != null && (max == null || entry.updatedAt().isAfter(max))) {
                max = entry.updatedAt();
            }
        }
        return max;
    }

    private static Map<String, Integer> typeOrder() {
        Map<String, Integer> order = new LinkedHashMap<>();
        int index = 0;
        for (String type : DICT_TYPES.keySet()) {
            order.put(type, index++);
        }
        return order;
    }

    private static DictItemResponse toDictItemResponse(DictItem item) {
        return DictItemResponse.from(item, DICT_TYPES.getOrDefault(item.dictType(), item.dictType()));
    }

    /**
     * 字典类型归一：null / 空白返回 null（全部）；非空必须在固定 5 类目录内，否则 10002。
     */
    private static String normalizeDictTypeOrNull(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        String trimmed = value.trim();
        if (!DICT_TYPES.containsKey(trimmed)) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "字典类型不存在");
        }
        return trimmed;
    }

    private static String requireDictLabel(String value) {
        String label = value == null ? "" : value.trim();
        if (label.isEmpty() || label.length() > DICT_LABEL_MAX) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "字典项名称长度需为 1-50 个字符");
        }
        return label;
    }

    /**
     * 布尔查询参数解析：null / 空白 → null；"true" / "false"（大小写不敏感）；其他 → 10002。
     */
    private static Boolean parseBooleanParam(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        String trimmed = value.trim();
        if ("true".equalsIgnoreCase(trimmed)) {
            return Boolean.TRUE;
        }
        if ("false".equalsIgnoreCase(trimmed)) {
            return Boolean.FALSE;
        }
        throw new BizException(CommonErrorCode.PARAM_INVALID, "enabled 参数仅支持 true / false");
    }

    private static String normalizeAnnouncementTypeFilter(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        String trimmed = value.trim();
        if (!ANNOUNCEMENT_TYPES.contains(trimmed)) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "公告类型仅支持 NOTICE 或 BANNER");
        }
        return trimmed;
    }

    /**
     * 公告类型归一：required=false 时缺省 NOTICE（新建）；required=true 时必填（编辑）。
     */
    private static String normalizeAnnouncementType(String value, boolean required) {
        if (value == null || value.isBlank()) {
            if (required) {
                throw new BizException(CommonErrorCode.PARAM_INVALID, "公告类型不能为空");
            }
            return "NOTICE";
        }
        String trimmed = value.trim();
        if (!ANNOUNCEMENT_TYPES.contains(trimmed)) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "公告类型仅支持 NOTICE 或 BANNER");
        }
        return trimmed;
    }

    private static String requireAnnouncementTitle(String value) {
        String title = value == null ? "" : value.trim();
        if (title.isEmpty() || title.length() > ANNOUNCEMENT_TITLE_MAX) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "标题长度需为 1-100 个字符");
        }
        return title;
    }

    private static String requireAnnouncementContent(String value) {
        String content = value == null ? "" : value.trim();
        if (content.isEmpty() || content.length() > ANNOUNCEMENT_CONTENT_MAX) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "内容长度需为 1-2000 个字符");
        }
        return content;
    }

    /**
     * 公告链接归一：null / 空白 → null；≤300 且须以 http://、https:// 或 / 开头，否则 10002。
     */
    private static String normalizeLinkUrl(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        if (trimmed.isEmpty()) {
            return null;
        }
        if (trimmed.length() > ANNOUNCEMENT_LINK_MAX) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "链接长度不超过 300 个字符");
        }
        if (!trimmed.startsWith("http://") && !trimmed.startsWith("https://") && !trimmed.startsWith("/")) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "链接格式不正确");
        }
        return trimmed;
    }

    private static void validateTimeRange(Instant startAt, Instant endAt) {
        if (startAt != null && endAt != null && !endAt.isAfter(startAt)) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "结束时间必须晚于开始时间");
        }
    }

    private static String normalizeWordLevelFilter(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        String trimmed = value.trim();
        if (!WORD_LEVELS.contains(trimmed)) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "风险等级仅支持 HIGH / MEDIUM / LOW");
        }
        return trimmed;
    }

    private static String requireWord(String value) {
        String word = value == null ? "" : value.trim();
        if (word.isEmpty() || word.length() > WORD_MAX) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "敏感词长度需为 1-50 个字符");
        }
        return word;
    }

    /**
     * 敏感词分类归一：缺省（null / 空白且 allowDefault）取「违禁词」；否则去空白 1-20。
     */
    private static String normalizeCategory(String value, boolean allowDefault) {
        if (value == null || value.isBlank()) {
            if (allowDefault) {
                return DEFAULT_WORD_CATEGORY;
            }
            throw new BizException(CommonErrorCode.PARAM_INVALID, "分类不能为空");
        }
        String trimmed = value.trim();
        if (trimmed.length() > WORD_CATEGORY_MAX) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "分类不超过 20 个字符");
        }
        return trimmed;
    }

    /**
     * 敏感词风险等级归一：缺省（null / 空白且 allowDefault）取 MEDIUM；否则须为 HIGH / MEDIUM / LOW。
     */
    private static String normalizeLevel(String value, boolean allowDefault) {
        if (value == null || value.isBlank()) {
            if (allowDefault) {
                return DEFAULT_WORD_LEVEL;
            }
            throw new BizException(CommonErrorCode.PARAM_INVALID, "风险等级仅支持 HIGH / MEDIUM / LOW");
        }
        String trimmed = value.trim();
        if (!WORD_LEVELS.contains(trimmed)) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "风险等级仅支持 HIGH / MEDIUM / LOW");
        }
        return trimmed;
    }
}
