package com.zhipinyuntu.job.repository;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.zhipinyuntu.job.domain.Job;
import com.zhipinyuntu.job.domain.JobStatus;
import com.zhipinyuntu.job.dto.JobCard;
import com.zhipinyuntu.job.dto.JobManageCard;
import com.zhipinyuntu.job.dto.ReviewQueueItem;
import com.zhipinyuntu.job.search.JobSearchQuery;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * 职位数据访问（PostgreSQL，schema {@code job_svc}，表 {@code jobs}；M1_CONTRACTS §4）。
 *
 * <p>使用 Spring {@link JdbcClient}（参数化 SQL）；{@code profile} 以 JSONB 存储；
 * 时间字段统一转换为服务器时区偏移时间（如 +08:00）输出。</p>
 *
 * @author zhipinyuntu
 */
@Repository
public class JobRepository {

    private static final String JOB_COLUMNS =
            "id, hr_user_id, company_id, company_name, title, category, city, work_type, "
                    + "salary_min, salary_max, salary_negotiable, experience, education, headcount, "
                    + "description, profile, status, reject_reason, deadline, fair_id, "
                    + "view_count, apply_count, version, created_at, updated_at";

    private static final String CARD_COLUMNS =
            "id, title, company_id, company_name, city, category, work_type, salary_min, salary_max, "
                    + "salary_negotiable, experience, education, created_at";

    private final JdbcClient jdbcClient;
    private final ObjectMapper objectMapper;

    public JobRepository(JdbcClient jdbcClient, ObjectMapper objectMapper) {
        this.jdbcClient = jdbcClient;
        this.objectMapper = objectMapper;
    }

    // ------------------------------------------------------------------ 写入

    /**
     * 新建职位草稿，返回自增 id。
     */
    public long insert(long hrUserId, long companyId, String companyName, String title, String category,
                       String city, String workType, Integer salaryMin, Integer salaryMax,
                       boolean salaryNegotiable, String experience, String education, Integer headcount,
                       String description, JsonNode profile, String status, LocalDate deadline) {
        Long id = jdbcClient.sql("""
                        INSERT INTO job_svc.jobs
                            (hr_user_id, company_id, company_name, title, category, city, work_type,
                             salary_min, salary_max, salary_negotiable, experience, education, headcount,
                             description, profile, status, deadline)
                        VALUES
                            (:hrUserId, :companyId, :companyName, :title, :category, :city, :workType,
                             :salaryMin, :salaryMax, :salaryNegotiable, :experience, :education, :headcount,
                             :description, CAST(:profile AS jsonb), :status, :deadline)
                        RETURNING id
                        """)
                .param("hrUserId", hrUserId)
                .param("companyId", companyId)
                .param("companyName", companyName, Types.VARCHAR)
                .param("title", title)
                .param("category", category, Types.VARCHAR)
                .param("city", city)
                .param("workType", workType, Types.VARCHAR)
                .param("salaryMin", salaryMin, Types.INTEGER)
                .param("salaryMax", salaryMax, Types.INTEGER)
                .param("salaryNegotiable", salaryNegotiable)
                .param("experience", experience, Types.VARCHAR)
                .param("education", education, Types.VARCHAR)
                .param("headcount", headcount, Types.INTEGER)
                .param("description", description, Types.VARCHAR)
                .param("profile", toJson(profile), Types.VARCHAR)
                .param("status", status)
                .param("deadline", deadline, Types.DATE)
                .query(Long.class)
                .single();
        if (id == null) {
            throw new IllegalStateException("插入职位未返回 id");
        }
        return id;
    }

    /**
     * 更新草稿 / 已驳回职位字段（仅 DRAFT / REJECTED 生效，返回受影响行数）。
     */
    public int updateDraft(long id, String title, String category, String city, String workType,
                           Integer salaryMin, Integer salaryMax, boolean salaryNegotiable, String experience,
                           String education, Integer headcount, String description, JsonNode profile,
                           LocalDate deadline) {
        return jdbcClient.sql("""
                        UPDATE job_svc.jobs
                        SET title = :title, category = :category, city = :city, work_type = :workType,
                            salary_min = :salaryMin, salary_max = :salaryMax, salary_negotiable = :salaryNegotiable,
                            experience = :experience, education = :education, headcount = :headcount,
                            description = :description, profile = CAST(:profile AS jsonb), deadline = :deadline,
                            version = version + 1, updated_at = now()
                        WHERE id = :id AND status IN ('DRAFT', 'REJECTED')
                        """)
                .param("id", id)
                .param("title", title)
                .param("category", category, Types.VARCHAR)
                .param("city", city)
                .param("workType", workType, Types.VARCHAR)
                .param("salaryMin", salaryMin, Types.INTEGER)
                .param("salaryMax", salaryMax, Types.INTEGER)
                .param("salaryNegotiable", salaryNegotiable)
                .param("experience", experience, Types.VARCHAR)
                .param("education", education, Types.VARCHAR)
                .param("headcount", headcount, Types.INTEGER)
                .param("description", description, Types.VARCHAR)
                .param("profile", toJson(profile), Types.VARCHAR)
                .param("deadline", deadline, Types.DATE)
                .update();
    }

