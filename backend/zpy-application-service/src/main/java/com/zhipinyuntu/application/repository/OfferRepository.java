package com.zhipinyuntu.application.repository;

import com.zhipinyuntu.application.domain.Offer;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;

/**
 * Offer 数据访问（PostgreSQL schema {@code application_svc}，表 {@code offers}；M2_CONTRACTS §1.4）。
 *
 * @author zhipinyuntu
 */
@Repository
public class OfferRepository {

    private static final String COLUMNS =
            "id, application_id, company_id, seeker_user_id, hr_user_id, job_title, position, salary_detail, "
                    + "onboard_date, work_location, valid_until, remark, status, sent_at, responded_at, "
                    + "created_at, updated_at";

    private final JdbcClient jdbcClient;

    public OfferRepository(JdbcClient jdbcClient) {
        this.jdbcClient = jdbcClient;
    }

    /**
     * 按 application_id upsert（重新发放时替换字段，status=SENT、sent_at=now、responded_at=NULL）。
     *
     * @return Offer id
     */
    public long upsert(long applicationId, long companyId, long seekerUserId, long hrUserId, String jobTitle,
                       String position, String salaryDetail, LocalDate onboardDate, String workLocation,
                       OffsetDateTime validUntil, String remark) {
        Long id = jdbcClient.sql("""
                        INSERT INTO application_svc.offers
                            (application_id, company_id, seeker_user_id, hr_user_id, job_title, position,
                             salary_detail, onboard_date, work_location, valid_until, remark, status, sent_at,
                             responded_at)
                        VALUES
                            (:applicationId, :companyId, :seekerUserId, :hrUserId, :jobTitle, :position,
                             :salaryDetail, :onboardDate, :workLocation, :validUntil, :remark, 'SENT', now(), NULL)
                        ON CONFLICT (application_id) DO UPDATE SET
                            company_id = EXCLUDED.company_id,
                            seeker_user_id = EXCLUDED.seeker_user_id,
                            hr_user_id = EXCLUDED.hr_user_id,
                            job_title = EXCLUDED.job_title,
                            position = EXCLUDED.position,
                            salary_detail = EXCLUDED.salary_detail,
                            onboard_date = EXCLUDED.onboard_date,
                            work_location = EXCLUDED.work_location,
                            valid_until = EXCLUDED.valid_until,
                            remark = EXCLUDED.remark,
                            status = 'SENT',
                            sent_at = now(),
                            responded_at = NULL,
                            updated_at = now()
                        RETURNING id
                        """)
                .param("applicationId", applicationId)
                .param("companyId", companyId)
                .param("seekerUserId", seekerUserId)
                .param("hrUserId", hrUserId)
                .param("jobTitle", jobTitle, Types.VARCHAR)
                .param("position", position, Types.VARCHAR)
                .param("salaryDetail", salaryDetail, Types.VARCHAR)
                .param("onboardDate", onboardDate, Types.DATE)
                .param("workLocation", workLocation, Types.VARCHAR)
                .param("validUntil", validUntil)
                .param("remark", remark, Types.VARCHAR)
                .query(Long.class)
                .single();
        if (id == null) {
            throw new IllegalStateException("upsert Offer 未返回 id");
        }
        return id;
    }

    public Optional<Offer> findById(long id) {
        return jdbcClient.sql("SELECT " + COLUMNS + " FROM application_svc.offers WHERE id = :id")
                .param("id", id)
                .query(this::mapOffer)
                .optional();
    }

    /**
     * 加行锁读取（接受 / 拒绝 / 懒过期，防并发）。
     */
    public Optional<Offer> findByIdForUpdate(long id) {
        return jdbcClient.sql("SELECT " + COLUMNS + " FROM application_svc.offers WHERE id = :id FOR UPDATE")
                .param("id", id)
                .query(this::mapOffer)
                .optional();
    }

