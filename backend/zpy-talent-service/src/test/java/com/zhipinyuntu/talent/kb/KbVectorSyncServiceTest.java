package com.zhipinyuntu.talent.kb;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.zhipinyuntu.talent.kb.client.KbAiClient;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class KbVectorSyncServiceTest {

    @Mock KbRepository repository;
    @Mock KbAiClient aiClient;

    private KbRepository.ItemRow item(long id, String content) {
        return new KbRepository.ItemRow(id, 10L, 100L, "IT-" + id, "STAR_METHOD", "标题" + id,
                null, null, null, null, content, "{}", BigDecimal.ONE, true, "PENDING", 1L);
    }

    @Test
    @SuppressWarnings("unchecked")
    void successfulEmbedMarksSyncedAndSendsCompanyIdAndTruncatedText() {
        String longContent = "内".repeat(2500);
        when(repository.findItems(100L, 10L, true)).thenReturn(List.of(item(1L, longContent)));
        when(aiClient.embed(eq(10L), anyList())).thenReturn(new ObjectMapper().createObjectNode().put("upsertedCount", 1));

        KbVectorSyncService service = new KbVectorSyncService(repository, aiClient);
        Map<String, Object> result = service.syncPackageNow(100L, 10L);

        assertEquals(1, result.get("syncedCount"));
        assertEquals(0, result.get("failedCount"));
        verify(repository).updateItemVectorStatus(eq(100L), eq(10L), eq(List.of(1L)), eq("SYNCED"));
        verify(repository, never()).updateItemVectorStatus(anyLong(), anyLong(), anyList(), eq("FAILED"));

        ArgumentCaptor<List<Map<String, Object>>> captor = ArgumentCaptor.forClass(List.class);
        verify(aiClient).embed(eq(10L), captor.capture());
        Map<String, Object> sent = captor.getValue().get(0);
        assertEquals(100L, sent.get("companyId"));
        assertTrue(((String) sent.get("text")).length() <= 2000);
    }

    @Test
    void networkFailureMarksFailedAndNeverClaimsSynced() {
        when(repository.findItems(100L, 10L, true)).thenReturn(List.of(item(1L, "a")));
        when(aiClient.embed(eq(10L), anyList())).thenThrow(new RuntimeException("Milvus down"));

        KbVectorSyncService service = new KbVectorSyncService(repository, aiClient);
        Map<String, Object> result = service.syncPackageNow(100L, 10L);

        assertEquals(0, result.get("syncedCount"));
        assertEquals(1, result.get("failedCount"));
        assertEquals("FAILED", result.get("vectorStatus"));
        verify(repository).updateItemVectorStatus(100L, 10L, List.of(1L), "FAILED");
        verify(repository, never()).updateItemVectorStatus(anyLong(), anyLong(), anyList(), eq("SYNCED"));
        verify(repository).markDisabledVectorSkipped(100L, 10L);
    }

    @Test
    void insufficientUpsertCountMarksFailedInsteadOfLying() {
        when(repository.findItems(100L, 10L, true)).thenReturn(List.of(item(1L, "a")));
        when(aiClient.embed(eq(10L), anyList())).thenReturn(
                new ObjectMapper().createObjectNode().put("upsertedCount", 0));
        KbVectorSyncService service = new KbVectorSyncService(repository, aiClient);
        service.syncPackageNow(100L, 10L);
        verify(repository).updateItemVectorStatus(100L, 10L, List.of(1L), "FAILED");
    }

    @Test
    void partialBatchFailureRecordsEachBatchTruthfully() {
        List<KbRepository.ItemRow> items = new ArrayList<>();
        for (int i = 1; i <= 65; i++) items.add(item(i, "内容"));
        when(repository.findItems(100L, 10L, true)).thenReturn(items);
        when(aiClient.embed(eq(10L), anyList()))
                .thenReturn(new ObjectMapper().createObjectNode().put("upsertedCount", 64))
                .thenThrow(new RuntimeException("timeout"));

        KbVectorSyncService service = new KbVectorSyncService(repository, aiClient);
        Map<String, Object> result = service.syncPackageNow(100L, 10L);
        assertEquals(64, result.get("syncedCount"));
        assertEquals(1, result.get("failedCount"));
        verify(repository, times(1)).updateItemVectorStatus(eq(100L), eq(10L), anyList(), eq("SYNCED"));
        verify(repository, times(1)).updateItemVectorStatus(eq(100L), eq(10L), anyList(), eq("FAILED"));
    }
}
