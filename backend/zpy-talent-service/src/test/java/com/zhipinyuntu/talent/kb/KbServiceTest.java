package com.zhipinyuntu.talent.kb;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.zhipinyuntu.common.error.BizException;
import com.zhipinyuntu.talent.audit.TalentAuditService;
import com.zhipinyuntu.talent.auth.TalentAccessGuard;
import com.zhipinyuntu.talent.auth.TalentContext;
import com.zhipinyuntu.talent.auth.TalentPermissionCatalog;
import com.zhipinyuntu.talent.kb.client.KbAiClient;
import com.zhipinyuntu.talent.rulecfg.DefaultRuleConfigs;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class KbServiceTest {

    @Mock KbRepository repository;
    @Mock TalentAccessGuard guard;
    @Mock TalentAuditService auditService;
    @Mock KbPublishValidator validator;
    @Mock KbVectorSyncService vectorSyncService;
    @Mock KbAiClient aiClient;
    KbService service;

    @BeforeEach
    void setup() {
        service = new KbService(repository, guard, auditService, validator, vectorSyncService,
                aiClient, new ObjectMapper());
    }

    private void ctx(boolean manage, boolean publish) {
        Set<String> perms = new java.util.HashSet<>(Set.of("kb:view"));
        if (manage) perms.add("kb:manage");
        if (publish) perms.add("kb:publish");
        lenient().when(guard.require(anyString())).thenAnswer(inv -> {
            String p = inv.getArgument(0);
            if (!perms.contains(p)) throw new BizException(com.zhipinyuntu.common.error.CommonErrorCode.FORBIDDEN);
            return new TalentContext(9L, 100L, Set.of("HR_MANAGER"), perms, true, List.of(), null);
        });
    }

    private KbRepository.PackageRow pkg(long id, String status, boolean isDefault, long version) {
        return new KbRepository.PackageRow(id, 100L, (int) id, "包" + id, status, null, isDefault,
                "备注", version, 9L, status.equals("PUBLISHED") ? 9L : null,
                status.equals("PUBLISHED") ? "2026-01-01T00:00:00Z" : null, 1L);
    }

    private KbRepository.ItemRow item(long id, long packageId, String code, String type, String title, String content) {
        return new KbRepository.ItemRow(id, packageId, 100L, code, type, title, null, null, null, "COVERAGE",
                content, "{}", BigDecimal.ONE, true, "PENDING", 10L + id);
    }

    @Test
    void ordinaryUserListPackagesForcedToPublishedOnly() {
        ctx(false, false);
        when(repository.countPackages(100L, "PUBLISHED")).thenReturn(1L);
        when(repository.findPackages(100L, "PUBLISHED", 0, 10)).thenReturn(List.of(pkg(1L, "PUBLISHED", true, 0L)));
        var page = service.listPackages("DRAFT", 1, 10);
        assertEquals("PUBLISHED", page.items().get(0).get("status"));
        verify(repository).findPackages(100L, "PUBLISHED", 0, 10);
    }

    @Test
    void draftDetailRequiresKbManageOtherwise20003() {
        ctx(false, false);
        when(repository.findPackage(100L, 5L, false)).thenReturn(Optional.of(pkg(5L, "DRAFT", false, 0L)));
        BizException ex = assertThrows(BizException.class, () -> service.getPackage(5L));
        assertEquals(20003, ex.getCode());
    }

    @Test
    void createPackageFromSourceDeepCopiesItemsAndIncrementsVersion() {
        ctx(true, false);
        when(repository.findPackage(100L, 3L, false)).thenReturn(Optional.of(pkg(3L, "PUBLISHED", true, 2L)));
        when(repository.nextPackageVersion(100L)).thenReturn(4);
        when(repository.insertPackage(100L, 4, "新包", "r", 3L, 9L)).thenReturn(8L);
        when(repository.findPackage(100L, 8L, false)).thenReturn(Optional.of(pkg(8L, "DRAFT", false, 0L)));

        Map<String, Object> result = service.createPackage(Map.of("name", "新包", "fromPackageId", 3L, "remark", "r"));
        assertEquals("DRAFT", result.get("status"));
        verify(repository).copyItems(100L, 3L, 8L);
        verify(auditService).record(eq(100L), eq("KB_PACKAGE_CREATE"), anyString(), eq("8"), anyString());
    }

    @Test
    void publishedPackageBasicUpdateRejected43010() {
        ctx(true, false);
        when(repository.findPackage(100L, 5L, true)).thenReturn(Optional.of(pkg(5L, "PUBLISHED", true, 2L)));
        BizException ex = assertThrows(BizException.class,
                () -> service.updatePackage(5L, Map.of("name", "改", "version", 2L)));
        assertEquals(43010, ex.getCode());
    }

    @Test
    void createItemDuplicateCodeThrows43101AndInvalidStructure43102() {
        ctx(true, false);
        when(repository.findPackage(100L, 5L, true)).thenReturn(Optional.of(pkg(5L, "DRAFT", false, 0L)));
        when(repository.existsItemCode(5L, "DUP", null)).thenReturn(true);
        BizException dup = assertThrows(BizException.class, () -> service.createItem(5L, Map.of(
                "itemCode", "DUP", "kbType", "STAR_METHOD", "title", "t", "content", "c")));
        assertEquals(43101, dup.getCode());

        BizException invalid = assertThrows(BizException.class, () -> service.createItem(5L, Map.of(
                "itemCode", "M1", "kbType", "DEV_MEASURE", "title", "t", "content", "c",
                "structured", Map.of("actionType", "NOT_VALID"))));
        assertEquals(43102, invalid.getCode());
    }

    @Test
    void updateItemVersionMismatchThrows40004AndPublishedItemReadOnly() {
        ctx(true, false);
        when(repository.findItem(100L, 11L, false)).thenReturn(Optional.of(item(11L, 5L, "S1", "STAR_METHOD", "t", "c")));
        when(repository.findPackage(100L, 5L, true)).thenReturn(Optional.of(pkg(5L, "DRAFT", false, 0L)));
        when(repository.findItem(100L, 11L, true)).thenReturn(Optional.of(item(11L, 5L, "S1", "STAR_METHOD", "t", "c")));
        BizException ex = assertThrows(BizException.class,
                () -> service.updateItem(11L, Map.of("title", "新标题", "version", 999L)));
        assertEquals(40004, ex.getCode());

        when(repository.findPackage(100L, 5L, true)).thenReturn(Optional.of(pkg(5L, "PUBLISHED", true, 0L)));
        BizException state = assertThrows(BizException.class,
                () -> service.updateItem(11L, Map.of("title", "新标题")));
        assertEquals(43010, state.getCode());
    }

    @Test
    void publishInvalidThrows43011WithAllReasonsInMessage() {
        ctx(true, true);
        when(repository.findPackage(100L, 5L, true)).thenReturn(Optional.of(pkg(5L, "DRAFT", false, 0L)));
        when(repository.findItems(100L, 5L, false)).thenReturn(List.of());
        when(repository.findActiveRule(100L, "COACH_SCORE")).thenReturn(Optional.of(
                ruleRow(1L, "COACH_SCORE", "PUBLISHED", true, 0L)));
        when(validator.validate(anyList(), any())).thenReturn(List.of("缺少 COMPETENCY", "STAR 正则错误 ["));

        BizException ex = assertThrows(BizException.class, () -> service.publishPackage(5L, Map.of("isDefault", true)));
        assertEquals(43011, ex.getCode());
        assertTrue(ex.getMessage().contains("缺少 COMPETENCY"));
        assertTrue(ex.getMessage().contains("STAR 正则错误 ["));
        verify(repository, never()).publishPackage(anyLong(), anyLong(), anyBoolean(), anyLong());
        verifyNoInteractions(vectorSyncService);
    }

    @Test
    void publishSuccessClearsDefaultsPublishesSyncsAfterCommitAndAudits() {
        ctx(true, true);
        KbRepository.PackageRow draft = pkg(5L, "DRAFT", false, 0L);
        KbRepository.PackageRow published = pkg(5L, "PUBLISHED", true, 1L);
        when(repository.findPackage(100L, 5L, true)).thenReturn(Optional.of(draft));
        when(repository.findPackage(100L, 5L, false)).thenReturn(Optional.of(published));
        when(repository.findItems(100L, 5L, false)).thenReturn(List.of(item(1L, 5L, "C1", "COMPETENCY", "t", "c")));
        when(repository.findActiveRule(100L, "COACH_SCORE")).thenReturn(Optional.of(
                ruleRow(1L, "COACH_SCORE", "PUBLISHED", true, 0L)));
        when(validator.validate(anyList(), any())).thenReturn(List.of());
        when(repository.publishPackage(100L, 5L, true, 9L)).thenReturn(1);

        Map<String, Object> result = service.publishPackage(5L, Map.of("isDefault", true));
        assertEquals("PUBLISHED", result.get("status"));
        assertEquals(true, result.get("isDefault"));
        verify(repository).clearOtherDefaults(100L, 5L);
        verify(vectorSyncService).syncAfterCommit(100L, 5L);
        verify(auditService).record(eq(100L), eq("KB_PACKAGE_PUBLISH"), anyString(), eq("5"), anyString());
    }

    @Test
    void defaultPackageCannotBeArchived43010() {
        ctx(true, true);
        when(repository.findPackage(100L, 5L, true)).thenReturn(Optional.of(pkg(5L, "PUBLISHED", true, 3L)));
        BizException ex = assertThrows(BizException.class,
                () -> service.archivePackage(5L, Map.of("version", 3L)));
        assertEquals(43010, ex.getCode());
        assertTrue(ex.getMessage().contains("默认知识包"));
    }

    @Test
    void nonDefaultPublishedPackageArchiveSucceedsWithVersionCas() {
        ctx(true, true);
        when(repository.findPackage(100L, 5L, true)).thenReturn(Optional.of(pkg(5L, "PUBLISHED", false, 3L)));
        when(repository.findPackage(100L, 5L, false)).thenReturn(Optional.of(pkg(5L, "ARCHIVED", false, 4L)));
        when(repository.archivePackage(100L, 5L, 3L)).thenReturn(1);
        assertEquals("ARCHIVED", service.archivePackage(5L, Map.of("version", 3L)).get("status"));
    }

    @Test
    void diffComputesAddedRemovedAndModifiedFields() {
        ctx(false, false);
        when(repository.findPackage(100L, 2L, false)).thenReturn(Optional.of(pkg(2L, "PUBLISHED", true, 1L)));
        when(repository.findPackage(100L, 1L, false)).thenReturn(Optional.of(pkg(1L, "PUBLISHED", false, 1L)));
        KbRepository.ItemRow a1 = item(1L, 2L, "SAME", "STAR_METHOD", "旧标题", "正文");
        KbRepository.ItemRow a2 = item(2L, 2L, "NEW", "STAR_METHOD", "新增", "正文");
        KbRepository.ItemRow b1 = new KbRepository.ItemRow(9L, 1L, 100L, "SAME", "STAR_METHOD", "新标题",
                null, null, null, "COVERAGE", "正文", "{}", BigDecimal.ONE, true, "SYNCED", 9L);
        KbRepository.ItemRow b2 = item(8L, 1L, "DEL", "STAR_METHOD", "删除", "正文");
        when(repository.findItems(100L, 2L, false)).thenReturn(List.of(a1, a2));
        when(repository.findItems(100L, 1L, false)).thenReturn(List.of(b1, b2));

        Map<String, Object> result = service.diff(2L, 1L);
        assertEquals(1, result.get("addedCount"));
        assertEquals(1, result.get("removedCount"));
        assertEquals(1, result.get("modifiedCount"));
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> mods = (List<Map<String, Object>>) result.get("modifiedItems");
        assertEquals(List.of("title"), mods.get(0).get("fields"));
    }

    @Test
    void draftPreviewSearchUsesPgLexicalAndNeverCallsAi() {
        ctx(true, false);
        when(repository.findPackage(100L, 5L, false)).thenReturn(Optional.of(pkg(5L, "DRAFT", false, 0L)));
        when(repository.findItems(100L, 5L, true)).thenReturn(List.of(
                item(1L, 5L, "S1", "STAR_METHOD", "尽调追问", "尽职调查财务核查方法"),
                item(2L, 5L, "S2", "ANCHOR", "估值锚点", "模型估值行为锚点")));
        Map<String, Object> result = service.previewSearch(5L, Map.of("queryText", "尽调"));
        assertEquals("PG_DRAFT_LEXICAL", result.get("retrievalMode"));
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> items = (List<Map<String, Object>>) result.get("items");
        assertFalse(items.isEmpty());
        assertEquals("PG_DRAFT_LEXICAL", items.get(0).get("source"));
        verifyNoInteractions(aiClient);
    }

    @Test
    void publishedPreviewUsesVectorWhenAiReturnsVectorAndMarksSource() throws Exception {
        ctx(true, false);
        when(repository.findPackage(100L, 5L, false)).thenReturn(Optional.of(pkg(5L, "PUBLISHED", true, 1L)));
        when(repository.findItems(100L, 5L, true)).thenReturn(List.of(item(1L, 5L, "A1", "ANCHOR", "锚点", "内容")));
        JsonNodeHolder holder = new JsonNodeHolder();
        when(aiClient.search(eq(100L), eq(5L), eq("锚点"), anyList(), isNull(), eq(5)))
                .thenReturn(holder.vectorResult(1L));

        Map<String, Object> result = service.previewSearch(5L, Map.of("queryText", "锚点"));
        assertEquals("VECTOR", result.get("retrievalMode"));
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> items = (List<Map<String, Object>>) result.get("items");
        assertEquals("VECTOR", items.get(0).get("source"));
    }

    @Test
    void publishedPreviewFallsBackToPgAndMarksDbFallbackWhenAiNeedsFallbackOrThrows() {
        ctx(true, false);
        when(repository.findPackage(100L, 5L, false)).thenReturn(Optional.of(pkg(5L, "PUBLISHED", true, 1L)));
        when(repository.findItems(100L, 5L, true)).thenReturn(List.of(item(1L, 5L, "A1", "ANCHOR", "财务核查锚点", "尽调内容")));
        when(aiClient.search(eq(100L), eq(5L), anyString(), anyList(), any(), anyInt()))
                .thenThrow(new RuntimeException("AI timeout"))
                .thenReturn(new ObjectMapper().createObjectNode().put("retrievalMode", "DB_FALLBACK_NEEDED"));

        Map<String, Object> first = service.previewSearch(5L, Map.of("queryText", "财务核查"));
        assertEquals("DB_FALLBACK", first.get("retrievalMode"));
        Map<String, Object> second = service.previewSearch(5L, Map.of("queryText", "财务核查"));
        assertEquals("DB_FALLBACK", second.get("retrievalMode"));
    }

    @Test
    void importTextCreatesStructuredFillPlaceholdersAndCountsSkippedDuplicates() throws Exception {
        ObjectMapper om = new ObjectMapper();
        service = new KbService(repository, guard, auditService, validator, vectorSyncService, aiClient, om);
        ctx(true, false);
        when(repository.findPackage(100L, 5L, true)).thenReturn(Optional.of(pkg(5L, "DRAFT", false, 0L)));
        when(repository.existsItemCode(eq(5L), anyString(), isNull())).thenReturn(false);
        when(repository.insertItem(eq(100L), eq(5L), any())).thenReturn(101L, 102L);

        Map<String, Object> result = service.importText(5L, Map.of("kbType", "STAR_METHOD",
                "markdownText", "## 背景追问\n内容一\n## 背景追问\n内容二\n## 行动追问\n内容三"));
        assertEquals(2, result.get("createdCount"));
        assertEquals(1, result.get("skippedCount"));
        ArgumentCaptor<KbRepository.ItemFields> captor = ArgumentCaptor.forClass(KbRepository.ItemFields.class);
        verify(repository, times(2)).insertItem(eq(100L), eq(5L), captor.capture());
        Map<String, Object> structured = om.readValue(captor.getValue().structuredJson(), Map.class);
        assertEquals(true, structured.get("needsStructuredFill"));
    }

    private KbRepository.RuleRow ruleRow(long id, String ruleSet, String status, boolean active, long version) {
        try {
            return new KbRepository.RuleRow(id, 100L, ruleSet, 1, new ObjectMapper()
                    .writeValueAsString(DefaultRuleConfigs.coachScore()), status, active, 9L, 9L,
                    "2026-01-01T00:00:00Z", version);
        } catch (Exception ex) {
            throw new RuntimeException(ex);
        }
    }

    private static final class JsonNodeHolder {
        com.fasterxml.jackson.databind.JsonNode vectorResult(long id) {
            ObjectMapper om = new ObjectMapper();
            var root = om.createObjectNode().put("retrievalMode", "VECTOR");
            var arr = root.putArray("items");
            arr.addObject().put("itemId", id).put("itemCode", "A1").put("kbType", "ANCHOR")
                    .put("title", "锚点").put("snippet", "内容").put("score", 0.91);
            return root;
        }
    }
}