    public Optional<Offer> findByApplicationId(long applicationId) {
        return jdbcClient.sql("SELECT " + COLUMNS
                        + " FROM application_svc.offers WHERE application_id = :applicationId")
                .param("applicationId", applicationId)
                .query(this::mapOffer)
                .optional();
    }

    /**
     * 状态流转（CAS：仅当 status = expectedStatus；不更新 responded_at）。
     */
    public int updateStatus(long id, String expectedStatus, String newStatus) {
        return jdbcClient.sql("""
                        UPDATE application_svc.offers
                        SET status = :newStatus, updated_at = now()
                        WHERE id = :id AND status = :expectedStatus
                        """)
                .param("id", id)
                .param("expectedStatus", expectedStatus)
                .param("newStatus", newStatus)
                .update();
    }

    /**
     * 候选人回应（CAS：仅当 status = expectedStatus；置 responded_at=now）。
     */
    public int updateResponded(long id, String expectedStatus, String newStatus) {
        return jdbcClient.sql("""
                        UPDATE application_svc.offers
                        SET status = :newStatus, responded_at = now(), updated_at = now()
                        WHERE id = :id AND status = :expectedStatus
                        """)
                .param("id", id)
                .param("expectedStatus", expectedStatus)
                .param("newStatus", newStatus)
                .update();
    }

    /**
     * 本人到期待过期 Offer（SENT 且 valid_until &lt; now）。
     */
    public List<Offer> findDueBySeeker(long seekerUserId, OffsetDateTime now) {
        return jdbcClient.sql("SELECT " + COLUMNS + " FROM application_svc.offers "
                        + "WHERE seeker_user_id = :seekerUserId AND status = 'SENT' AND valid_until < :now "
                        + "ORDER BY id")
                .param("seekerUserId", seekerUserId)
                .param("now", now)
                .query(this::mapOffer)
                .list();
    }

    /**
     * 本企业到期待过期 Offer（SENT 且 valid_until &lt; now）。
     */
    public List<Offer> findDueByCompany(long companyId, OffsetDateTime now) {
        return jdbcClient.sql("SELECT " + COLUMNS + " FROM application_svc.offers "
                        + "WHERE company_id = :companyId AND status = 'SENT' AND valid_until < :now "
                        + "ORDER BY id")
                .param("companyId", companyId)
                .param("now", now)
                .query(this::mapOffer)
                .list();
    }

    /**
     * 求职者本人 Offer 列表（{@code created_at DESC, id DESC}）；联查投递固化的企业名称。
     */
    public List<OfferSeekerRow> findBySeeker(long seekerUserId, int limit, long offset) {
        return jdbcClient.sql("""
                        SELECT o.id, o.application_id, o.job_title, a.company_name, o.position, o.salary_detail,
                               o.onboard_date, o.work_location, o.valid_until, o.remark, o.status, o.sent_at,
                               o.responded_at
                        FROM application_svc.offers o
                        JOIN application_svc.applications a ON a.id = o.application_id
                        WHERE o.seeker_user_id = :seekerUserId
                        ORDER BY o.created_at DESC, o.id DESC
                        LIMIT :limit OFFSET :offset
                        """)
                .param("seekerUserId", seekerUserId)
                .param("limit", limit)
                .param("offset", offset)
                .query(this::mapSeekerRow)
                .list();
    }

    public long countBySeeker(long seekerUserId) {
        Long count = jdbcClient.sql("SELECT count(*) FROM application_svc.offers WHERE seeker_user_id = :seekerUserId")
                .param("seekerUserId", seekerUserId)
                .query(Long.class)
                .single();
        return count == null ? 0L : count;
    }