    /**
     * 写入 AI 生成的职位描述与岗位画像（仅 DRAFT / REJECTED 生效，CAS 返回受影响行数）。
     */
    public int updateGenerated(long id, String description, JsonNode profile) {
        return jdbcClient.sql("""
                        UPDATE job_svc.jobs
                        SET description = :description, profile = CAST(:profile AS jsonb),
                            version = version + 1, updated_at = now()
                        WHERE id = :id AND status IN ('DRAFT', 'REJECTED')
                        """)
                .param("id", id)
                .param("description", description)
                .param("profile", toJson(profile), Types.VARCHAR)
                .update();
    }

    /**
     * 更新职位状态（调用方已完成状态机校验 / 行锁 / 状态 CAS），同时更新 reject_reason、version 与 updated_at。
     */
    public int updateStatus(long id, String status, String rejectReason) {
        return jdbcClient.sql("""
                        UPDATE job_svc.jobs
                        SET status = :status, reject_reason = :rejectReason,
                            version = version + 1, updated_at = now()
                        WHERE id = :id
                        """)
                .param("id", id)
                .param("status", status)
                .param("rejectReason", rejectReason, Types.VARCHAR)
                .update();
    }

    /**
     * 浏览数 +1（不更新 updated_at，保持审核队列 submittedAt 不变），返回最新浏览数。
     */
    public Optional<Integer> incrementViewCount(long id) {
        return jdbcClient.sql("""
                        UPDATE job_svc.jobs SET view_count = view_count + 1
                        WHERE id = :id
                        RETURNING view_count
                        """)
                .param("id", id)
                .query(Integer.class)
                .optional();
    }

    /**
     * 过期扫描（M6_CONTRACTS §2）：将 {@code status='PUBLISHED' AND deadline IS NOT NULL AND deadline < CURRENT_DATE}
     * 的职位批量置为 {@code EXPIRED}（updated_at=now、version+1），返回本次过期的职位 id（升序）。
     */
    public List<Long> expireOverdueJobs() {
        return jdbcClient.sql("""
                        WITH expired AS (
                            UPDATE job_svc.jobs
                            SET status = 'EXPIRED', version = version + 1, updated_at = now()
                            WHERE status = 'PUBLISHED' AND deadline IS NOT NULL AND deadline < CURRENT_DATE
                            RETURNING id
                        )
                        SELECT id FROM expired ORDER BY id
                        """)
                .query(Long.class)
                .list();
    }

    /**
     * 投递数 +1（application-service 内部接口调用），返回最新投递数；职位不存在返回空。
     */
    public Optional<Integer> incrementApplyCount(long id) {
        return jdbcClient.sql("""
                        UPDATE job_svc.jobs SET apply_count = apply_count + 1
                        WHERE id = :id
                        RETURNING apply_count
                        """)
                .param("id", id)
                .query(Integer.class)
                .optional();
    }

    // ------------------------------------------------------------------ 读取

    public Optional<Job> findById(long id) {
        return jdbcClient.sql("SELECT " + JOB_COLUMNS + " FROM job_svc.jobs WHERE id = :id")
                .param("id", id)
                .query(this::mapJob)
                .optional();
    }

    /**
     * 加行锁读取职位（HR 编辑 / 状态流转、管理端审核使用，防止并发状态漂移）。
     */
    public Optional<Job> findByIdForUpdate(long id) {
        return jdbcClient.sql("SELECT " + JOB_COLUMNS + " FROM job_svc.jobs WHERE id = :id FOR UPDATE")
                .param("id", id)
                .query(this::mapJob)
                .optional();
    }

