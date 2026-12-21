package com.zhipinyuntu.notify.service;

import com.zhipinyuntu.common.error.BizException;
import com.zhipinyuntu.common.error.CommonErrorCode;
import com.zhipinyuntu.notify.domain.NotificationCategory;
import com.zhipinyuntu.notify.dto.PreferenceItemResponse;
import com.zhipinyuntu.notify.dto.PreferencesUpdateRequest;
import com.zhipinyuntu.notify.repository.NotificationPreferenceRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 通知偏好业务（NTF-06，M8_CONTRACTS §3.2）。
 *
 * <p>5 类固定顺序（枚举声明顺序）；无记录默认启用；PUT 校验后逐项 upsert 并返回与 GET 相同结构。</p>
 *
 * @author zhipinyuntu
 */
@Service
public class NotificationPreferenceService {

    /** 单次更新最多条目数（= 分类总数）。 */
    public static final int MAX_ITEMS = 5;

    private final NotificationPreferenceRepository preferenceRepository;

    public NotificationPreferenceService(NotificationPreferenceRepository preferenceRepository) {
        this.preferenceRepository = preferenceRepository;
    }

    /**
     * 查询当前用户 5 类通知偏好（固定顺序，无记录默认 enabled=true）。
     */
    @Transactional(readOnly = true)
    public List<PreferenceItemResponse> list(long userId) {
        Map<String, Boolean> stored = preferenceRepository.findByUser(userId);
        List<PreferenceItemResponse> result = new ArrayList<>(NotificationCategory.values().length);
        for (NotificationCategory category : NotificationCategory.values()) {
            boolean enabled = stored.getOrDefault(category.name(), Boolean.TRUE);
            result.add(new PreferenceItemResponse(
                    category.name(), category.displayName(), category.description(), enabled));
        }
        return result;
    }

    /**
     * 校验并 upsert 偏好（1–5 项；category 非法 / enabled 缺失 → 10002），返回同 GET 结构。
     */
    @Transactional
    public List<PreferenceItemResponse> update(long userId, PreferencesUpdateRequest request) {
        List<ValidatedItem> items = validate(request);
        for (ValidatedItem item : items) {
            preferenceRepository.upsert(userId, item.category().name(), item.enabled());
        }
        return list(userId);
    }

    /**
     * 指定分类是否启用（消费端用）：无记录默认 true。
     */
    @Transactional(readOnly = true)
    public boolean isEnabled(long userId, NotificationCategory category) {
        if (category == null) {
            return true;
        }
        return preferenceRepository.findEnabled(userId, category.name()).orElse(Boolean.TRUE);
    }

    private static List<ValidatedItem> validate(PreferencesUpdateRequest request) {
        if (request == null || request.items() == null || request.items().isEmpty()
                || request.items().size() > MAX_ITEMS) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "items 须为 1-5 项");
        }
        List<ValidatedItem> validated = new ArrayList<>(request.items().size());
        for (PreferencesUpdateRequest.Item item : request.items()) {
            if (item == null) {
                throw new BizException(CommonErrorCode.PARAM_INVALID, "items 项不能为空");
            }
            NotificationCategory category = NotificationCategory.from(item.category())
                    .orElseThrow(() -> new BizException(CommonErrorCode.PARAM_INVALID,
                            "非法的通知分类: " + item.category()));
            if (item.enabled() == null) {
                throw new BizException(CommonErrorCode.PARAM_INVALID, "enabled 必填布尔值");
            }
            validated.add(new ValidatedItem(category, item.enabled()));
        }
        return validated;
    }

    private record ValidatedItem(NotificationCategory category, boolean enabled) {
    }
}
