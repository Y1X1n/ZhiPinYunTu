package com.zhipinyuntu.user.controller;

import com.zhipinyuntu.common.auth.PublicApi;
import com.zhipinyuntu.common.result.Result;
import com.zhipinyuntu.user.dto.AnnouncementActiveItem;
import com.zhipinyuntu.user.service.SystemConfigService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

/**
 * 公共配置读接口（M7_CONTRACTS §2.2 / §2.3）：{@code @PublicApi} 免登录。
 *
 * <ul>
 *   <li>{@code GET /api/user/dicts}：仅启用字典项，按固定 5 类分组；</li>
 *   <li>{@code GET /api/user/announcements/active}：当前生效公告。</li>
 * </ul>
 *
 * @author zhipinyuntu
 */
@RestController
@RequestMapping("/api/user")
public class PublicConfigController {

    private final SystemConfigService systemConfigService;

    public PublicConfigController(SystemConfigService systemConfigService) {
        this.systemConfigService = systemConfigService;
    }

    /**
     * 公开数据字典：{@code {"job_category":[...], "industry":[...], "city":[...], "education":[...], "experience":[...]}}。
     */
    @PublicApi
    @GetMapping("/dicts")
    public Result<Map<String, List<String>>> dicts() {
        return Result.ok(systemConfigService.publicDicts());
    }

    /**
     * 生效公告：{@code [{id, title, content, type, linkUrl, startAt, endAt}]}，按 sortOrder 升序。
     */
    @PublicApi
    @GetMapping("/announcements/active")
    public Result<List<AnnouncementActiveItem>> activeAnnouncements() {
        return Result.ok(systemConfigService.activeAnnouncements());
    }
}
