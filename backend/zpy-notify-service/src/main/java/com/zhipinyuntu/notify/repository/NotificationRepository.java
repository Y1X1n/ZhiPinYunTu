package com.zhipinyuntu.notify.repository;

import com.zhipinyuntu.notify.domain.Notification;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.sql.Types;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Optional;

/**
 * 通知数据访问（PostgreSQL，schema {@code notify_svc}，表 {@code notifications}）。
 *
 * @author zhipinyuntu
 */
@Repository
public class NotificationRepository {

    private static final String COLUMNS =
            "id, user_id, type, title, content, channel, is_read, created_at, event_id";

    private static final RowMapper<Notification> ROW_MAPPER = (rs, rowNum) -> {
        OffsetDateTime createdAt = rs.getObject("created_at", OffsetDateTime.class);
        return new Notification(
                rs.getLong("id"),
                rs.getLong("user_id"),
                rs.getString("type"),
                rs.getString("title"),
                rs.getString("content"),
                rs.getString("channel"),
                rs.getBoolean("is_read"),
                createdAt == null ? null : createdAt.atZoneSameInstant(ZoneId.systemDefault()).toOffsetDateTime(),
                rs.getString("event_id"));
    };

    private final JdbcClient jdbcClient;

    public NotificationRepository(JdbcClient jdbcClient) {
        this.jdbcClient = jdbcClient;
    }

    /**
     * 按 eventId 幂等插入站内信：eventId 已存在时忽略（部分唯一索引 uniq_notifications_event_id 兜底）。
     *
     * @return true=实际插入；false=重复 eventId 被忽略
     */
    public boolean insertIfAbsent(String eventId, long userId, String type, String title, String content,
                                  String channel) {
        int rows = jdbcClient.sql("""
                        INSERT INTO notify_svc.notifications (user_id, type, title, content, channel, is_read, event_id)
                        VALUES (:userId, :type, :title, :content, :channel, FALSE, :eventId)
                        ON CONFLICT (event_id) WHERE event_id IS NOT NULL DO NOTHING
                        """)
                .param("userId", userId)
                .param("type", type)
                .param("title", title)
                .param("content", content, Types.VARCHAR)
                .param("channel", channel)
                .param("eventId", eventId)
                .update();
        return rows > 0;
    }

    public long countByUser(long userId, boolean unreadOnly) {
        String sql = "SELECT COUNT(*) FROM notify_svc.notifications WHERE user_id = :userId"
                + (unreadOnly ? " AND is_read = FALSE" : "");
        Long count = jdbcClient.sql(sql)
                .param("userId", userId)
                .query(Long.class)
                .single();
        return count == null ? 0L : count;
    }

    public long countUnread(long userId) {
        Long count = jdbcClient.sql(
                        "SELECT COUNT(*) FROM notify_svc.notifications WHERE user_id = :userId AND is_read = FALSE")
                .param("userId", userId)
                .query(Long.class)
                .single();
        return count == null ? 0L : count;
    }

    public List<Notification> listByUser(long userId, boolean unreadOnly, int limit, long offset) {
        String sql = "SELECT " + COLUMNS + " FROM notify_svc.notifications WHERE user_id = :userId"
                + (unreadOnly ? " AND is_read = FALSE" : "")
                + " ORDER BY created_at DESC, id DESC LIMIT :limit OFFSET :offset";
        return jdbcClient.sql(sql)
                .param("userId", userId)
                .param("limit", limit)
                .param("offset", offset)
                .query(ROW_MAPPER)
                .list();
    }

    public Optional<Notification> findById(long id) {
        return jdbcClient.sql("SELECT " + COLUMNS + " FROM notify_svc.notifications WHERE id = :id")
                .param("id", id)
                .query(ROW_MAPPER)
                .optional();
    }

    public int markRead(long id, long userId) {
        return jdbcClient.sql(
                        "UPDATE notify_svc.notifications SET is_read = TRUE WHERE id = :id AND user_id = :userId")
                .param("id", id)
                .param("userId", userId)
                .update();
    }

    public int markAllRead(long userId) {
        return jdbcClient.sql(
                        "UPDATE notify_svc.notifications SET is_read = TRUE WHERE user_id = :userId AND is_read = FALSE")
                .param("userId", userId)
                .update();
    }
}
