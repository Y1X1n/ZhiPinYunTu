package com.zhipinyuntu.user.repository;

import com.zhipinyuntu.user.domain.Announcement;
import com.zhipinyuntu.user.domain.DictItem;
import com.zhipinyuntu.user.domain.RiskConfigEntry;
import com.zhipinyuntu.user.domain.SensitiveWord;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * 系统配置数据访问（PostgreSQL，schema {@code user_svc}；M7 ADM-SYS-01 / 02 / 04）：
 * 数据字典 {@code sys_dict_items}、公告 {@code sys_announcements}、敏感词 {@code sys_sensitive_words}、
 * 风控规则 {@code sys_risk_config}。
 *
 * @author zhipinyuntu
 */
@Repository
public class SystemConfigRepository {

    // ------------------------------------------------------------------ 数据字典

    private static final String DICT_COLUMNS =
            "id, dict_type, label, sort_order, enabled, created_at, updated_at";

    private static final RowMapper<DictItem> DICT_ROW_MAPPER = (rs, rowNum) -> new DictItem(
            rs.getLong("id"),
            rs.getString("dict_type"),
            rs.getString("label"),
            rs.getInt("sort_order"),
            rs.getBoolean("enabled"),
            instant(rs, "created_at"),
            instant(rs, "updated_at"));

    // ------------------------------------------------------------------ 公告

    private static final String ANNOUNCEMENT_COLUMNS =
            "id, title, content, type, link_url, enabled, sort_order, start_at, end_at, created_by,"
                    + " created_at, updated_at";

    private static final RowMapper<Announcement> ANNOUNCEMENT_ROW_MAPPER = (rs, rowNum) -> new Announcement(
            rs.getLong("id"),
            rs.getString("title"),
            rs.getString("content"),
            rs.getString("type"),
            rs.getString("link_url"),
            rs.getBoolean("enabled"),
            rs.getInt("sort_order"),
            instant(rs, "start_at"),
            instant(rs, "end_at"),
            rs.getObject("created_by", Long.class),
            instant(rs, "created_at"),
            instant(rs, "updated_at"));

    // ------------------------------------------------------------------ 敏感词

    private static final String WORD_COLUMNS =
            "id, word, category, level, enabled, created_at, updated_at";

    private static final RowMapper<SensitiveWord> WORD_ROW_MAPPER = (rs, rowNum) -> new SensitiveWord(
            rs.getLong("id"),
            rs.getString("word"),
            rs.getString("category"),
            rs.getString("level"),
            rs.getBoolean("enabled"),
            instant(rs, "created_at"),
            instant(rs, "updated_at"));

    private final JdbcClient jdbcClient;

    public SystemConfigRepository(JdbcClient jdbcClient) {
        this.jdbcClient = jdbcClient;
    }

    // ------------------------------------------------------------------ 数据字典

    /**
     * 字典项查询：type 为 null 返回全部；否则按类型过滤。排序 {@code sort_order ASC, id ASC}。
     */
    public List<DictItem> findDictItems(String dictType) {
        if (dictType == null) {
            return jdbcClient.sql("SELECT " + DICT_COLUMNS + " FROM user_svc.sys_dict_items"
                            + " ORDER BY sort_order ASC, id ASC")
                    .query(DICT_ROW_MAPPER)
                    .list();
        }
        return jdbcClient.sql("SELECT " + DICT_COLUMNS + " FROM user_svc.sys_dict_items"
                        + " WHERE dict_type = :dictType ORDER BY sort_order ASC, id ASC")
                .param("dictType", dictType)
                .query(DICT_ROW_MAPPER)
                .list();
    }

    public Optional<DictItem> findDictItemById(long id) {
        return jdbcClient.sql("SELECT " + DICT_COLUMNS + " FROM user_svc.sys_dict_items WHERE id = :id")
                .param("id", id)
                .query(DICT_ROW_MAPPER)
                .optional();
    }

    public Optional<DictItem> findDictItemByTypeAndLabel(String dictType, String label) {
        return jdbcClient.sql("SELECT " + DICT_COLUMNS + " FROM user_svc.sys_dict_items"
                        + " WHERE dict_type = :dictType AND label = :label")
                .param("dictType", dictType)
                .param("label", label)
                .query(DICT_ROW_MAPPER)
                .optional();
    }

    /**
     * 指定字典类型当前最大 sort_order；无数据时返回 0（供缺省 sortOrder = max + 1）。
     */
    public int maxDictSortOrder(String dictType) {
        Integer max = jdbcClient.sql("SELECT COALESCE(MAX(sort_order), 0) FROM user_svc.sys_dict_items"
                        + " WHERE dict_type = :dictType")
                .param("dictType", dictType)
                .query(Integer.class)
                .single();
        return max == null ? 0 : max;
    }

