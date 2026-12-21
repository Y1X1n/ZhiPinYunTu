package com.zhipinyuntu.user.repository;

import com.zhipinyuntu.user.domain.VerificationCode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;

import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * VerificationCodeRepository 单测（Mockito 隔离 JdbcClient）：
 * 咨询锁 SQL（pg_advisory_xact_lock(hashtext(:key))）、原子消费 UPDATE（AND used = FALSE，返回影响行数）、
 * 删除占位记录 SQL、未用未过期查询与同 target+scene 全部作废 SQL 条件。
 */
@ExtendWith(MockitoExtension.class)
class VerificationCodeRepositoryTest {

    @Mock
    private JdbcClient jdbcClient;
    @Mock
    private JdbcClient.StatementSpec statementSpec;
    @Mock
    private JdbcClient.MappedQuerySpec<VerificationCode> mappedCodeQuery;
    @Mock
    private JdbcClient.MappedQuerySpec<Long> mappedLongQuery;

    private VerificationCodeRepository repository;

    @BeforeEach
    void setUp() {
        repository = new VerificationCodeRepository(jdbcClient);
    }

    @Test
    void acquireAdvisoryLock_usesPgAdvisoryXactLockWithHashtextOfKey() {
        when(jdbcClient.sql(anyString())).thenReturn(statementSpec);
        when(statementSpec.param(anyString(), any())).thenReturn(statementSpec);
        doReturn(mappedLongQuery).when(statementSpec).query(any(RowMapper.class));
        when(mappedLongQuery.single()).thenReturn(0L);

        repository.acquireAdvisoryLock("user@example.com:RESET_PASSWORD");

        ArgumentCaptor<String> sqlCaptor = ArgumentCaptor.forClass(String.class);
        verify(jdbcClient).sql(sqlCaptor.capture());
        assertThat(sqlCaptor.getValue()).isEqualTo("SELECT pg_advisory_xact_lock(hashtext(:key))");
        verify(statementSpec).param("key", "user@example.com:RESET_PASSWORD");
        verify(mappedLongQuery).single();
    }

    @Test
    void markUsedIfUnused_updatesOnlyUnusedRowAndReturnsAffectedRows() {
        when(jdbcClient.sql(anyString())).thenReturn(statementSpec);
        when(statementSpec.param("id", 7L)).thenReturn(statementSpec);
        when(statementSpec.update()).thenReturn(0);

        int rows = repository.markUsedIfUnused(7L);

        ArgumentCaptor<String> sqlCaptor = ArgumentCaptor.forClass(String.class);
        verify(jdbcClient).sql(sqlCaptor.capture());
        assertThat(sqlCaptor.getValue())
                .isEqualTo("UPDATE user_svc.verification_codes SET used = TRUE WHERE id = :id AND used = FALSE");
        verify(statementSpec).param("id", 7L);
        assertThat(rows).isZero();
    }

    @Test
    void deleteById_deletesReservationRecord() {
        when(jdbcClient.sql(anyString())).thenReturn(statementSpec);
        when(statementSpec.param("id", 9L)).thenReturn(statementSpec);
        when(statementSpec.update()).thenReturn(1);

        int rows = repository.deleteById(9L);

        ArgumentCaptor<String> sqlCaptor = ArgumentCaptor.forClass(String.class);
        verify(jdbcClient).sql(sqlCaptor.capture());
        assertThat(sqlCaptor.getValue()).isEqualTo("DELETE FROM user_svc.verification_codes WHERE id = :id");
        verify(statementSpec).param("id", 9L);
        assertThat(rows).isEqualTo(1);
    }

    @Test
    void findLatestUnusedUnexpired_filtersUnusedAndUnexpired() {
        when(jdbcClient.sql(anyString())).thenReturn(statementSpec);
        when(statementSpec.param(anyString(), any())).thenReturn(statementSpec);
        doReturn(mappedCodeQuery).when(statementSpec).query(any(RowMapper.class));
        when(mappedCodeQuery.optional()).thenReturn(Optional.empty());

        Optional<VerificationCode> result = repository.findLatestUnusedUnexpired("user@example.com", "RESET_PASSWORD");

        ArgumentCaptor<String> sqlCaptor = ArgumentCaptor.forClass(String.class);
        verify(jdbcClient).sql(sqlCaptor.capture());
        assertThat(sqlCaptor.getValue())
                .contains("target = :target AND scene = :scene AND used = FALSE AND expires_at > now()")
                .contains("ORDER BY created_at DESC, id DESC LIMIT 1");
        verify(statementSpec).param("target", "user@example.com");
        verify(statementSpec).param("scene", "RESET_PASSWORD");
        assertThat(result).isEmpty();
    }

    @Test
    void markAllUsed_invalidatesAllUnusedCodesOfSameTargetAndScene() {
        when(jdbcClient.sql(anyString())).thenReturn(statementSpec);
        when(statementSpec.param(anyString(), any())).thenReturn(statementSpec);
        when(statementSpec.update()).thenReturn(3);

        int rows = repository.markAllUsed("user@example.com", "RESET_PASSWORD");

        ArgumentCaptor<String> sqlCaptor = ArgumentCaptor.forClass(String.class);
        verify(jdbcClient).sql(sqlCaptor.capture());
        assertThat(sqlCaptor.getValue())
                .isEqualTo("UPDATE user_svc.verification_codes SET used = TRUE"
                        + " WHERE target = :target AND scene = :scene AND used = FALSE");
        verify(statementSpec).param("target", "user@example.com");
        verify(statementSpec).param("scene", "RESET_PASSWORD");
        assertThat(rows).isEqualTo(3);
    }
}