    /**
     * 本企业职位总数（status 为空时不过滤；M5_CONTRACTS §1.3：按 company_id 归属，同企业成员共享）。
     */
    public long countByCompany(long companyId, String status) {
        String sql = "SELECT COUNT(*) FROM job_svc.jobs WHERE company_id = :companyId"
                + (status != null ? " AND status = :status" : "");
        JdbcClient.StatementSpec spec = jdbcClient.sql(sql).param("companyId", companyId);
        if (status != null) {
            spec = spec.param("status", status);
        }
        Long count = spec.query(Long.class).single();
        return count == null ? 0L : count;
    }

    /**
     * 本企业职位分页列表（按更新时间倒序；M5_CONTRACTS §1.3：按 company_id 归属，同企业成员共享）。
     */
    public List<JobManageCard> listByCompany(long companyId, String status, int limit, long offset) {
        String sql = "SELECT " + JOB_COLUMNS + " FROM job_svc.jobs WHERE company_id = :companyId"
                + (status != null ? " AND status = :status" : "")
                + " ORDER BY updated_at DESC, id DESC LIMIT :limit OFFSET :offset";
        JdbcClient.StatementSpec spec = jdbcClient.sql(sql)
                .param("companyId", companyId)
                .param("limit", limit)
                .param("offset", offset);
        if (status != null) {
            spec = spec.param("status", status);
        }
        return spec.query((rs, rowNum) -> JobManageCard.from(mapJob(rs, rowNum))).list();
    }

    // ------------------------------------------------------------------ 管理端审核队列

    /**
     * 审核队列总数（keyword 按 title / companyName 模糊）。
     */
    public long countReviewQueue(String status, String keywordPattern) {
        String sql = "SELECT COUNT(*) FROM job_svc.jobs WHERE status = :status"
                + (keywordPattern != null
                ? " AND (title ILIKE :keyword ESCAPE '\\' OR company_name ILIKE :keyword ESCAPE '\\')" : "");
        JdbcClient.StatementSpec spec = jdbcClient.sql(sql).param("status", status);
        if (keywordPattern != null) {
            spec = spec.param("keyword", keywordPattern);
        }
        Long count = spec.query(Long.class).single();
        return count == null ? 0L : count;
    }

    /**
     * 审核队列分页（按提交时间 updated_at 倒序；LEFT JOIN LATERAL 取最新一条 job_reviews）。
     */
    public List<ReviewQueueItem> listReviewQueue(String status, String keywordPattern, int limit, long offset) {
        String sql = "SELECT j.id AS job_id, j.title, j.company_name, j.city, j.category, "
                + "j.salary_min, j.salary_max, j.updated_at AS submitted_at, r.risk_level, r.hit_items "
                + "FROM job_svc.jobs j "
                + "LEFT JOIN LATERAL (SELECT risk_level, hit_items FROM job_svc.job_reviews jr "
                + "WHERE jr.job_id = j.id ORDER BY jr.id DESC LIMIT 1) r ON TRUE "
                + "WHERE j.status = :status"
                + (keywordPattern != null
                ? " AND (j.title ILIKE :keyword ESCAPE '\\' OR j.company_name ILIKE :keyword ESCAPE '\\')" : "")
                + " ORDER BY j.updated_at DESC, j.id DESC LIMIT :limit OFFSET :offset";
        JdbcClient.StatementSpec spec = jdbcClient.sql(sql)
                .param("status", status)
                .param("limit", limit)
                .param("offset", offset);
        if (keywordPattern != null) {
            spec = spec.param("keyword", keywordPattern);
        }
        return spec.query((rs, rowNum) -> new ReviewQueueItem(
                rs.getLong("job_id"),
                rs.getString("title"),
                rs.getString("company_name"),
                rs.getString("city"),
                rs.getString("category"),
                rs.getObject("salary_min", Integer.class),
                rs.getObject("salary_max", Integer.class),
                toLocal(rs.getObject("submitted_at", OffsetDateTime.class)),
                rs.getString("risk_level"),
                parseJson(rs.getString("hit_items")))).list();
    }

    // ------------------------------------------------------------------ PG 保底搜索（ES 不可用时）

    /**
     * 公开搜索保底总数（title / description / company_name ILIKE + 精确条件）。
     */
    public long countPublishedFallback(JobSearchQuery query) {
        Map<String, Object> params = new HashMap<>();
        String where = buildFallbackWhere(query, params);
        return countWithParams("SELECT COUNT(*) FROM job_svc.jobs " + where, params);
    }