    public DictItem insertDictItem(String dictType, String label, int sortOrder) {
        return jdbcClient.sql("""
                        INSERT INTO user_svc.sys_dict_items (dict_type, label, sort_order, enabled)
                        VALUES (:dictType, :label, :sortOrder, TRUE)
                        RETURNING id, dict_type, label, sort_order, enabled, created_at, updated_at
                        """)
                .param("dictType", dictType)
                .param("label", label)
                .param("sortOrder", sortOrder)
                .query(DICT_ROW_MAPPER)
                .single();
    }

    public Optional<DictItem> updateDictItem(long id, String label, int sortOrder, boolean enabled) {
        return jdbcClient.sql("""
                        UPDATE user_svc.sys_dict_items
                        SET label = :label, sort_order = :sortOrder, enabled = :enabled, updated_at = now()
                        WHERE id = :id
                        RETURNING id, dict_type, label, sort_order, enabled, created_at, updated_at
                        """)
                .param("id", id)
                .param("label", label)
                .param("sortOrder", sortOrder)
                .param("enabled", enabled)
                .query(DICT_ROW_MAPPER)
                .optional();
    }

    public int deleteDictItem(long id) {
        return jdbcClient.sql("DELETE FROM user_svc.sys_dict_items WHERE id = :id")
                .param("id", id)
                .update();
    }

    // ------------------------------------------------------------------ 公告

    public long countAnnouncements(String type, Boolean enabled, String keywordPattern) {
        JdbcClient.StatementSpec spec = jdbcClient.sql(
                "SELECT COUNT(*) FROM user_svc.sys_announcements" + announcementWhere(type, enabled, keywordPattern));
        spec = bindAnnouncementFilter(spec, type, enabled, keywordPattern);
        Long count = spec.query(Long.class).single();
        return count == null ? 0L : count;
    }

    /**
     * 公告分页查询（created_at DESC，同时间按 id DESC）。
     */
    public List<Announcement> findAnnouncements(String type, Boolean enabled, String keywordPattern,
                                               int limit, long offset) {
        JdbcClient.StatementSpec spec = jdbcClient.sql("SELECT " + ANNOUNCEMENT_COLUMNS
                        + " FROM user_svc.sys_announcements" + announcementWhere(type, enabled, keywordPattern)
                        + " ORDER BY created_at DESC, id DESC LIMIT :limit OFFSET :offset")
                .param("limit", limit)
                .param("offset", offset);
        spec = bindAnnouncementFilter(spec, type, enabled, keywordPattern);
        return spec.query(ANNOUNCEMENT_ROW_MAPPER).list();
    }

    public Optional<Announcement> findAnnouncementById(long id) {
        return jdbcClient.sql("SELECT " + ANNOUNCEMENT_COLUMNS
                        + " FROM user_svc.sys_announcements WHERE id = :id")
                .param("id", id)
                .query(ANNOUNCEMENT_ROW_MAPPER)
                .optional();
    }

    /**
     * 公共生效公告：enabled=true 且在生效时间窗口内；排序 sort_order ASC, id DESC。
     */
    public List<Announcement> findActiveAnnouncements() {
        return jdbcClient.sql("SELECT " + ANNOUNCEMENT_COLUMNS + " FROM user_svc.sys_announcements"
                        + " WHERE enabled = TRUE"
                        + " AND (start_at IS NULL OR start_at <= now())"
                        + " AND (end_at IS NULL OR end_at >= now())"
                        + " ORDER BY sort_order ASC, id DESC")
                .query(ANNOUNCEMENT_ROW_MAPPER)
                .list();
    }

    public Announcement insertAnnouncement(String title, String content, String type, String linkUrl,
                                           boolean enabled, int sortOrder, Instant startAt, Instant endAt,
                                           Long createdBy) {
        return jdbcClient.sql("""
                        INSERT INTO user_svc.sys_announcements
                            (title, content, type, link_url, enabled, sort_order, start_at, end_at, created_by)
                        VALUES (:title, :content, :type, :linkUrl, :enabled, :sortOrder,
                                CAST(:startAt AS timestamptz), CAST(:endAt AS timestamptz), :createdBy)
                        RETURNING id, title, content, type, link_url, enabled, sort_order, start_at, end_at,
                                  created_by, created_at, updated_at
                        """)
                .param("title", title)
                .param("content", content)
                .param("type", type)
                .param("linkUrl", linkUrl, Types.VARCHAR)
                .param("enabled", enabled)
                .param("sortOrder", sortOrder)
                .param("startAt", timestamptzParam(startAt), Types.VARCHAR)
                .param("endAt", timestamptzParam(endAt), Types.VARCHAR)
                .param("createdBy", createdBy, Types.BIGINT)
                .query(ANNOUNCEMENT_ROW_MAPPER)
                .single();
    }

