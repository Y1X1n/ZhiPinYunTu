package com.zhipinyuntu.job.repository;

import com.zhipinyuntu.job.domain.Channel;
import com.zhipinyuntu.job.dto.ChannelEvent;
import com.zhipinyuntu.job.dto.ChannelStats;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * 渠道分发数据访问（PostgreSQL，schema {@code job_svc}；表 {@code dist_channels / dist_deliveries /
 * dist_callbacks}；M8_CONTRACTS §5.1 / §5.2）。
 *
 * <p>删除渠道依赖外键 {@code ON DELETE CASCADE} 级联删除分发与回传记录；事件列表由 service 合并两表后分页，
 * 本类分别按 {@code created_at DESC, id DESC} 返回两表最新 N 条。</p>
 *
 * @author zhipinyuntu
 */
@Repository
public class ChannelRepository {

    private static final String CHANNEL_COLUMNS =
            "id, name, webhook_url, secret, enabled, created_at, updated_at";

    private final JdbcClient jdbcClient;

    public ChannelRepository(JdbcClient jdbcClient) {
        this.jdbcClient = jdbcClient;
    }

    // ------------------------------------------------------------------ 渠道 CRUD

    /**
     * 新建渠道，返回含数据库时间戳的完整渠道。
     */
    public Optional<Channel> insert(String name, String webhookUrl, String secret, boolean enabled) {
        return jdbcClient.sql("""
                        INSERT INTO job_svc.dist_channels (name, webhook_url, secret, enabled)
                        VALUES (:name, :webhookUrl, :secret, :enabled)
                        RETURNING id, name, webhook_url, secret, enabled, created_at, updated_at
                        """)
                .param("name", name)
                .param("webhookUrl", webhookUrl)
                .param("secret", secret)
                .param("enabled", enabled)
                .query(this::mapChannel)
                .optional();
    }

    /**
     * 更新渠道全部可编辑字段（调用方已在 service 合并缺省字段），返回更新后的渠道。
     */
    public Optional<Channel> update(long id, String name, String webhookUrl, String secret, boolean enabled) {
        return jdbcClient.sql("""
                        UPDATE job_svc.dist_channels
                        SET name = :name, webhook_url = :webhookUrl, secret = :secret,
                            enabled = :enabled, updated_at = now()
                        WHERE id = :id
                        RETURNING id, name, webhook_url, secret, enabled, created_at, updated_at
                        """)
                .param("id", id)
                .param("name", name)
                .param("webhookUrl", webhookUrl)
                .param("secret", secret)
                .param("enabled", enabled)
                .query(this::mapChannel)
                .optional();
    }

    /**
     * 删除渠道（分发 / 回传记录由外键级联删除），返回受影响行数（0 表示不存在）。
     */
    public int delete(long id) {
        return jdbcClient.sql("DELETE FROM job_svc.dist_channels WHERE id = :id")
                .param("id", id)
                .update();
    }

    public Optional<Channel> findById(long id) {
        return jdbcClient.sql("SELECT " + CHANNEL_COLUMNS + " FROM job_svc.dist_channels WHERE id = :id")
                .param("id", id)
                .query(this::mapChannel)
                .optional();
    }

    /**
     * 全部渠道（按 id 升序，管理端列表用）。
     */
    public List<Channel> listAll() {
        return jdbcClient.sql("SELECT " + CHANNEL_COLUMNS + " FROM job_svc.dist_channels ORDER BY id")
                .query(this::mapChannel)
                .list();
    }

    /**
     * 启用中的渠道（分发用，按 id 升序）。
     */
    public List<Channel> listEnabled() {
        return jdbcClient.sql("SELECT " + CHANNEL_COLUMNS
                        + " FROM job_svc.dist_channels WHERE enabled = TRUE ORDER BY id")
                .query(this::mapChannel)
                .list();
    }

    // ------------------------------------------------------------------ 统计

    /**
     * 各渠道统计（deliveries / success / failed / callbacks）；无记录的渠道不在 map 中。
     */
    public Map<Long, ChannelStats> statsByChannel() {
        Map<Long, ChannelStats> result = new HashMap<>();
        jdbcClient.sql("""
                        SELECT channel_id,
                               COUNT(*) AS deliveries,
                               COUNT(*) FILTER (WHERE status = 'SUCCESS') AS success,
                               COUNT(*) FILTER (WHERE status = 'FAILED') AS failed
                        FROM job_svc.dist_deliveries
                        GROUP BY channel_id
                        """)
                .query((rs, rowNum) -> new DeliveryAgg(
                        rs.getLong("channel_id"),
                        rs.getLong("deliveries"),
                        rs.getLong("success"),
                        rs.getLong("failed")))
                .list()
                .forEach(agg -> result.put(agg.channelId(),
                        new ChannelStats(agg.deliveries(), agg.success(), agg.failed(), 0L)));
        jdbcClient.sql("""
                        SELECT channel_id, COUNT(*) AS callbacks
                        FROM job_svc.dist_callbacks
                        GROUP BY channel_id
                        """)
                .query((rs, rowNum) -> new CallbackAgg(rs.getLong("channel_id"), rs.getLong("callbacks")))
                .list()
                .forEach(agg -> {
                    ChannelStats old = result.getOrDefault(agg.channelId(), ChannelStats.empty());
                    result.put(agg.channelId(), new ChannelStats(
                            old.deliveries(), old.success(), old.failed(), agg.callbacks()));
                });
        return result;
    }

