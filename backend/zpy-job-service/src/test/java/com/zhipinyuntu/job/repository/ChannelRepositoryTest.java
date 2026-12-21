package com.zhipinyuntu.job.repository;

import com.zhipinyuntu.job.dto.ChannelEvent;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentMatchers;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;

import java.sql.ResultSet;
import java.time.OffsetDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * ChannelRepository.listEventsPage 单测（Mockito 隔离 JdbcClient / ResultSet）：
 * 数据库侧 UNION ALL 合并两表 + ORDER BY created_at DESC, id DESC + LIMIT/OFFSET 参数绑定、
 * 行映射（DELIVERY：detail=error / http_status 可空；CALLBACK：status/http_status 为空、detail=external_ref）。
 */
@ExtendWith(MockitoExtension.class)
class ChannelRepositoryTest {

    @Mock
    private JdbcClient jdbcClient;
    @Mock
    private JdbcClient.StatementSpec spec;
    @Mock
    private JdbcClient.MappedQuerySpec<ChannelEvent> eventQuery;
    @Mock
    private ResultSet rs;

    private ChannelRepository repository;

    @BeforeEach
    void setUp() {
        repository = new ChannelRepository(jdbcClient);
    }

    private void stubQuery() {
        when(jdbcClient.sql(argThat((String sql) -> sql.contains("UNION ALL")
                && sql.contains("FROM job_svc.dist_deliveries")
                && sql.contains("FROM job_svc.dist_callbacks")
                && sql.contains("WHERE channel_id = :channelId")
                && sql.contains("ORDER BY created_at DESC, id DESC")
                && sql.contains("LIMIT :limit OFFSET :offset")))).thenReturn(spec);
        when(spec.param(anyString(), any())).thenReturn(spec);
        when(spec.query(ArgumentMatchers.<RowMapper<ChannelEvent>>any())).thenReturn(eventQuery);
    }

    @Test
    void listEventsPage_bindsChannelIdLimitOffsetAndUsesDatabaseSideUnionPaging() {
        stubQuery();
        when(eventQuery.list()).thenReturn(List.of());

        repository.listEventsPage(7L, 20, 400L);

        verify(spec).param("channelId", 7L);
        verify(spec).param("limit", 20);
        verify(spec).param("offset", 400L);
    }

    @Test
    @SuppressWarnings("unchecked")
    void rowMapper_mapsDeliveryAndCallbackRows() throws Exception {
        final RowMapper<ChannelEvent>[] captured = new RowMapper[1];
        when(jdbcClient.sql(anyString())).thenReturn(spec);
        when(spec.param(anyString(), any())).thenReturn(spec);
        when(spec.query(ArgumentMatchers.<RowMapper<ChannelEvent>>any())).thenAnswer(inv -> {
            captured[0] = inv.getArgument(0);
            return eventQuery;
        });
        when(eventQuery.list()).thenReturn(List.of());

        repository.listEventsPage(7L, 10, 0L);

        OffsetDateTime created = OffsetDateTime.parse("2026-12-21T10:00:00+08:00");
        when(rs.getString("kind")).thenReturn("DELIVERY");
        when(rs.getLong("id")).thenReturn(11L);
        when(rs.getString("event")).thenReturn("PUBLISH");
        when(rs.getLong("job_id")).thenReturn(1001L);
        when(rs.getString("status")).thenReturn("FAILED");
        when(rs.getObject("http_status", Integer.class)).thenReturn(null);
        when(rs.getString("detail")).thenReturn("HTTP 500");
        when(rs.getObject("created_at", OffsetDateTime.class)).thenReturn(created);
        ChannelEvent delivery = captured[0].mapRow(rs, 0);

        assertThat(delivery.kind()).isEqualTo(ChannelEvent.KIND_DELIVERY);
        assertThat(delivery.id()).isEqualTo(11L);
        assertThat(delivery.event()).isEqualTo("PUBLISH");
        assertThat(delivery.jobId()).isEqualTo(1001L);
        assertThat(delivery.status()).isEqualTo("FAILED");
        assertThat(delivery.httpStatus()).isNull();
        assertThat(delivery.detail()).isEqualTo("HTTP 500");
        assertThat(delivery.createdAt().toInstant()).isEqualTo(created.toInstant());

        when(rs.getString("kind")).thenReturn("CALLBACK");
        when(rs.getLong("id")).thenReturn(9L);
        when(rs.getString("event")).thenReturn("VIEW");
        when(rs.getLong("job_id")).thenReturn(1002L);
        when(rs.getString("status")).thenReturn(null);
        when(rs.getObject("http_status", Integer.class)).thenReturn(null);
        when(rs.getString("detail")).thenReturn("ref-9");
        ChannelEvent callback = captured[0].mapRow(rs, 1);

        assertThat(callback.kind()).isEqualTo(ChannelEvent.KIND_CALLBACK);
        assertThat(callback.id()).isEqualTo(9L);
        assertThat(callback.event()).isEqualTo("VIEW");
        assertThat(callback.jobId()).isEqualTo(1002L);
        assertThat(callback.status()).isNull();
        assertThat(callback.httpStatus()).isNull();
        assertThat(callback.detail()).isEqualTo("ref-9");
        assertThat(callback.createdAt().toInstant()).isEqualTo(created.toInstant());
    }
}
