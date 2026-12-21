package com.zhipinyuntu.user.repository;

import com.zhipinyuntu.user.domain.VerificationCode;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Optional;

/**
 * 验证码数据访问（PostgreSQL，schema {@code user_svc}，表 {@code verification_codes}；M8 ACC-02 / ACC-06）。
 *
 * <p>只存 {@code sha256(code + ":" + target + ":" + scene)}，不存明文验证码。</p>
 *
 * @author zhipinyuntu
 */
@Repository
public class VerificationCodeRepository {

    private static final String COLUMNS =
            "id, target, channel, scene, code_hash, expires_at, used, attempts, created_at";

    private static final RowMapper<VerificationCode> ROW_MAPPER = (rs, rowNum) -> new VerificationCode(
            rs.getLong("id"),
            rs.getString("target"),
            rs.getString("channel"),
            rs.getString("scene"),
            rs.getString("code_hash"),
            rs.getObject("expires_at", OffsetDateTime.class).toInstant(),
            rs.getBoolean("used"),
            rs.getInt("attempts"),
            rs.getObject("created_at", OffsetDateTime.class).toInstant());

    private final JdbcClient jdbcClient;

    public VerificationCodeRepository(JdbcClient jdbcClient) {
        this.jdbcClient = jdbcClient;
    }

    /**
     * 插入一条验证码记录并返回自增 id。
     */
    public long insert(String target, String channel, String scene, String codeHash, Instant expiresAt) {
        Long id = jdbcClient.sql("""
                        INSERT INTO user_svc.verification_codes
                            (target, channel, scene, code_hash, expires_at)
                        VALUES (:target, :channel, :scene, :codeHash, :expiresAt)
                        RETURNING id
                        """)
                .param("target", target)
                .param("channel", channel)
                .param("scene", scene)
                .param("codeHash", codeHash)
                .param("expiresAt", OffsetDateTime.ofInstant(expiresAt, ZoneOffset.UTC))
                .query(Long.class)
                .single();
        if (id == null) {
            throw new IllegalStateException("插入验证码记录未返回 id");
        }
        return id;
    }

    /**
     * 获取事务级 PostgreSQL 咨询锁：同一 key（{@code target + ':' + scene}）串行化，
     * 事务结束时自动释放（用于发码占位并发控制）。
     */
    public void acquireAdvisoryLock(String key) {
        jdbcClient.sql("SELECT pg_advisory_xact_lock(hashtext(:key))")
                .param("key", key)
                .query((rs, rowNum) -> 0)
                .single();
    }

    /**
     * 查询同一 target + scene 的最新一条记录（不限 used / 过期；用于冷却判断）。
     */
    public Optional<VerificationCode> findLatest(String target, String scene) {
        return jdbcClient.sql("SELECT " + COLUMNS + " FROM user_svc.verification_codes"
                        + " WHERE target = :target AND scene = :scene"
                        + " ORDER BY created_at DESC, id DESC LIMIT 1")
                .param("target", target)
                .param("scene", scene)
                .query(ROW_MAPPER)
                .optional();
    }

    /**
     * 查询同一 target + scene 的最新未使用且未过期记录（用于校验）。
     */
    public Optional<VerificationCode> findLatestUnusedUnexpired(String target, String scene) {
        return jdbcClient.sql("SELECT " + COLUMNS + " FROM user_svc.verification_codes"
                        + " WHERE target = :target AND scene = :scene AND used = FALSE AND expires_at > now()"
                        + " ORDER BY created_at DESC, id DESC LIMIT 1")
                .param("target", target)
                .param("scene", scene)
                .query(ROW_MAPPER)
                .optional();
    }

    /**
     * 错误尝试次数 +1。
     */
    public int incrementAttempts(long id) {
        return jdbcClient.sql("UPDATE user_svc.verification_codes SET attempts = attempts + 1 WHERE id = :id")
                .param("id", id)
                .update();
    }

    /**
     * 原子标记单条验证码已使用（仅 {@code used = FALSE} 时生效），返回受影响行数：
     * 0 表示已被并发请求消费或已失效。
     */
    public int markUsedIfUnused(long id) {
        return jdbcClient.sql("UPDATE user_svc.verification_codes SET used = TRUE WHERE id = :id AND used = FALSE")
                .param("id", id)
                .update();
    }

    /**
     * 删除单条验证码记录（发码失败撤销占位，确保可立即重试且不受 60s 冷却影响）。
     */
    public int deleteById(long id) {
        return jdbcClient.sql("DELETE FROM user_svc.verification_codes WHERE id = :id")
                .param("id", id)
                .update();
    }

    /**
     * 作废同一 target + scene 的全部未使用验证码（校验成功后调用）。
     */
    public int markAllUsed(String target, String scene) {
        return jdbcClient.sql("UPDATE user_svc.verification_codes SET used = TRUE"
                        + " WHERE target = :target AND scene = :scene AND used = FALSE")
                .param("target", target)
                .param("scene", scene)
                .update();
    }
}
