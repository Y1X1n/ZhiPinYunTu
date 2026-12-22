package com.zhipinyuntu.hub.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.zhipinyuntu.common.error.BizException;
import com.zhipinyuntu.common.result.PageResult;
import com.zhipinyuntu.hub.dto.HubTaskItem;
import com.zhipinyuntu.hub.repository.HubTaskRepository;
import com.zhipinyuntu.hub.repository.HubTaskRepository.HubTaskRow;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * HubTaskAdminService 单测（Mockito 隔离 HubTaskRepository，真实 ObjectMapper）：
 * status / taskType / keyword 过滤透传、keyword 转义、非法参数 10002、分页归一与 offset、
 * 空结果跳过列表查询、字段映射（output JSONB 解析为 JSON 对象 / null / 解析失败降级 null）。
 */
@ExtendWith(MockitoExtension.class)
class HubTaskAdminServiceTest {

    private static final Instant CREATED_AT = Instant.parse("2026-12-20T17:18:25.669Z");
    private static final Instant UPDATED_AT = Instant.parse("2026-12-20T17:18:27.711Z");

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Mock
    private HubTaskRepository hubTaskRepository;

    private HubTaskAdminService service;

    @BeforeEach
    void setUp() {
        service = new HubTaskAdminService(hubTaskRepository, objectMapper);
    }

    private static HubTaskRow row(long id, String taskType, String bizId, String status, int retryCount,
                                  String errorMsg, String traceId, String outputJson) {
        return new HubTaskRow(id, taskType, bizId, status, retryCount, errorMsg, traceId, outputJson,
                CREATED_AT, UPDATED_AT);
    }

    private static OffsetDateTime at(Instant instant) {
        return OffsetDateTime.ofInstant(instant, ZoneId.systemDefault());
    }

    // ------------------------------------------------------------------ 正常路径

    @Test
    void listTasks_passesFiltersMapsFieldsAndParsesOutput() {
        HubTaskRow done = row(32, "MATCH_EVALUATE", "24", "DONE", 0, null, "trace-1",
                "{\"score\":90,\"reason\":\"技能匹配\"}");
        when(hubTaskRepository.countByFilter("DONE", "MATCH_EVALUATE", "%24%")).thenReturn(12L);
        when(hubTaskRepository.findByFilter("DONE", "MATCH_EVALUATE", "%24%", 5, 10L)).thenReturn(List.of(done));

        PageResult<HubTaskItem> result = service.listTasks("DONE", "MATCH_EVALUATE", " 24 ", 3, 5);

        assertThat(result.total()).isEqualTo(12L);
        assertThat(result.page()).isEqualTo(3);
        assertThat(result.pageSize()).isEqualTo(5);
        assertThat(result.items()).hasSize(1);
        HubTaskItem item = result.items().get(0);
        assertThat(item.id()).isEqualTo(32L);
        assertThat(item.taskType()).isEqualTo("MATCH_EVALUATE");
        assertThat(item.bizId()).isEqualTo("24");
        assertThat(item.status()).isEqualTo("DONE");
        assertThat(item.retryCount()).isZero();
        assertThat(item.errorMsg()).isNull();
        assertThat(item.traceId()).isEqualTo("trace-1");
        JsonNode output = item.output();
        assertThat(output).isNotNull();
        assertThat(output.path("score").asInt()).isEqualTo(90);
        assertThat(output.path("reason").asText()).isEqualTo("技能匹配");
        assertThat(item.createdAt()).isEqualTo(at(CREATED_AT));
        assertThat(item.updatedAt()).isEqualTo(at(UPDATED_AT));
    }

    @Test
    void listTasks_blankFiltersMeanAll() {
        HubTaskRow failed = row(29, "MATCH_EVALUATE", "22", "FAILED", 3, "AI 超时", "trace-2", null);
        when(hubTaskRepository.countByFilter(null, null, null)).thenReturn(1L);
        when(hubTaskRepository.findByFilter(null, null, null, 10, 0L)).thenReturn(List.of(failed));

        PageResult<HubTaskItem> result = service.listTasks("  ", "", "   ", 1, 10);

        assertThat(result.total()).isEqualTo(1L);
        assertThat(result.items()).extracting(HubTaskItem::id).containsExactly(29L);
        assertThat(result.items().get(0).errorMsg()).isEqualTo("AI 超时");
        assertThat(result.items().get(0).retryCount()).isEqualTo(3);
        assertThat(result.items().get(0).output()).isNull();
        verify(hubTaskRepository).countByFilter(null, null, null);
        verify(hubTaskRepository).findByFilter(null, null, null, 10, 0L);
    }

    @Test
    void listTasks_keywordIsTrimmedAndEscaped() {
        when(hubTaskRepository.countByFilter(null, null, "%24\\_\\%\\\\%")).thenReturn(0L);

        PageResult<HubTaskItem> result = service.listTasks(null, null, " 24_%\\ ", 1, 10);

        assertThat(result.total()).isZero();
        verify(hubTaskRepository).countByFilter(null, null, "%24\\_\\%\\\\%");
        verify(hubTaskRepository, never()).findByFilter(any(), any(), any(), anyInt(), anyLong());
    }

