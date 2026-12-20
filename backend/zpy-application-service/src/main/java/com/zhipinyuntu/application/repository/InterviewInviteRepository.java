package com.zhipinyuntu.application.repository;

import com.zhipinyuntu.application.domain.InterviewInvite;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.core.simple.JdbcClient.StatementSpec;
import org.springframework.stereotype.Repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;

/**
 * 面试邀约数据访问（PostgreSQL schema {@code application_svc}，表 {@code interview_invites}；M2_CONTRACTS §1.2）。
 *
 * <p>状态变更使用 {@code WHERE status = :expected} CAS 守卫；懒过期查询按截止时间筛选到期邀约。</p>
 *
 * @author zhipinyuntu
 */
@Repository
public class InterviewInviteRepository {

    private static final String COLUMNS =
            "id, application_id, job_id, company_id, seeker_user_id, hr_user_id, status, note, focus, "
                    + "confirm_deadline, answer_deadline, questions, questions_ready, report_ready, "
                    + "created_at, updated_at";

    /** 懒过期条件：PENDING 过确认截止，或 CONFIRMED 过作答截止。 */
    private static final String DUE_CONDITION = "((status = 'PENDING' AND confirm_deadline < :now) "
            + "OR (status = 'CONFIRMED' AND answer_deadline < :now))";

    private final JdbcClient jdbcClient;

    public InterviewInviteRepository(JdbcClient jdbcClient) {
        this.jdbcClient = jdbcClient;
    }

    /**
     * 新建邀约（PENDING，questions / questions_ready / report_ready 为默认值）。
     *
     * @return 新邀约 id
     */
    public long insert(long applicationId, long jobId, long companyId, long seekerUserId, long hrUserId,
                       String note, String focus, OffsetDateTime confirmDeadline, OffsetDateTime answerDeadline) {
        Long id = jdbcClient.sql("""
                        INSERT INTO application_svc.interview_invites
                            (application_id, job_id, company_id, seeker_user_id, hr_user_id, status, note, focus,
                             confirm_deadline, answer_deadline)
                        VALUES
                            (:applicationId, :jobId, :companyId, :seekerUserId, :hrUserId, 'PENDING', :note, :focus,
                             :confirmDeadline, :answerDeadline)
                        RETURNING id
                        """)
                .param("applicationId", applicationId)
                .param("jobId", jobId)
                .param("companyId", companyId)
                .param("seekerUserId", seekerUserId)
                .param("hrUserId", hrUserId)
                .param("note", note, Types.VARCHAR)
                .param("focus", focus, Types.VARCHAR)
                .param("confirmDeadline", confirmDeadline)
                .param("answerDeadline", answerDeadline)
                .query(Long.class)
                .single();
        if (id == null) {
            throw new IllegalStateException("插入面试邀约未返回 id");
        }
        return id;
    }

    public Optional<InterviewInvite> findById(long id) {
        return jdbcClient.sql("SELECT " + COLUMNS + " FROM application_svc.interview_invites WHERE id = :id")
                .param("id", id)
                .query(this::mapInvite)
                .optional();
    }

    /**
     * 加行锁读取（状态流转 / 懒过期 / 回写 questions·report，防并发）。
     */
    public Optional<InterviewInvite> findByIdForUpdate(long id) {
        return jdbcClient.sql("SELECT " + COLUMNS
                        + " FROM application_svc.interview_invites WHERE id = :id FOR UPDATE")
                .param("id", id)
                .query(this::mapInvite)
                .optional();
    }

    /**
     * 投递的最新一条邀约（{@code created_at DESC, id DESC}）。
     */
    public Optional<InterviewInvite> findLatestByApplicationId(long applicationId) {
        return jdbcClient.sql("SELECT " + COLUMNS + " FROM application_svc.interview_invites "
                        + "WHERE application_id = :applicationId ORDER BY created_at DESC, id DESC LIMIT 1")
                .param("applicationId", applicationId)
                .query(this::mapInvite)
                .optional();
    }

    /**
     * 状态流转（CAS：仅当 status = expectedStatus）。
     */
    public int updateStatus(long id, String expectedStatus, String newStatus) {
        return jdbcClient.sql("""
                        UPDATE application_svc.interview_invites
                        SET status = :newStatus, updated_at = now()
                        WHERE id = :id AND status = :expectedStatus
                        """)
                .param("id", id)
                .param("expectedStatus", expectedStatus)
                .param("newStatus", newStatus)
                .update();
    }

