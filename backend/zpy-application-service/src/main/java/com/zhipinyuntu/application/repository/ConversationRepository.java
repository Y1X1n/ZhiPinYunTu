package com.zhipinyuntu.application.repository;

import com.zhipinyuntu.application.domain.Conversation;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;

/**
 * 沟通会话数据访问（PostgreSQL schema {@code application_svc}，表 {@code conversations}；M2_CONTRACTS §1.1）。
 *
 * @author zhipinyuntu
 */
@Repository
public class ConversationRepository {

    private static final String COLUMNS =
            "id, application_id, hr_user_id, seeker_user_id, last_message_at, created_at, updated_at";

    private final JdbcClient jdbcClient;

    public ConversationRepository(JdbcClient jdbcClient) {
        this.jdbcClient = jdbcClient;
    }

    public Optional<Conversation> findById(long id) {
        return jdbcClient.sql("SELECT " + COLUMNS + " FROM application_svc.conversations WHERE id = :id")
                .param("id", id)
                .query(this::mapConversation)
                .optional();
    }

    public Optional<Conversation> findByApplicationId(long applicationId) {
        return jdbcClient.sql("SELECT " + COLUMNS
                        + " FROM application_svc.conversations WHERE application_id = :applicationId")
                .param("applicationId", applicationId)
                .query(this::mapConversation)
                .optional();
    }

    /**
     * 幂等创建会话：{@code INSERT ... ON CONFLICT (application_id) DO NOTHING RETURNING id}。
     *
     * @return 新会话 id；已存在（并发创建）返回空
     */
    public Optional<Long> insertIfAbsent(long applicationId, long hrUserId, long seekerUserId) {
        return jdbcClient.sql("""
                        INSERT INTO application_svc.conversations (application_id, hr_user_id, seeker_user_id)
                        VALUES (:applicationId, :hrUserId, :seekerUserId)
                        ON CONFLICT (application_id) DO NOTHING
                        RETURNING id
                        """)
                .param("applicationId", applicationId)
                .param("hrUserId", hrUserId)
                .param("seekerUserId", seekerUserId)
                .query(Long.class)
                .optional();
    }

    /**
     * 更新会话最后消息时间（发消息时调用）。
     */
    public int updateLastMessageAt(long id) {
        return jdbcClient.sql("""
                        UPDATE application_svc.conversations
                        SET last_message_at = now(), updated_at = now()
                        WHERE id = :id
                        """)
                .param("id", id)
                .update();
    }

    /**
     * 我的会话列表（HR 看 hr_user_id=uid / SEEKER 看 seeker_user_id=uid）：
     * 按 {@code last_message_at DESC NULLS LAST, id DESC}；联查投递固化信息、最后一条消息摘要与对方未读数。
     */
    public List<ConversationListRow> findMine(long uid, boolean asHr, int limit, long offset) {
        String ownerColumn = asHr ? "c.hr_user_id" : "c.seeker_user_id";
        return jdbcClient.sql("""
                        SELECT c.id, c.application_id, c.last_message_at, c.created_at,
                               a.job_title, a.company_name, a.resume_snapshot->'basic'->>'name' AS seeker_name,
                               (SELECT m.content FROM application_svc.messages m
                                 WHERE m.conversation_id = c.id
                                 ORDER BY m.id DESC LIMIT 1) AS last_message,
                               (SELECT count(*) FROM application_svc.messages m
                                 WHERE m.conversation_id = c.id AND m.sender_id <> :uid AND m.is_read = FALSE
                               ) AS unread_count
                        FROM application_svc.conversations c
                        JOIN application_svc.applications a ON a.id = c.application_id
                        WHERE %s = :uid
                        ORDER BY c.last_message_at DESC NULLS LAST, c.id DESC
                        LIMIT :limit OFFSET :offset
                        """.formatted(ownerColumn))
                .param("uid", uid)
                .param("limit", limit)
                .param("offset", offset)
                .query(this::mapListRow)
                .list();
    }

    public long countMine(long uid, boolean asHr) {
        String ownerColumn = asHr ? "hr_user_id" : "seeker_user_id";
        Long count = jdbcClient.sql("SELECT count(*) FROM application_svc.conversations WHERE " + ownerColumn + " = :uid")
                .param("uid", uid)
                .query(Long.class)
                .single();
        return count == null ? 0L : count;
    }

    private Conversation mapConversation(ResultSet rs, int rowNum) throws SQLException {
        return new Conversation(
                rs.getLong("id"),
                rs.getLong("application_id"),
                rs.getLong("hr_user_id"),
                rs.getLong("seeker_user_id"),
                rs.getObject("last_message_at", OffsetDateTime.class),
                rs.getObject("created_at", OffsetDateTime.class),
                rs.getObject("updated_at", OffsetDateTime.class));
    }

    private ConversationListRow mapListRow(ResultSet rs, int rowNum) throws SQLException {
        return new ConversationListRow(
                rs.getLong("id"),
                rs.getLong("application_id"),
                rs.getString("job_title"),
                rs.getString("company_name"),
                rs.getString("seeker_name"),
                rs.getString("last_message"),
                rs.getObject("last_message_at", OffsetDateTime.class),
                rs.getLong("unread_count"));
    }

    /**
     * 会话列表查询行（含投递固化信息、最后一条消息与对方未读数）。
     */
    public record ConversationListRow(
            long id,
            long applicationId,
            String jobTitle,
            String companyName,
            String seekerName,
            String lastMessage,
            OffsetDateTime lastMessageAt,
            long unreadCount) {
    }
}