    /**
     * 公开搜索保底分页列表（按最新发布倒序；无法按相关度排序）。
     */
    public List<JobCard> listPublishedFallback(JobSearchQuery query, int limit, long offset) {
        Map<String, Object> params = new HashMap<>();
        String where = buildFallbackWhere(query, params);
        JdbcClient.StatementSpec spec = jdbcClient.sql(
                        "SELECT " + CARD_COLUMNS + " FROM job_svc.jobs " + where
                                + " ORDER BY created_at DESC, id DESC LIMIT :limit OFFSET :offset")
                .param("limit", limit)
                .param("offset", offset);
        for (Map.Entry<String, Object> entry : params.entrySet()) {
            spec = spec.param(entry.getKey(), entry.getValue());
        }
        return spec.query((rs, rowNum) -> mapCard(rs)).list();
    }

    /**
     * 按给定 id 顺序取已发布职位卡片（向量推荐命中用，M8_CONTRACTS §5.3）：仅返回 {@code PUBLISHED}，
     * 结果顺序与入参一致，重复 / 不存在 / 非 PUBLISHED 的 id 自动忽略。
     */
    public List<JobCard> listPublishedByIds(List<Long> ids) {
        if (ids == null || ids.isEmpty()) {
            return List.of();
        }
        List<Long> distinct = new ArrayList<>();
        Set<Long> seen = new HashSet<>();
        for (Long id : ids) {
            if (id != null && seen.add(id)) {
                distinct.add(id);
            }
        }
        if (distinct.isEmpty()) {
            return List.of();
        }
        StringBuilder placeholders = new StringBuilder();
        for (int i = 0; i < distinct.size(); i++) {
            if (i > 0) {
                placeholders.append(", ");
            }
            placeholders.append(":id").append(i);
        }
        JdbcClient.StatementSpec spec = jdbcClient.sql("SELECT " + CARD_COLUMNS
                + " FROM job_svc.jobs WHERE status = 'PUBLISHED' AND id IN (" + placeholders + ")");
        for (int i = 0; i < distinct.size(); i++) {
            spec = spec.param("id" + i, distinct.get(i));
        }
        Map<Long, JobCard> byId = new HashMap<>();
        for (JobCard card : spec.query((rs, rowNum) -> mapCard(rs)).list()) {
            byId.put(card.id(), card);
        }
        List<JobCard> ordered = new ArrayList<>();
        for (Long id : distinct) {
            JobCard card = byId.get(id);
            if (card != null) {
                ordered.add(card);
            }
        }
        return ordered;
    }

    /**
     * 按 id 列表取完整职位（过期扫描提交前取快照用于渠道 OFFLINE 推送，M8_CONTRACTS §5.2）。
     */
    public List<Job> findByIds(List<Long> ids) {
        if (ids == null || ids.isEmpty()) {
            return List.of();
        }
        StringBuilder placeholders = new StringBuilder();
        for (int i = 0; i < ids.size(); i++) {
            if (i > 0) {
                placeholders.append(", ");
            }
            placeholders.append(":id").append(i);
        }
        JdbcClient.StatementSpec spec = jdbcClient.sql("SELECT " + JOB_COLUMNS
                + " FROM job_svc.jobs WHERE id IN (" + placeholders + ")");
        for (int i = 0; i < ids.size(); i++) {
            spec = spec.param("id" + i, ids.get(i));
        }
        return spec.query((rs, rowNum) -> mapJob(rs, rowNum)).list();
    }

    /**
     * 全部已发布职位（向量回填重建用，M8_CONTRACTS §5.3，按 id 升序）。
     */
    public List<Job> listPublished() {
        return jdbcClient.sql("SELECT " + JOB_COLUMNS + " FROM job_svc.jobs WHERE status = 'PUBLISHED' ORDER BY id")
                .query((rs, rowNum) -> mapJob(rs, rowNum))
                .list();
    }

    /**
     * 最新已发布职位（推荐补位 / 降级用），按创建时间倒序。
     */
    public List<JobCard> listPublishedLatest(int limit) {
        return jdbcClient.sql("SELECT " + CARD_COLUMNS + " FROM job_svc.jobs WHERE status = 'PUBLISHED' "
                        + "ORDER BY created_at DESC, id DESC LIMIT :limit")
                .param("limit", limit)
                .query((rs, rowNum) -> mapCard(rs))
                .list();
    }