    @Test
    void listTasks_invalidStatus_throws10002() {
        assertThatThrownBy(() -> service.listTasks("BANNED", null, null, 1, 10))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(10002));
        assertThatThrownBy(() -> service.listTasks("done", null, null, 1, 10))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(10002));

        verifyNoInteractions(hubTaskRepository);
    }

    @Test
    void listTasks_talentTaskTypes_areSupportedAndPassThrough() {
        assertThat(HubTaskAdminService.TASK_TYPES).contains(
                HubTaskRepository.TASK_TYPE_TALENT_COACH_EVALUATE,
                HubTaskRepository.TASK_TYPE_TALENT_INVENTORY_INSIGHT,
                HubTaskRepository.TASK_TYPE_TALENT_DEV_PLAN);
        assertThat(HubTaskAdminService.TASK_TYPES).hasSize(6);

        for (String taskType : List.of("TALENT_COACH_EVALUATE", "TALENT_INVENTORY_INSIGHT", "TALENT_DEV_PLAN")) {
            when(hubTaskRepository.countByFilter("DONE", taskType, null)).thenReturn(1L);
            when(hubTaskRepository.findByFilter("DONE", taskType, null, 10, 0L))
                    .thenReturn(List.of(row(50, taskType, "1001", "DONE", 0, null, "t", "{\"overallScore\":80}")));

            PageResult<HubTaskItem> result = service.listTasks("DONE", taskType, null, 1, 10);

            assertThat(result.total()).isEqualTo(1L);
            assertThat(result.items().get(0).taskType()).isEqualTo(taskType);
            assertThat(HubTaskAdminService.normalizeTaskType(taskType)).isEqualTo(taskType);
        }
    }

    @Test
    void listTasks_invalidTaskType_throws10002() {
        assertThatThrownBy(() -> service.listTasks(null, "UNKNOWN_TASK", null, 1, 10))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(10002));
        assertThatThrownBy(() -> service.listTasks("DONE", "match_evaluate", null, 1, 10))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(10002));

        verifyNoInteractions(hubTaskRepository);
    }

    @Test
    void listTasks_emptyResult_skipsListQueryAndClampsPagination() {
        when(hubTaskRepository.countByFilter(null, null, "%nothing%")).thenReturn(0L);

        PageResult<HubTaskItem> result = service.listTasks(null, null, "nothing", 0, 500);

        assertThat(result.total()).isZero();
        assertThat(result.page()).isEqualTo(1);
        assertThat(result.pageSize()).isEqualTo(100);
        assertThat(result.items()).isEmpty();
        verify(hubTaskRepository, never()).findByFilter(any(), any(), any(), anyInt(), anyLong());
    }

    @Test
    void listTasks_pageSizeZero_fallsBackToDefaultTen() {
        when(hubTaskRepository.countByFilter(null, null, null)).thenReturn(0L);

        PageResult<HubTaskItem> result = service.listTasks(null, null, null, 4, 0);

        assertThat(result.page()).isEqualTo(4);
        assertThat(result.pageSize()).isEqualTo(10);
    }

    // ------------------------------------------------------------------ 字段映射细节

    @Test
    void toItem_outputNullJsonAndInvalidJson_allMapToNull() {
        HubTaskItem nullOutput = service.toItem(row(1, "INTERVIEW_QUESTIONS", "5", "DONE", 0, null, null, null));
        assertThat(nullOutput.output()).isNull();

        HubTaskItem nullLiteral = service.toItem(
                row(2, "INTERVIEW_QUESTIONS", "5", "DONE", 0, null, null, "null"));
        assertThat(nullLiteral.output()).isNull();

        HubTaskItem invalid = service.toItem(
                row(3, "INTERVIEW_QUESTIONS", "5", "DONE", 0, null, null, "{not-json"));
        assertThat(invalid.output()).isNull();
        assertThat(invalid.status()).isEqualTo("DONE");
    }

    @Test
    void toItem_parsesNestedJsonOutput() {
        HubTaskItem item = service.toItem(row(4, "INTERVIEW_EVALUATE", "5", "DONE", 1, null, "t",
                "{\"overallScore\":34,\"dimensions\":{\"skill\":80},\"tags\":[\"a\",\"b\"]}"));

        assertThat(item.output().path("overallScore").asInt()).isEqualTo(34);
        assertThat(item.output().path("dimensions").path("skill").asInt()).isEqualTo(80);
        assertThat(item.output().path("tags").isArray()).isTrue();
        assertThat(item.retryCount()).isEqualTo(1);
    }

    @Test
    void toLikePattern_trimsEscapesWildcardsAndHandlesBlank() {
        assertThat(HubTaskAdminService.toLikePattern(null)).isNull();
        assertThat(HubTaskAdminService.toLikePattern("   ")).isNull();
        assertThat(HubTaskAdminService.toLikePattern(" 100 ")).isEqualTo("%100%");
        assertThat(HubTaskAdminService.toLikePattern("50%_\\")).isEqualTo("%50\\%\\_\\\\%");
    }
}
