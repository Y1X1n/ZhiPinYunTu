package com.zhipinyuntu.user.controller;

import com.zhipinyuntu.common.result.PageResult;
import com.zhipinyuntu.common.result.Result;
import com.zhipinyuntu.user.dto.AnnouncementItem;
import com.zhipinyuntu.user.dto.AnnouncementRequest;
import com.zhipinyuntu.user.dto.BatchSensitiveWordsRequest;
import com.zhipinyuntu.user.dto.BatchSensitiveWordsResponse;
import com.zhipinyuntu.user.dto.CreateDictItemRequest;
import com.zhipinyuntu.user.dto.CreateSensitiveWordRequest;
import com.zhipinyuntu.user.dto.DictItemResponse;
import com.zhipinyuntu.user.dto.DictListResponse;
import com.zhipinyuntu.user.dto.RiskConfigResponse;
import com.zhipinyuntu.user.dto.SensitiveWordItem;
import com.zhipinyuntu.user.dto.UpdateDictItemRequest;
import com.zhipinyuntu.user.dto.UpdateRiskConfigRequest;
import com.zhipinyuntu.user.dto.UpdateSensitiveWordRequest;
import com.zhipinyuntu.user.service.SystemConfigService;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 管理端系统配置接口（ADM-SYS-01 数据字典 / ADM-SYS-02 公告管理 / ADM-SYS-04 风控规则，
 * M7_CONTRACTS §2.2~§2.4 基础路径 {@code /api/user/admin/system}）。
 *
 * <p>全部要求 {@code system:manage} 权限点（不符合 20003）。</p>
 *
 * @author zhipinyuntu
 */
@RestController
@RequestMapping("/api/user/admin/system")
public class SystemConfigController {

    private static final String PERM_SYSTEM_MANAGE = "system:manage";

    private final SystemConfigService systemConfigService;

    public SystemConfigController(SystemConfigService systemConfigService) {
        this.systemConfigService = systemConfigService;
    }

    // ------------------------------------------------------------------ 数据字典

    /**
     * 字典列表：{@code ?type=}（空=全部，非法 10002）。
     */
    @GetMapping("/dicts")
    public Result<DictListResponse> listDicts(@RequestParam(value = "type", required = false) String type) {
        Roles.requireAdmin(PERM_SYSTEM_MANAGE);
        return Result.ok(systemConfigService.listDicts(type));
    }

    /**
     * 新增字典项：body {@code {type, label, sortOrder?}}。
     */
    @PostMapping("/dicts")
    public Result<DictItemResponse> createDictItem(@RequestBody CreateDictItemRequest request) {
        long adminUid = Roles.requireAdmin(PERM_SYSTEM_MANAGE);
        return Result.ok(systemConfigService.createDictItem(adminUid, request));
    }

    /**
     * 修改字典项（部分更新）：body {@code {label?, sortOrder?, enabled?}}。
     */
    @PutMapping("/dicts/{id}")
    public Result<DictItemResponse> updateDictItem(@PathVariable("id") long id,
                                                   @RequestBody UpdateDictItemRequest request) {
        long adminUid = Roles.requireAdmin(PERM_SYSTEM_MANAGE);
        return Result.ok(systemConfigService.updateDictItem(adminUid, id, request));
    }

    /**
     * 删除字典项：不存在 21007。
     */
    @DeleteMapping("/dicts/{id}")
    public Result<Void> deleteDictItem(@PathVariable("id") long id) {
        long adminUid = Roles.requireAdmin(PERM_SYSTEM_MANAGE);
        systemConfigService.deleteDictItem(adminUid, id);
        return Result.ok();
    }

    // ------------------------------------------------------------------ 公告

    /**
     * 公告分页列表：{@code ?type=&enabled=&keyword=&page=&pageSize=}。
     */
    @GetMapping("/announcements")
    public Result<PageResult<AnnouncementItem>> listAnnouncements(
            @RequestParam(value = "type", required = false) String type,
            @RequestParam(value = "enabled", required = false) String enabled,
            @RequestParam(value = "keyword", required = false) String keyword,
            @RequestParam(value = "page", required = false, defaultValue = "1") int page,
            @RequestParam(value = "pageSize", required = false, defaultValue = "10") int pageSize) {
        Roles.requireAdmin(PERM_SYSTEM_MANAGE);
        return Result.ok(systemConfigService.listAnnouncements(type, enabled, keyword, page, pageSize));
    }