    private String buildFallbackWhere(JobSearchQuery query, Map<String, Object> params) {
        StringBuilder where = new StringBuilder("WHERE status = 'PUBLISHED'");
        if (query.keyword() != null && !query.keyword().isBlank()) {
            where.append(" AND (title ILIKE :keyword ESCAPE '\\' OR description ILIKE :keyword ESCAPE '\\'")
                    .append(" OR company_name ILIKE :keyword ESCAPE '\\')");
            params.put("keyword", "%" + escapeLike(query.keyword().trim()) + "%");
        }
        appendEquals(where, params, "city", query.city());
        appendEquals(where, params, "category", query.category());
        appendEquals(where, params, "work_type", query.workType());
        appendEquals(where, params, "experience", query.experience());
        appendEquals(where, params, "education", query.education());
        if (query.salaryMin() != null || query.salaryMax() != null) {
            where.append(" AND (salary_negotiable = TRUE OR salary_min IS NULL OR (");
            if (query.salaryMin() != null && query.salaryMax() != null) {
                where.append("salary_max >= :salaryMin AND salary_min <= :salaryMax");
                params.put("salaryMin", query.salaryMin());
                params.put("salaryMax", query.salaryMax());
            } else if (query.salaryMin() != null) {
                where.append("salary_max >= :salaryMin");
                params.put("salaryMin", query.salaryMin());
            } else {
                where.append("salary_min <= :salaryMax");
                params.put("salaryMax", query.salaryMax());
            }
            where.append("))");
        }
        return where.toString();
    }

    private static void appendEquals(StringBuilder where, Map<String, Object> params, String column, String value) {
        if (value != null && !value.isBlank()) {
            String paramName = column.replace("_", "") + "Param";
            where.append(" AND ").append(column).append(" = :").append(paramName);
            params.put(paramName, value.trim());
        }
    }

    private long countWithParams(String sql, Map<String, Object> params) {
        JdbcClient.StatementSpec spec = jdbcClient.sql(sql);
        for (Map.Entry<String, Object> entry : params.entrySet()) {
            spec = spec.param(entry.getKey(), entry.getValue());
        }
        Long count = spec.query(Long.class).single();
        return count == null ? 0L : count;
    }

    private static String escapeLike(String value) {
        return value.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
    }

    // ------------------------------------------------------------------ 行映射

    private Job mapJob(ResultSet rs, int rowNum) throws SQLException {
        return new Job(
                rs.getLong("id"),
                rs.getObject("hr_user_id", Long.class),
                rs.getLong("company_id"),
                rs.getString("company_name"),
                rs.getString("title"),
                rs.getString("category"),
                rs.getString("city"),
                rs.getString("work_type"),
                rs.getObject("salary_min", Integer.class),
                rs.getObject("salary_max", Integer.class),
                rs.getBoolean("salary_negotiable"),
                rs.getString("experience"),
                rs.getString("education"),
                rs.getObject("headcount", Integer.class),
                rs.getString("description"),
                parseJson(rs.getString("profile")),
                JobStatus.valueOf(rs.getString("status")),
                rs.getString("reject_reason"),
                rs.getObject("deadline", LocalDate.class),
                rs.getObject("fair_id", Long.class),
                rs.getInt("view_count"),
                rs.getInt("apply_count"),
                rs.getInt("version"),
                toLocal(rs.getObject("created_at", OffsetDateTime.class)),
                toLocal(rs.getObject("updated_at", OffsetDateTime.class)));
    }

    private JobCard mapCard(ResultSet rs) throws SQLException {
        return new JobCard(
                rs.getLong("id"),
                rs.getString("title"),
                rs.getLong("company_id"),
                rs.getString("company_name"),
                rs.getString("city"),
                rs.getString("category"),
                rs.getString("work_type"),
                rs.getObject("salary_min", Integer.class),
                rs.getObject("salary_max", Integer.class),
                rs.getBoolean("salary_negotiable"),
                rs.getString("experience"),
                rs.getString("education"),
                toLocal(rs.getObject("created_at", OffsetDateTime.class)));
    }

    private JsonNode parseJson(String json) {
        if (json == null || json.isBlank()) {
            return null;
        }
        try {
            return objectMapper.readTree(json);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("解析 JSONB 字段失败", ex);
        }
    }

    private String toJson(JsonNode json) {
        if (json == null || json.isNull()) {
            return null;
        }
        try {
            return objectMapper.writeValueAsString(json);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("序列化 JSONB 字段失败", ex);
        }
    }

    /**
     * TIMESTAMPTZ 读取结果（UTC）统一转换为服务器所在时区偏移时间（如 +08:00）。
     */
    private static OffsetDateTime toLocal(OffsetDateTime value) {
        return value == null ? null : value.atZoneSameInstant(ZoneId.systemDefault()).toOffsetDateTime();
    }
}