    // ------------------------------------------------------------------ 分发记录

    /**
     * 写入一条分发记录（每次推送必写，PING 的 job_id=0）。
     */
    public int insertDelivery(long channelId, long jobId, String event, String status,
                              Integer httpStatus, String error) {
        return jdbcClient.sql("""
                        INSERT INTO job_svc.dist_deliveries (channel_id, job_id, event, status, http_status, error)
                        VALUES (:channelId, :jobId, :event, :status, :httpStatus, :error)
                        """)
                .param("channelId", channelId)
                .param("jobId", jobId)
                .param("event", event)
                .param("status", status)
                .param("httpStatus", httpStatus, Types.INTEGER)
                .param("error", error, Types.VARCHAR)
                .update();
    }

    /**
     * 分发记录（按 created_at DESC, id DESC 取最新 limit 条）。
     */
    public List<ChannelEvent> listDeliveryEvents(long channelId, int limit) {
        return jdbcClient.sql("""
                        SELECT id, job_id, event, status, http_status, error, created_at
                        FROM job_svc.dist_deliveries
                        WHERE channel_id = :channelId
                        ORDER BY created_at DESC, id DESC
                        LIMIT :limit
                        """)
                .param("channelId", channelId)
                .param("limit", limit)
                .query((rs, rowNum) -> new ChannelEvent(
                        ChannelEvent.KIND_DELIVERY,
                        rs.getLong("id"),
                        rs.getString("event"),
                        rs.getLong("job_id"),
                        rs.getString("status"),
                        rs.getObject("http_status", Integer.class),
                        textOrNull(rs.getString("error")),
                        toLocal(rs.getObject("created_at", OffsetDateTime.class))))
                .list();
    }

    public long countDeliveries(long channelId) {
        Long count = jdbcClient.sql("SELECT COUNT(*) FROM job_svc.dist_deliveries WHERE channel_id = :channelId")
                .param("channelId", channelId)
                .query(Long.class)
                .single();
        return count == null ? 0L : count;
    }

    // ------------------------------------------------------------------ 回传记录

    /**
     * 写入一条回传记录（POST /api/job/channels/{channelId}/callback）。
     */
    public int insertCallback(long channelId, long jobId, String event, int count, String externalRef) {
        return jdbcClient.sql("""
                        INSERT INTO job_svc.dist_callbacks (channel_id, job_id, event, count, external_ref)
                        VALUES (:channelId, :jobId, :event, :count, :externalRef)
                        """)
                .param("channelId", channelId)
                .param("jobId", jobId)
                .param("event", event)
                .param("count", count)
                .param("externalRef", externalRef, Types.VARCHAR)
                .update();
    }

    /**
     * 回传记录（按 created_at DESC, id DESC 取最新 limit 条）。
     */
    public List<ChannelEvent> listCallbackEvents(long channelId, int limit) {
        return jdbcClient.sql("""
                        SELECT id, job_id, event, external_ref, created_at
                        FROM job_svc.dist_callbacks
                        WHERE channel_id = :channelId
                        ORDER BY created_at DESC, id DESC
                        LIMIT :limit
                        """)
                .param("channelId", channelId)
                .param("limit", limit)
                .query((rs, rowNum) -> new ChannelEvent(
                        ChannelEvent.KIND_CALLBACK,
                        rs.getLong("id"),
                        rs.getString("event"),
                        rs.getLong("job_id"),
                        null,
                        null,
                        textOrNull(rs.getString("external_ref")),
                        toLocal(rs.getObject("created_at", OffsetDateTime.class))))
                .list();
    }

    public long countCallbacks(long channelId) {
        Long count = jdbcClient.sql("SELECT COUNT(*) FROM job_svc.dist_callbacks WHERE channel_id = :channelId")
                .param("channelId", channelId)
                .query(Long.class)
                .single();
        return count == null ? 0L : count;
    }

    // ------------------------------------------------------------------ 行映射

    private Channel mapChannel(ResultSet rs, int rowNum) throws SQLException {
        return new Channel(
                rs.getLong("id"),
                rs.getString("name"),
                rs.getString("webhook_url"),
                rs.getString("secret"),
                rs.getBoolean("enabled"),
                toLocal(rs.getObject("created_at", OffsetDateTime.class)),
                toLocal(rs.getObject("updated_at", OffsetDateTime.class)));
    }

    private static String textOrNull(String value) {
        return value == null || value.isEmpty() ? null : value;
    }

    /**
     * TIMESTAMPTZ 读取结果（UTC）统一转换为服务器所在时区偏移时间（如 +08:00）。
     */
    private static OffsetDateTime toLocal(OffsetDateTime value) {
        return value == null ? null : value.atZoneSameInstant(ZoneId.systemDefault()).toOffsetDateTime();
    }

    private record DeliveryAgg(long channelId, long deliveries, long success, long failed) {
    }

    private record CallbackAgg(long channelId, long callbacks) {
    }
}
