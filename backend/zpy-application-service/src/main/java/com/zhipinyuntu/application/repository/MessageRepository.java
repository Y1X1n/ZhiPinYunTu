package com.zhipinyuntu.application.repository;

import com.zhipinyuntu.application.domain.Message;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.time.OffsetDateTime;
import java.util.List;

/**
 * 沟通消息数据访问（PostgreSQL schema {@code application_svc}，表 {@code messages}；M2_CONTRACTS §1.1）。
 *
 * @author zhipinyuntu
 */
@Repository
public class MessageRepository {

    private static final String COLUMNS =
            "id, conversation_id, sender_id, sender_role, content, is_read, created_at";

    private final JdbcClient jdbcClient;

    public MessageRepository(JdbcClient jdbcClient) {
        this.jdbcClient = jdbcClient;
    }

    /**
     * 入库一条消息并返回完整记录（含数据库生成的 id / created_at）。
     */
    public Message insert(long conversationId, long senderId, String senderRole, String content) {
        return jdbcClient.sql("""
                        INSERT INTO application_svc.messages (conversation_id, sender_id, sender_role, content)
                        VALUES (:conversationId, :senderId, :senderRole, :content)
                        RETURNING id, conversation_id, sender_id, sender_role, content, is_read, created_at
                        """)
                .param("conversationId", conversationId)
                .param("senderId", senderId)
                .param("senderRole", senderRole, Types.VARCHAR)
                .param("content", content, Types.VARCHAR)
                .query(this::mapMessage)
                .single();
    }

    /**
     * 最近 limit 条消息（升序返回）：用于省略 afterId 的首屏加载。
     */
    public List<Message> findLatest(long conversationId, int limit) {
        return jdbcClient.sql("""
                        SELECT id, conversation_id, sender_id, sender_role, content, is_read, created_at
                        FROM (
                            SELECT id, conversation_id, sender_id, sender_role, content, is_read, created_at
                            FROM application_svc.messages
                            WHERE conversation_id = :conversationId
                            ORDER BY id DESC
                            LIMIT :limit
                        ) latest
                        ORDER BY latest.id ASC
                        """)
                .param("conversationId", conversationId)
                .param("limit", limit)
                .query(this::mapMessage)
                .list();
    }

    /**
     * {@code id > afterId} 的最多 limit 条消息（升序）：用于增量轮询。
     */
    public List<Message> findAfter(long conversationId, long afterId, int limit) {
        return jdbcClient.sql("SELECT " + COLUMNS + " FROM application_svc.messages "
                        + "WHERE conversation_id = :conversationId AND id > :afterId "
                        + "ORDER BY id ASC LIMIT :limit")
                .param("conversationId", conversationId)
                .param("afterId", afterId)
                .param("limit", limit)
                .query(this::mapMessage)
                .list();
    }

    /**
     * 把会话中对方（{@code sender_id != readerUid}）发来的未读消息置为已读。
     *
     * @return 更新条数
     */
    public int markRead(long conversationId, long readerUid) {
        return jdbcClient.sql("""
                        UPDATE application_svc.messages
                        SET is_read = TRUE
                        WHERE conversation_id = :conversationId AND sender_id <> :readerUid AND is_read = FALSE
                        """)
                .param("conversationId", conversationId)
                .param("readerUid", readerUid)
                .update();
    }

    private Message mapMessage(ResultSet rs, int rowNum) throws SQLException {
        return new Message(
                rs.getLong("id"),
                rs.getLong("conversation_id"),
                rs.getLong("sender_id"),
                rs.getString("sender_role"),
                rs.getString("content"),
                rs.getBoolean("is_read"),
                rs.getObject("created_at", OffsetDateTime.class));
    }
}