    /**
     * 本企业 Offer 列表（{@code created_at DESC, id DESC}）；联查投递固化的职位 id 与候选人姓名。
     */
    public List<OfferHrListRow> findByCompany(long companyId, int limit, long offset) {
        return jdbcClient.sql("""
                        SELECT o.id, o.application_id, a.job_id, o.job_title,
                               a.resume_snapshot->'basic'->>'name' AS seeker_name,
                               o.position, o.status, o.valid_until, o.sent_at, o.responded_at
                        FROM application_svc.offers o
                        JOIN application_svc.applications a ON a.id = o.application_id
                        WHERE o.company_id = :companyId
                        ORDER BY o.created_at DESC, o.id DESC
                        LIMIT :limit OFFSET :offset
                        """)
                .param("companyId", companyId)
                .param("limit", limit)
                .param("offset", offset)
                .query(this::mapHrListRow)
                .list();
    }

    public long countByCompany(long companyId) {
        Long count = jdbcClient.sql("SELECT count(*) FROM application_svc.offers WHERE company_id = :companyId")
                .param("companyId", companyId)
                .query(Long.class)
                .single();
        return count == null ? 0L : count;
    }

    private Offer mapOffer(ResultSet rs, int rowNum) throws SQLException {
        return new Offer(
                rs.getLong("id"),
                rs.getLong("application_id"),
                rs.getLong("company_id"),
                rs.getLong("seeker_user_id"),
                rs.getLong("hr_user_id"),
                rs.getString("job_title"),
                rs.getString("position"),
                rs.getString("salary_detail"),
                rs.getObject("onboard_date", LocalDate.class),
                rs.getString("work_location"),
                rs.getObject("valid_until", OffsetDateTime.class),
                rs.getString("remark"),
                rs.getString("status"),
                rs.getObject("sent_at", OffsetDateTime.class),
                rs.getObject("responded_at", OffsetDateTime.class),
                rs.getObject("created_at", OffsetDateTime.class),
                rs.getObject("updated_at", OffsetDateTime.class));
    }

    private OfferSeekerRow mapSeekerRow(ResultSet rs, int rowNum) throws SQLException {
        return new OfferSeekerRow(
                rs.getLong("id"),
                rs.getLong("application_id"),
                rs.getString("job_title"),
                rs.getString("company_name"),
                rs.getString("position"),
                rs.getString("salary_detail"),
                rs.getObject("onboard_date", LocalDate.class),
                rs.getString("work_location"),
                rs.getObject("valid_until", OffsetDateTime.class),
                rs.getString("remark"),
                rs.getString("status"),
                rs.getObject("sent_at", OffsetDateTime.class),
                rs.getObject("responded_at", OffsetDateTime.class));
    }

    private OfferHrListRow mapHrListRow(ResultSet rs, int rowNum) throws SQLException {
        return new OfferHrListRow(
                rs.getLong("id"),
                rs.getLong("application_id"),
                rs.getLong("job_id"),
                rs.getString("job_title"),
                rs.getString("seeker_name"),
                rs.getString("position"),
                rs.getString("status"),
                rs.getObject("valid_until", OffsetDateTime.class),
                rs.getObject("sent_at", OffsetDateTime.class),
                rs.getObject("responded_at", OffsetDateTime.class));
    }

    /**
     * 求职者 Offer 列表 / 详情查询行（联查投递固化的企业名称）。
     */
    public record OfferSeekerRow(
            long id,
            long applicationId,
            String jobTitle,
            String companyName,
            String position,
            String salaryDetail,
            LocalDate onboardDate,
            String workLocation,
            OffsetDateTime validUntil,
            String remark,
            String status,
            OffsetDateTime sentAt,
            OffsetDateTime respondedAt) {
    }

    /**
     * HR Offer 列表查询行（联查投递固化的职位 id 与候选人姓名）。
     */
    public record OfferHrListRow(
            long id,
            long applicationId,
            long jobId,
            String jobTitle,
            String seekerName,
            String position,
            String status,
            OffsetDateTime validUntil,
            OffsetDateTime sentAt,
            OffsetDateTime respondedAt) {
    }
}
