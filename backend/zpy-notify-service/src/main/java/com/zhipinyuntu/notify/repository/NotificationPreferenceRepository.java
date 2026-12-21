package com.zhipinyuntu.notify.repository;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

/**
 * 通知偏好数据访问（PostgreSQL，schema {@code notify_svc}，表 {@code notification_preferences}；M8_CONTRACTS §3.1）。
 *
 * @author zhipinyuntu
 */
@Repository
public class NotificationPreferenceRepository {

    private final JdbcClient jdbcClient;

    public NotificationPreferenceRepository(JdbcClient jdbcClient) {
        this.jdbcClient = jdbcClient;
    }

    /**
     * 查询某用户全部已保存偏好：{@code category -> enabled}（无记录返回空 Map）。
     */
    public Map<String, Boolean> findByUser(long userId) {
        Map<String, Boolean> result = new LinkedHashMap<>();
        jdbcClient.sql("SELECT category, enabled FROM notify_svc.notification_preferences WHERE user_id = :userId")
                .param("userId", userId)
                .query((rs, rowNum) -> Map.entry(rs.getString("category"), rs.getBoolean("enabled")))
                .list()
                .forEach(entry -> result.put(entry.getKey(), entry.getValue()));
        return result;
    }

    /**
     * 查询某用户某分类的偏好；无记录返回 {@link Optional#empty()}（调用方默认启用）。
     */
    public Optional<Boolean> findEnabled(long userId, String category) {
        return jdbcClient.sql("SELECT enabled FROM notify_svc.notification_preferences"
                        + " WHERE user_id = :userId AND category = :category")
                .param("userId", userId)
                .param("category", category)
                .query(Boolean.class)
                .optional();
    }

    /**
     * 写入或更新偏好（主键 {@code (user_id, category)} 冲突时覆盖 enabled 并刷新 updated_at）。
     */
    public int upsert(long userId, String category, boolean enabled) {
        return jdbcClient.sql("""
                        INSERT INTO notify_svc.notification_preferences (user_id, category, enabled, updated_at)
                        VALUES (:userId, :category, :enabled, now())
                        ON CONFLICT (user_id, category)
                        DO UPDATE SET enabled = EXCLUDED.enabled, updated_at = now()
                        """)
                .param("userId", userId)
                .param("category", category)
                .param("enabled", enabled)
                .update();
    }
}