    public Optional<Announcement> updateAnnouncement(long id, String title, String content, String type,
                                                     String linkUrl, boolean enabled, int sortOrder,
                                                     Instant startAt, Instant endAt) {
        return jdbcClient.sql("""
                        UPDATE user_svc.sys_announcements
                        SET title = :title, content = :content, type = :type, link_url = :linkUrl,
                            enabled = :enabled, sort_order = :sortOrder,
                            start_at = CAST(:startAt AS timestamptz), end_at = CAST(:endAt AS timestamptz),
                            updated_at = now()
                        WHERE id = :id
                        RETURNING id, title, content, type, link_url, enabled, sort_order, start_at, end_at,
                                  created_by, created_at, updated_at
                        """)
                .param("id", id)
                .param("title", title)
                .param("content", content)
                .param("type", type)
                .param("linkUrl", linkUrl, Types.VARCHAR)
                .param("enabled", enabled)
                .param("sortOrder", sortOrder)
                .param("startAt", timestamptzParam(startAt), Types.VARCHAR)
                .param("endAt", timestamptzParam(endAt), Types.VARCHAR)
                .query(ANNOUNCEMENT_ROW_MAPPER)
                .optional();
    }

    public int deleteAnnouncement(long id) {
        return jdbcClient.sql("DELETE FROM user_svc.sys_announcements WHERE id = :id")
                .param("id", id)
                .update();
    }

    // ------------------------------------------------------------------ 敏感词

    public long countSensitiveWords(String level, Boolean enabled, String keywordPattern) {
        JdbcClient.StatementSpec spec = jdbcClient.sql(
                "SELECT COUNT(*) FROM user_svc.sys_sensitive_words" + wordWhere(level, enabled, keywordPattern));
        spec = bindWordFilter(spec, level, enabled, keywordPattern);
        Long count = spec.query(Long.class).single();
        return count == null ? 0L : count;
    }

    /**
     * 敏感词分页查询（created_at DESC，同时间按 id DESC）。
     */
    public List<SensitiveWord> findSensitiveWords(String level, Boolean enabled, String keywordPattern,
                                                  int limit, long offset) {
        JdbcClient.StatementSpec spec = jdbcClient.sql("SELECT " + WORD_COLUMNS
                        + " FROM user_svc.sys_sensitive_words" + wordWhere(level, enabled, keywordPattern)
                        + " ORDER BY created_at DESC, id DESC LIMIT :limit OFFSET :offset")
                .param("limit", limit)
                .param("offset", offset);
        spec = bindWordFilter(spec, level, enabled, keywordPattern);
        return spec.query(WORD_ROW_MAPPER).list();
    }

    public Optional<SensitiveWord> findSensitiveWordById(long id) {
        return jdbcClient.sql("SELECT " + WORD_COLUMNS + " FROM user_svc.sys_sensitive_words WHERE id = :id")
                .param("id", id)
                .query(WORD_ROW_MAPPER)
                .optional();
    }

    /**
     * 按敏感词查重（大小写不敏感），返回已有记录（排除自身由 service 判断 id）。
     */
    public Optional<SensitiveWord> findSensitiveWordByWordIgnoreCase(String word) {
        return jdbcClient.sql("SELECT " + WORD_COLUMNS + " FROM user_svc.sys_sensitive_words"
                        + " WHERE LOWER(word) = LOWER(:word) LIMIT 1")
                .param("word", word)
                .query(WORD_ROW_MAPPER)
                .optional();
    }

    /**
     * 库中全部敏感词的小写集合（批量新增时跳过已存在词）。
     */
    public Set<String> findAllWordLowerSet() {
        return new HashSet<>(jdbcClient.sql("SELECT LOWER(word) FROM user_svc.sys_sensitive_words")
                .query(String.class)
                .list());
    }

    /**
     * 启用的敏感词（内部接口 /api/user/internal/risk/sensitive-words），按 id ASC。
     */
    public List<SensitiveWord> findEnabledSensitiveWords() {
        return jdbcClient.sql("SELECT " + WORD_COLUMNS + " FROM user_svc.sys_sensitive_words"
                        + " WHERE enabled = TRUE ORDER BY id ASC")
                .query(WORD_ROW_MAPPER)
                .list();
    }

    public SensitiveWord insertSensitiveWord(String word, String category, String level) {
        return jdbcClient.sql("""
                        INSERT INTO user_svc.sys_sensitive_words (word, category, level, enabled)
                        VALUES (:word, :category, :level, TRUE)
                        RETURNING id, word, category, level, enabled, created_at, updated_at
                        """)
                .param("word", word)
                .param("category", category)
                .param("level", level)
                .query(WORD_ROW_MAPPER)
                .single();
    }