    /**
     * 回写 AI 出题结果：仅当邀约仍为 {@code expectedStatus}（CONFIRMED）时生效。
     */
    public int updateQuestions(long id, String questionsJson, String expectedStatus) {
        return jdbcClient.sql("""
                        UPDATE application_svc.interview_invites
                        SET questions = CAST(:questions AS jsonb), questions_ready = TRUE, updated_at = now()
                        WHERE id = :id AND status = :expectedStatus
                        """)
                .param("id", id)
                .param("questions", questionsJson, Types.VARCHAR)
                .param("expectedStatus", expectedStatus)
                .update();
    }

    /**
     * 置评估报告已就绪（幂等）。
     */
    public int markReportReady(long id) {
        return jdbcClient.sql("""
                        UPDATE application_svc.interview_invites
                        SET report_ready = TRUE, updated_at = now()
                        WHERE id = :id
                        """)
                .param("id", id)
                .update();
    }

    /**
     * HR 标记不合适时同步撤回 PENDING / CONFIRMED 邀约。
     *
     * @return 被撤回的邀约条数
     */
    public int withdrawPendingOrConfirmed(long applicationId) {
        return jdbcClient.sql("""
                        UPDATE application_svc.interview_invites
                        SET status = 'WITHDRAWN', updated_at = now()
                        WHERE application_id = :applicationId AND status IN ('PENDING', 'CONFIRMED')
                        """)
                .param("applicationId", applicationId)
                .update();
    }

    /**
     * 本企业到期待过期邀约（PENDING 且过确认截止 / CONFIRMED 且过作答截止）。
     */
    public List<InterviewInvite> findDueByCompany(long companyId, OffsetDateTime now) {
        return jdbcClient.sql("SELECT " + COLUMNS + " FROM application_svc.interview_invites "
                        + "WHERE company_id = :companyId AND " + DUE_CONDITION + " ORDER BY id")
                .param("companyId", companyId)
                .param("now", now)
                .query(this::mapInvite)
                .list();
    }

    /**
     * 本人（求职者）到期待过期邀约。
     */
    public List<InterviewInvite> findDueBySeeker(long seekerUserId, OffsetDateTime now) {
        return jdbcClient.sql("SELECT " + COLUMNS + " FROM application_svc.interview_invites "
                        + "WHERE seeker_user_id = :seekerUserId AND " + DUE_CONDITION + " ORDER BY id")
                .param("seekerUserId", seekerUserId)
                .param("now", now)
                .query(this::mapInvite)
                .list();
    }

    /**
     * HR 邀约列表（本企业）：按 {@code created_at DESC, id DESC}；联查投递固化的职位名称与候选人姓名。
     */
    public List<InviteHrListRow> findByCompany(long companyId, String status, int limit, long offset) {
        StringBuilder sql = new StringBuilder("""
                SELECT i.id, i.application_id, i.job_id, a.job_title, i.seeker_user_id,
                       a.resume_snapshot->'basic'->>'name' AS seeker_name,
                       i.status, i.confirm_deadline, i.answer_deadline, i.questions_ready, i.report_ready,
                       i.created_at
                FROM application_svc.interview_invites i
                JOIN application_svc.applications a ON a.id = i.application_id
                WHERE i.company_id = :companyId
                """);
        if (status != null) {
            sql.append(" AND i.status = :status");
        }
        sql.append(" ORDER BY i.created_at DESC, i.id DESC LIMIT :limit OFFSET :offset");
        StatementSpec spec = jdbcClient.sql(sql.toString())
                .param("companyId", companyId)
                .param("limit", limit)
                .param("offset", offset);
        if (status != null) {
            spec = spec.param("status", status);
        }
        return spec.query(this::mapHrListRow).list();
    }

    public long countByCompany(long companyId, String status) {
        StringBuilder sql = new StringBuilder(
                "SELECT count(*) FROM application_svc.interview_invites WHERE company_id = :companyId");
        if (status != null) {
            sql.append(" AND status = :status");
        }
        StatementSpec spec = jdbcClient.sql(sql.toString()).param("companyId", companyId);
        if (status != null) {
            spec = spec.param("status", status);
        }
        Long count = spec.query(Long.class).single();
        return count == null ? 0L : count;
    }