    /**
     * 新建公告：body {@code {title, content, type?, linkUrl?, enabled?, sortOrder?, startAt?, endAt?}}。
     */
    @PostMapping("/announcements")
    public Result<AnnouncementItem> createAnnouncement(@RequestBody AnnouncementRequest request) {
        long adminUid = Roles.requireAdmin(PERM_SYSTEM_MANAGE);
        return Result.ok(systemConfigService.createAnnouncement(adminUid, request));
    }

    /**
     * 编辑公告（全量替换）：不存在 21007；校验同新建。
     */
    @PutMapping("/announcements/{id}")
    public Result<AnnouncementItem> updateAnnouncement(@PathVariable("id") long id,
                                                       @RequestBody AnnouncementRequest request) {
        long adminUid = Roles.requireAdmin(PERM_SYSTEM_MANAGE);
        return Result.ok(systemConfigService.updateAnnouncement(adminUid, id, request));
    }

    /**
     * 删除公告：不存在 21007。
     */
    @DeleteMapping("/announcements/{id}")
    public Result<Void> deleteAnnouncement(@PathVariable("id") long id) {
        long adminUid = Roles.requireAdmin(PERM_SYSTEM_MANAGE);
        systemConfigService.deleteAnnouncement(adminUid, id);
        return Result.ok();
    }

    // ------------------------------------------------------------------ 风控规则

    /**
     * 读取风控规则配置：{@code {sensitiveEnabled, blockOnHigh, updatedAt}}。
     */
    @GetMapping("/risk-config")
    public Result<RiskConfigResponse> getRiskConfig() {
        Roles.requireAdmin(PERM_SYSTEM_MANAGE);
        return Result.ok(systemConfigService.getRiskConfig());
    }

    /**
     * 更新风控规则配置：body {@code {sensitiveEnabled, blockOnHigh}}（均必填）。
     */
    @PutMapping("/risk-config")
    public Result<RiskConfigResponse> updateRiskConfig(@RequestBody UpdateRiskConfigRequest request) {
        long adminUid = Roles.requireAdmin(PERM_SYSTEM_MANAGE);
        return Result.ok(systemConfigService.updateRiskConfig(adminUid, request));
    }

    /**
     * 敏感词分页列表：{@code ?keyword=&level=&enabled=&page=&pageSize=}。
     */
    @GetMapping("/sensitive-words")
    public Result<PageResult<SensitiveWordItem>> listSensitiveWords(
            @RequestParam(value = "keyword", required = false) String keyword,
            @RequestParam(value = "level", required = false) String level,
            @RequestParam(value = "enabled", required = false) String enabled,
            @RequestParam(value = "page", required = false, defaultValue = "1") int page,
            @RequestParam(value = "pageSize", required = false, defaultValue = "10") int pageSize) {
        Roles.requireAdmin(PERM_SYSTEM_MANAGE);
        return Result.ok(systemConfigService.listSensitiveWords(keyword, level, enabled, page, pageSize));
    }

    /**
     * 新增敏感词：body {@code {word, category?, level?}}。
     */
    @PostMapping("/sensitive-words")
    public Result<SensitiveWordItem> createSensitiveWord(@RequestBody CreateSensitiveWordRequest request) {
        long adminUid = Roles.requireAdmin(PERM_SYSTEM_MANAGE);
        return Result.ok(systemConfigService.createSensitiveWord(adminUid, request));
    }

    /**
     * 批量新增敏感词：body {@code {words: string[], category?, level?}}；返回 {@code {created, skipped}}。
     */
    @PostMapping("/sensitive-words/batch")
    public Result<BatchSensitiveWordsResponse> batchCreateSensitiveWords(
            @RequestBody BatchSensitiveWordsRequest request) {
        long adminUid = Roles.requireAdmin(PERM_SYSTEM_MANAGE);
        return Result.ok(systemConfigService.batchCreateSensitiveWords(adminUid, request));
    }

    /**
     * 修改敏感词（部分更新）：body {@code {word?, category?, level?, enabled?}}。
     */
    @PutMapping("/sensitive-words/{id}")
    public Result<SensitiveWordItem> updateSensitiveWord(@PathVariable("id") long id,
                                                         @RequestBody UpdateSensitiveWordRequest request) {
        long adminUid = Roles.requireAdmin(PERM_SYSTEM_MANAGE);
        return Result.ok(systemConfigService.updateSensitiveWord(adminUid, id, request));
    }

    /**
     * 删除敏感词：不存在 21007。
     */
    @DeleteMapping("/sensitive-words/{id}")
    public Result<Void> deleteSensitiveWord(@PathVariable("id") long id) {
        long adminUid = Roles.requireAdmin(PERM_SYSTEM_MANAGE);
        systemConfigService.deleteSensitiveWord(adminUid, id);
        return Result.ok();
    }
}