    /**
     * 批量新增用：大小写不敏感判重后插入（已存在 / 并发冲突返回 0，不抛异常，避免事务中断）。
     */
    public int insertSensitiveWordIfAbsentIgnoreCase(String word, String category, String level) {
        return jdbcClient.sql("""
                        INSERT INTO user_svc.sys_sensitive_words (word, category, level, enabled)
                        SELECT CAST(:word AS varchar), CAST(:category AS varchar), CAST(:level AS varchar), TRUE
                        WHERE NOT EXISTS (
                            SELECT 1 FROM user_svc.sys_sensitive_words WHERE LOWER(word) = LOWER(:word)
                        )
                        ON CONFLICT (word) DO NOTHING
                        """)
                .param("word", word)
                .param("category", category)
                .param("level", level)
                .update();
    }

    public Optional<SensitiveWord> updateSensitiveWord(long id, String word, String category, String level,
                                                       boolean enabled) {
        return jdbcClient.sql("""
                        UPDATE user_svc.sys_sensitive_words
                        SET word = :word, category = :category, level = :level,
                            enabled = :enabled, updated_at = now()
                        WHERE id = :id
                        RETURNING id, word, category, level, enabled, created_at, updated_at
                        """)
                .param("id", id)
                .param("word", word)
                .param("category", category)
                .param("level", level)
                .param("enabled", enabled)
                .query(WORD_ROW_MAPPER)
                .optional();
    }

    public int deleteSensitiveWord(long id) {
        return jdbcClient.sql("DELETE FROM user_svc.sys_sensitive_words WHERE id = :id")
                .param("id", id)
                .update();
    }

    // ------------------------------------------------------------------ 风控规则

    public Optional<RiskConfigEntry> findRiskConfigEntry(String key) {
        return jdbcClient.sql("SELECT config_key, config_value, updated_at FROM user_svc.sys_risk_config"
                        + " WHERE config_key = :key")
                .param("key", key)
                .query((rs, rowNum) -> new RiskConfigEntry(
                        rs.getString("config_key"),
                        rs.getString("config_value"),
                        instant(rs, "updated_at")))
                .optional();
    }

    /**
     * 写入或更新风控配置键（同时刷新 updated_at）。
     */
    public int upsertRiskConfig(String key, String value) {
        return jdbcClient.sql("""
                        INSERT INTO user_svc.sys_risk_config (config_key, config_value, updated_at)
                        VALUES (:key, :value, now())
                        ON CONFLICT (config_key) DO UPDATE
                        SET config_value = EXCLUDED.config_value, updated_at = now()
                        """)
                .param("key", key)
                .param("value", value)
                .update();
    }

    // ------------------------------------------------------------------ helpers

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        OffsetDateTime value = rs.getObject(column, OffsetDateTime.class);
        return value == null ? null : value.toInstant();
    }

    /**
     * 可空 Instant 以 ISO-8601 字符串传入并 CAST 为 timestamptz（null 安全）。
     */
    private static String timestamptzParam(Instant instant) {
        return instant == null ? null : OffsetDateTime.ofInstant(instant, ZoneOffset.UTC).toString();
    }

    private static String announcementWhere(String type, Boolean enabled, String keywordPattern) {
        StringBuilder where = new StringBuilder(" WHERE 1 = 1");
        if (type != null) {
            where.append(" AND type = :type");
        }
        if (enabled != null) {
            where.append(" AND enabled = :enabled");
        }
        if (keywordPattern != null) {
            where.append(" AND title ILIKE :keyword ESCAPE '\\'");
        }
        return where.toString();
    }

    private static JdbcClient.StatementSpec bindAnnouncementFilter(JdbcClient.StatementSpec spec, String type,
                                                                   Boolean enabled, String keywordPattern) {
        if (type != null) {
            spec = spec.param("type", type);
        }
        if (enabled != null) {
            spec = spec.param("enabled", enabled);
        }
        if (keywordPattern != null) {
            spec = spec.param("keyword", keywordPattern);
        }
        return spec;
    }

    private static String wordWhere(String level, Boolean enabled, String keywordPattern) {
        StringBuilder where = new StringBuilder(" WHERE 1 = 1");
        if (level != null) {
            where.append(" AND level = :level");
        }
        if (enabled != null) {
            where.append(" AND enabled = :enabled");
        }
        if (keywordPattern != null) {
            where.append(" AND word ILIKE :keyword ESCAPE '\\'");
        }
        return where.toString();
    }

    private static JdbcClient.StatementSpec bindWordFilter(JdbcClient.StatementSpec spec, String level,
                                                           Boolean enabled, String keywordPattern) {
        if (level != null) {
            spec = spec.param("level", level);
        }
        if (enabled != null) {
            spec = spec.param("enabled", enabled);
        }
        if (keywordPattern != null) {
            spec = spec.param("keyword", keywordPattern);
        }
        return spec;
    }
}
