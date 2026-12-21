package com.zhipinyuntu.notify.controller;

import com.zhipinyuntu.common.auth.UserContext;
import com.zhipinyuntu.common.result.Result;
import com.zhipinyuntu.notify.dto.PreferenceItemResponse;
import com.zhipinyuntu.notify.dto.PreferencesUpdateRequest;
import com.zhipinyuntu.notify.service.NotificationPreferenceService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 通知偏好接口（NTF-06，M8_CONTRACTS §3.2 `/api/notify/preferences`），登录任意角色可用。
 *
 * @author zhipinyuntu
 */
@RestController
@RequestMapping("/api/notify/preferences")
public class NotificationPreferenceController {

    private final NotificationPreferenceService preferenceService;

    public NotificationPreferenceController(NotificationPreferenceService preferenceService) {
        this.preferenceService = preferenceService;
    }

    /**
     * 查询当前用户通知偏好：{@code [{category, name, description, enabled}]}（5 类固定顺序，无记录默认 true）。
     */
    @GetMapping
    public Result<List<PreferenceItemResponse>> list() {
        return Result.ok(preferenceService.list(UserContext.requireUid()));
    }

    /**
     * 更新通知偏好（body {@code {items:[{category, enabled}]}}，1–5 项），返回同 GET 结构。
     */
    @PutMapping
    public Result<List<PreferenceItemResponse>> update(
            @RequestBody(required = false) PreferencesUpdateRequest request) {
        return Result.ok(preferenceService.update(UserContext.requireUid(), request));
    }
}