    /**
     * 求职者本人邀约列表：按 {@code created_at DESC, id DESC}；联查投递固化的职位名称与企业名称。
     */
    public List<InviteSeekerListRow> findBySeeker(long seekerUserId, int limit, long offset) {
        return jdbcClient.sql("""
                        SELECT i.id, i.application_id, a.job_title, a.company_name, i.status, i.note, i.focus,
                               i.confirm_deadline, i.answer_deadline, i.questions_ready, i.report_ready, i.created_at
                        FROM application_svc.interview_invites i
                        JOIN application_svc.applications a ON a.id = i.application_id
                        WHERE i.seeker_user_id = :seekerUserId
                        ORDER BY i.created_at DESC, i.id DESC
                        LIMIT :limit OFFSET :offset
                        """)
                .param("seekerUserId", seekerUserId)
                .param("limit", limit)
                .param("offset", offset)
                .query(this::mapSeekerListRow)
                .list();
    }

    public long countBySeeker(long seekerUserId) {
        Long count = jdbcClient.sql("SELECT count(*) FROM application_svc.interview_invites "
                        + "WHERE seeker_user_id = :seekerUserId")
                .param("seekerUserId", seekerUserId)
                .query(Long.class)
                .single();
        return count == null ? 0L : count;
    }

    private InterviewInvite mapInvite(ResultSet rs, int rowNum) throws SQLException {
        return new InterviewInvite(
                rs.getLong("id"),
                rs.getLong("application_id"),
                rs.getLong("job_id"),
                rs.getLong("company_id"),
                rs.getLong("seeker_user_id"),
                rs.getLong("hr_user_id"),
                rs.getString("status"),
                rs.getString("note"),
                rs.getString("focus"),
                rs.getObject("confirm_deadline", OffsetDateTime.class),
                rs.getObject("answer_deadline", OffsetDateTime.class),
                rs.getString("questions"),
                rs.getBoolean("questions_ready"),
                rs.getBoolean("report_ready"),
                rs.getObject("created_at", OffsetDateTime.class),
                rs.getObject("updated_at", OffsetDateTime.class));
    }

    private InviteHrListRow mapHrListRow(ResultSet rs, int rowNum) throws SQLException {
        return new InviteHrListRow(
                rs.getLong("id"),
                rs.getLong("application_id"),
                rs.getLong("job_id"),
                rs.getString("job_title"),
                rs.getLong("seeker_user_id"),
                rs.getString("seeker_name"),
                rs.getString("status"),
                rs.getObject("confirm_deadline", OffsetDateTime.class),
                rs.getObject("answer_deadline", OffsetDateTime.class),
                rs.getBoolean("questions_ready"),
                rs.getBoolean("report_ready"),
                rs.getObject("created_at", OffsetDateTime.class));
    }

    private InviteSeekerListRow mapSeekerListRow(ResultSet rs, int rowNum) throws SQLException {
        return new InviteSeekerListRow(
                rs.getLong("id"),
                rs.getLong("application_id"),
                rs.getString("job_title"),
                rs.getString("company_name"),
                rs.getString("status"),
                rs.getString("note"),
                rs.getString("focus"),
                rs.getObject("confirm_deadline", OffsetDateTime.class),
                rs.getObject("answer_deadline", OffsetDateTime.class),
                rs.getBoolean("questions_ready"),
                rs.getBoolean("report_ready"),
                rs.getObject("created_at", OffsetDateTime.class));
    }

    /**
     * HR 邀约列表查询行（联查投递固化的职位名称与候选人姓名）。
     */
    public record InviteHrListRow(
            long id,
            long applicationId,
            long jobId,
            String jobTitle,
            long seekerUserId,
            String seekerName,
            String status,
            OffsetDateTime confirmDeadline,
            OffsetDateTime answerDeadline,
            boolean questionsReady,
            boolean reportReady,
            OffsetDateTime createdAt) {
    }

    /**
     * 求职者邀约列表查询行（联查投递固化的职位名称与企业名称）。
     */
    public record InviteSeekerListRow(
            long id,
            long applicationId,
            String jobTitle,
            String companyName,
            String status,
            String note,
            String focus,
            OffsetDateTime confirmDeadline,
            OffsetDateTime answerDeadline,
            boolean questionsReady,
            boolean reportReady,
            OffsetDateTime createdAt) {
    }
}
