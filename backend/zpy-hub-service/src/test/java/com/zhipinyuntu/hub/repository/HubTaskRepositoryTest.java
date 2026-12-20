package com.zhipinyuntu.hub.repository;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentMatchers;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;

import java.sql.ResultSet;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * HubTaskRepository 管理端观测查询单测（Mockito 隔离 JdbcClient / ResultSet）：
 * countByFilter / findByFilter 的动态 WHERE 与参数绑定（status / taskType / biz_id ILIKE 转义）、
 * 排序分页 SQL、行映射（含 output / error_msg 可空）。
 */
@ExtendWith(MockitoExtension.class)
class HubTaskRepositoryTest {

    private static final String SELECT_PREFIX = "SELECT id, task_type, biz_id, status, retry_count, "
            + "error_msg, trace_id, output, created_at, updated_at FROM hub_svc.hub_tasks";

    @Mock
    private JdbcClient jdbcClient;
    @Mock
    private JdbcClient.StatementSpec spec;
    @Mock
    private JdbcClient.MappedQuerySpec<Long> longQuery;
    @Mock
    private JdbcClient.MappedQuerySpec<HubTaskRepository.HubTaskRow> rowQuery;
    @Mock
    private ResultSet rs;

    private HubTaskRepository repository;

    @BeforeEach
    void setUp() {
        repository = new HubTaskRepository(jdbcClient);
    }

    @Test
    void countByFilter_appliesAllFiltersAndBindsParams() {
        when(jdbcClient.sql(argThat((String sql) -> sql.startsWith("SELECT COUNT(*) FROM hub_svc.hub_tasks")
                && sql.contains("WHERE 1 = 1")
                && sql.contains("AND status = :status")
                && sql.contains("AND task_type = :taskType")
                && sql.contains("AND biz_id ILIKE :keyword ESCAPE '\\'")))).thenReturn(spec);
        when(spec.param(anyString(), any())).thenReturn(spec);
        when(spec.query(Long.class)).thenReturn(longQuery);
        when(longQuery.single()).thenReturn(7L);

        long count = repository.countByFilter("FAILED", "MATCH_EVALUATE", "%24%");

        assertThat(count).isEqualTo(7L);
        verify(spec).param("status", "FAILED");
        verify(spec).param("taskType", "MATCH_EVALUATE");
        verify(spec).param("keyword", "%24%");
    }

    @Test
    void countByFilter_noFilters_omitsWhereClausesAndHandlesNullCount() {
        when(jdbcClient.sql("SELECT COUNT(*) FROM hub_svc.hub_tasks WHERE 1 = 1")).thenReturn(spec);
        when(spec.query(Long.class)).thenReturn(longQuery);
        when(longQuery.single()).thenReturn(null);

        long count = repository.countByFilter(null, null, null);

        assertThat(count).isZero();
        verify(spec, never()).param(anyString(), any());
    }

    @Test
    void findByFilter_buildsOrderedPagedQueryAndBindsFilters() {
        HubTaskRepository.HubTaskRow row = new HubTaskRepository.HubTaskRow(
                32L, "MATCH_EVALUATE", "24", "DONE", 0, null, "trace-1", "{\"score\":90}",
                Instant.parse("2026-12-20T17:18:25.669Z"), Instant.parse("2026-12-20T17:18:27.711Z"));
        when(jdbcClient.sql(argThat((String sql) -> sql.startsWith(SELECT_PREFIX)
                && sql.contains("AND status = :status")
                && sql.contains("AND task_type = :taskType")
                && sql.contains("AND biz_id ILIKE :keyword ESCAPE '\\'")
                && sql.endsWith("ORDER BY created_at DESC, id DESC LIMIT :limit OFFSET :offset"))))
                .thenReturn(spec);
        when(spec.param(anyString(), any())).thenReturn(spec);
        when(spec.query(ArgumentMatchers.<RowMapper<HubTaskRepository.HubTaskRow>>any())).thenReturn(rowQuery);
        when(rowQuery.list()).thenReturn(List.of(row));

        List<HubTaskRepository.HubTaskRow> rows =
                repository.findByFilter("DONE", "MATCH_EVALUATE", "%24%", 5, 10L);

        assertThat(rows).containsExactly(row);
        verify(spec).param("limit", 5);
        verify(spec).param("offset", 10L);
        verify(spec).param("status", "DONE");
        verify(spec).param("taskType", "MATCH_EVALUATE");
        verify(spec).param("keyword", "%24%");
    }

    @Test
    void findByFilter_noFilters_nullListBecomesEmpty() {
        when(jdbcClient.sql(argThat((String sql) -> sql.startsWith(SELECT_PREFIX)
                && sql.endsWith("WHERE 1 = 1 ORDER BY created_at DESC, id DESC LIMIT :limit OFFSET :offset"))))
                .thenReturn(spec);
        when(spec.param(anyString(), any())).thenReturn(spec);
        when(spec.query(ArgumentMatchers.<RowMapper<HubTaskRepository.HubTaskRow>>any())).thenReturn(rowQuery);
        when(rowQuery.list()).thenReturn(null);

        List<HubTaskRepository.HubTaskRow> rows = repository.findByFilter(null, null, null, 10, 0L);

        assertThat(rows).isEmpty();
        verify(spec).param("limit", 10);
        verify(spec).param("offset", 0L);
    }

    @Test
    @SuppressWarnings("unchecked")
    void rowMapper_mapsAllColumnsIncludingNullableOutput() throws Exception {
        final RowMapper<HubTaskRepository.HubTaskRow>[] captured = new RowMapper[1];
        when(jdbcClient.sql(anyString())).thenReturn(spec);
        when(spec.param(anyString(), any())).thenReturn(spec);
        when(spec.query(ArgumentMatchers.<RowMapper<HubTaskRepository.HubTaskRow>>any())).thenAnswer(inv -> {
            captured[0] = inv.getArgument(0);
            return rowQuery;
        });
        when(rowQuery.list()).thenReturn(List.of());

        repository.findByFilter(null, null, null, 1, 0L);

        when(rs.getLong("id")).thenReturn(32L);
        when(rs.getString("task_type")).thenReturn("MATCH_EVALUATE");
        when(rs.getString("biz_id")).thenReturn("24");
        when(rs.getString("status")).thenReturn("DONE");
        when(rs.getInt("retry_count")).thenReturn(1);
        when(rs.getString("error_msg")).thenReturn(null);
        when(rs.getString("trace_id")).thenReturn("trace-1");
        when(rs.getString("output")).thenReturn("{\"score\":90}");
        when(rs.getObject("created_at", OffsetDateTime.class))
                .thenReturn(OffsetDateTime.parse("2026-12-20T17:18:25.669Z"));
        when(rs.getObject("updated_at", OffsetDateTime.class))
                .thenReturn(OffsetDateTime.parse("2026-12-20T17:18:27.711Z"));

        HubTaskRepository.HubTaskRow mapped = captured[0].mapRow(rs, 0);

        assertThat(mapped).isEqualTo(new HubTaskRepository.HubTaskRow(
                32L, "MATCH_EVALUATE", "24", "DONE", 1, null, "trace-1", "{\"score\":90}",
                Instant.parse("2026-12-20T17:18:25.669Z"), Instant.parse("2026-12-20T17:18:27.711Z")));
    }
}
