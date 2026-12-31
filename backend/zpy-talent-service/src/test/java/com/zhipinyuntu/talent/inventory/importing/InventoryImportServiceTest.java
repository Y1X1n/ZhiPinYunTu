package com.zhipinyuntu.talent.inventory.importing;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.zhipinyuntu.common.error.BizException;
import com.zhipinyuntu.common.error.CommonErrorCode;
import com.zhipinyuntu.common.result.PageResult;
import com.zhipinyuntu.common.storage.S3StorageClient;
import com.zhipinyuntu.talent.audit.TalentAuditService;
import com.zhipinyuntu.talent.auth.TalentAccessGuard;
import com.zhipinyuntu.talent.auth.TalentContext;
import com.zhipinyuntu.talent.auth.TalentPermissionCatalog;
import com.zhipinyuntu.talent.inventory.core.model.IssueDraft;
import com.zhipinyuntu.talent.inventory.core.model.LevelInfo;
import com.zhipinyuntu.talent.inventory.core.model.OrgInfo;
import com.zhipinyuntu.talent.inventory.core.model.PositionInfo;
import com.zhipinyuntu.talent.inventory.core.model.RawRowRecord;
import com.zhipinyuntu.talent.inventory.core.model.RuleSettings;
import com.zhipinyuntu.talent.inventory.core.parser.InventoryParseException;
import com.zhipinyuntu.talent.inventory.core.parser.InventoryParser;
import com.zhipinyuntu.talent.inventory.core.parser.ParsedWorkbook;
import com.zhipinyuntu.talent.inventory.core.parser.SampleWorkbookFactory;
import com.zhipinyuntu.talent.inventory.core.rule.InventoryRuleEngine;
import com.zhipinyuntu.talent.inventory.core.rule.RuleEvalResult;
import com.zhipinyuntu.talent.inventory.core.stats.InventoryStatsCalculator;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionStatus;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anySet;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class InventoryImportServiceTest {

    @Mock
    private InventoryImportRepository repo;
    @Mock
    private InventoryParser parser;
    @Mock
    private InventoryRuleEngine ruleEngine;
    @Mock
    private InventoryStatsCalculator statsCalculator;
    @Mock
    private TalentAccessGuard guard;
    @Mock
    private TalentAuditService auditService;
    @Mock
    private PlatformTransactionManager txManager;
    @Mock
    private TransactionStatus txStatus;
    @Mock
    private S3StorageClient s3;
    @Mock
    private ObjectProvider<S3StorageClient> s3Provider;
    @Mock
    private ObjectProvider<StringRedisTemplate> redisProvider;

    private final SampleWorkbookFactory sampleFactory = new SampleWorkbookFactory();
    private final ObjectMapper objectMapper = new ObjectMapper();
    private InventoryImportService service;

    @BeforeEach
    void setUp() {
        when(txManager.getTransaction(any())).thenReturn(txStatus);
        when(s3Provider.getIfAvailable()).thenReturn(s3);
        when(redisProvider.getIfAvailable()).thenReturn(null);

        service = new InventoryImportService(repo, parser, sampleFactory, ruleEngine, statsCalculator,
                guard, auditService, txManager, s3Provider, redisProvider, objectMapper);

        lenient().when(repo.loadOrgs(anyLong())).thenReturn(List.of(
                new OrgInfo(1L, "IB", "投行部", null),
                new OrgInfo(2L, "RS", "研究部", null)
        ));
        lenient().when(repo.loadPositions(anyLong())).thenReturn(List.of(
                new PositionInfo(11L, "IB-EXEC", "投行承做岗", 1L, "投行", true, 2)
        ));
        lenient().when(repo.loadLevels(anyLong())).thenReturn(List.of(
                new LevelInfo("投行", "P1", "P1 初级", 1)
        ));
        lenient().when(repo.findRuleConfigJson(anyLong())).thenReturn("{}");
        lenient().when(ruleEngine.evaluate(anyList(), any(), anyMap()))
                .thenReturn(new RuleEvalResult(List.of(),
                        Map.of("blockerCount", 0L, "warningCount", 0L, "infoCount", 0L, "totalIssues", 0L), "hash-1"));
        lenient().when(ruleEngine.findOutOfScopeOrgRowIndices(anyList(), anySet())).thenReturn(Map.of());
        lenient().when(statsCalculator.computeStats(anyString(), anyList(), anyList(), any()))
                .thenAnswer(inv -> {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("mode", inv.getArgument(0));
                    m.put("headcount", 0);
                    m.put("succession", Map.of("summary", Map.of("keyPositionCount", 0), "rows", List.of()));
                    return m;
                });
        lenient().when(repo.insertStagingRows(anyLong(), anyInt(), anyList())).thenAnswer(inv -> {
            List<?> list = inv.getArgument(2);
            List<Long> ids = new ArrayList<>();
            for (int i = 0; i < list.size(); i++) {
                ids.add(1000L + i);
            }
            return ids;
        });
        lenient().when(repo.insertFile(anyLong(), anyLong(), anyInt(), anyString(), any(), anyString(), anyString(),
                anyString(), anyLong(), any(), anyString(), anyString(), anyString(), anyLong())).thenReturn(555L);
        lenient().when(repo.updateBatchAfterImport(anyLong(), anyLong(), anyInt(), anyString(), anyString(), anyString(), anyString()))
                .thenReturn(1);
        lenient().when(repo.updateBatchAfterValidate(anyLong(), anyLong(), anyString(), anyString(), anyString()))
                .thenReturn(1);
        lenient().when(repo.touchBatchVersion(anyLong(), anyLong())).thenReturn(1);
    }

    private TalentContext allCtx() {
        return new TalentContext(99L, 10L, Set.of("HR_MANAGER"), Set.of(), true, List.of(), null);
    }

    private TalentContext deptCtx(List<Long> orgIds) {
        return new TalentContext(88L, 10L, Set.of("BIZ_MANAGER"), Set.of(), false, orgIds, null);
    }

    private Map<String, Object> batchRow(String status, int rev, long version, Long scopeOrgId) {
        Map<String, Object> m = new HashMap<>();
        m.put("id", 42L);
        m.put("batchNo", "INV-20261201-1234");
        m.put("title", "测试批次");
        m.put("periodLabel", "2026Q4");
        m.put("status", status);
        m.put("currentRevision", rev);
        m.put("version", version);
        m.put("scopeOrgId", scopeOrgId);
        m.put("activeRuleConfigId", 7L);
        m.put("kbPackageId", 5L);
        return m;
    }

    private RawRowRecord empRow(String empNo, String orgCode, int rowIndex) {
        Map<String, Object> parsed = new HashMap<>();
        parsed.put("employee_no", empNo);
        parsed.put("org_code", orgCode);
        parsed.put("position_code", "IB-EXEC");
        parsed.put("job_level", "P1");
        parsed.put("performance_rating", "A");
        parsed.put("potential_level", "MEDIUM");
        Map<String, String> raw = new HashMap<>();
        raw.put("employee_no", empNo);
        raw.put("org_code", orgCode);
        return new RawRowRecord("EMPLOYEE", "员工底表", rowIndex, empNo, raw, parsed);
    }

    private ParsedWorkbook workbook(List<RawRowRecord> rows) {
        Map<String, Integer> counts = new HashMap<>();
        for (RawRowRecord r : rows) {
            counts.merge(r.entityType(), 1, Integer::sum);
        }
        return new ParsedWorkbook(rows, counts, List.of(), 0, "UTF-8", "hash");
    }

    private IssueDraft draft(String code, String sev, String bizKey, String rowKey) {
        return new IssueDraft(code, sev, "FORMAT", "EMPLOYEE", "员工底表", 2, bizKey, "IB",
                "employee_no", rowKey, "期望合法", null, null, "测试问题 " + rowKey);
    }

    // ------------------------------------------------------------------

    @Test
    void listBatchesDelegatesWithGuardedContext() {
        TalentContext ctx = deptCtx(List.of(1L, 2L));
        when(guard.require(TalentPermissionCatalog.INV_VIEW)).thenReturn(ctx);
        PageResult<Map<String, Object>> expected = PageResult.of(0, 1, 20, List.of());
        when(repo.findBatchPage(eq(10L), eq(ctx), eq("DRAFT_IMPORT"), eq("投行"), eq(1), eq(20))).thenReturn(expected);

        PageResult<Map<String, Object>> got = service.listBatches("DRAFT_IMPORT", "投行", 1, 20);
        assertEquals(expected, got);
        verify(repo).findBatchPage(10L, ctx, "DRAFT_IMPORT", "投行", 1, 20);
    }

    @Test
    void createBatchCompanyScopeForbiddenForBizManager() {
        when(guard.require(TalentPermissionCatalog.INV_IMPORT)).thenReturn(deptCtx(List.of(1L)));
        BizException ex = assertThrows(BizException.class,
                () -> service.createBatch(Map.of("title", "全公司盘点", "scopeMode", "COMPANY")));
        assertEquals(20003, ex.getCode());
        verify(repo, never()).insertBatch(anyLong(), anyString(), anyString(), any(), anyString(), anyLong(), anyLong(), anyLong());
    }

    @Test
    void createBatchDeptOutOfScopeThrows20003() {
        when(guard.require(TalentPermissionCatalog.INV_IMPORT)).thenReturn(deptCtx(List.of(1L)));
        Map<String, Object> body = new HashMap<>();
        body.put("title", "跨部门批次");
        body.put("scopeMode", "DEPT");
        body.put("scopeOrgId", 99L);
        BizException ex = assertThrows(BizException.class, () -> service.createBatch(body));
        assertEquals(20003, ex.getCode());
    }

    @Test
    void createBatchMissingActiveRuleConfigThrows43012() {
        when(guard.require(TalentPermissionCatalog.INV_IMPORT)).thenReturn(allCtx());
        when(repo.findDefaultPublishedKbId(10L)).thenReturn(5L);
        when(repo.findActiveRuleConfig(10L)).thenReturn(null);
        BizException ex = assertThrows(BizException.class,
                () -> service.createBatch(Map.of("title", "盘点", "scopeMode", "COMPANY")));
        assertEquals(43012, ex.getCode());
    }

    @Test
    void createBatchDraftWithoutSampleSucceedsAndAudits() {
        when(guard.require(TalentPermissionCatalog.INV_IMPORT)).thenReturn(allCtx());
        when(repo.findDefaultPublishedKbId(10L)).thenReturn(5L);
        when(repo.findActiveRuleConfig(10L)).thenReturn(Map.of("id", 7L));
        when(repo.batchNoExists(eq(10L), anyString())).thenReturn(false);
        when(repo.insertBatch(eq(10L), anyString(), eq("年度盘点"), isNull(), eq("2026Q4"), eq(5L), eq(7L), eq(99L)))
                .thenReturn(42L);
        Map<String, Object> saved = batchRow("DRAFT_IMPORT", 0, 0L, null);
        when(repo.findBatch(10L, 42L)).thenReturn(saved);

        Map<String, Object> result = service.createBatch(Map.of("title", "年度盘点", "periodLabel", "2026Q4"));
        assertEquals("DRAFT_IMPORT", result.get("status"));
        verify(repo).insertBatch(eq(10L), org.mockito.ArgumentMatchers.matches("INV-\\d{8}-\\d{4}"),
                eq("年度盘点"), isNull(), eq("2026Q4"), eq(5L), eq(7L), eq(99L));
        verify(auditService).record(eq(10L), eq(99L), eq("USER"), eq("INV_BATCH_CREATE"), eq("INVENTORY_BATCH"),
                eq("42"), anyString(), anyMap());
        verify(s3, never()).put(anyString(), any(), anyString());
        verify(txManager).commit(txStatus);
    }

    private static <T> T isNull() {
        return org.mockito.ArgumentMatchers.isNull();
    }

    @Test
    void createBatchWithSampleCodeImportsSampleBeforeReturning() {
        when(guard.require(TalentPermissionCatalog.INV_IMPORT)).thenReturn(allCtx());
        when(repo.findDefaultPublishedKbId(10L)).thenReturn(5L);
        when(repo.findActiveRuleConfig(10L)).thenReturn(Map.of("id", 7L));
        when(repo.batchNoExists(eq(10L), anyString())).thenReturn(false);
        when(repo.insertBatch(anyLong(), anyString(), anyString(), any(), anyString(), anyLong(), anyLong(), anyLong()))
                .thenReturn(42L);
        Map<String, Object> draftBatch = batchRow("DRAFT_IMPORT", 0, 0L, null);
        Map<String, Object> importedBatch = batchRow("DATA_CHECKED", 1, 1L, null);
        when(repo.findBatch(10L, 42L)).thenReturn(draftBatch, importedBatch);
        Map<String, Object> lockRow = batchRow("DRAFT_IMPORT", 0, 0L, null);
        when(repo.lockBatch(10L, 42L)).thenReturn(lockRow);
        when(parser.parse(eq("NORMAL_SEED.xlsx"), any(byte[].class)))
                .thenReturn(workbook(List.of(empRow("E001", "IB", 2))));

        Map<String, Object> result = service.createBatch(Map.of("title", "样包批次", "samplePackageCode", "NORMAL_SEED"));
        assertEquals("DATA_CHECKED", result.get("status"));
        assertEquals(1, result.get("currentRevision"));
        verify(repo, times(6)).ensureSampleOrg(eq(10L), anyString(), anyString(), eq(1));
        verify(repo, times(8)).ensureSamplePosition(eq(10L), anyString(), anyString(), anyString(), anyString(),
                org.mockito.ArgumentMatchers.anyBoolean(), anyInt());
        verify(s3, times(1)).put(anyString(), any(byte[].class), eq(InventoryImportService.XLSX_MIME));
    }

    @Test
    void importUnknownSampleCodeThrows45002() {
        when(guard.require(TalentPermissionCatalog.INV_IMPORT)).thenReturn(allCtx());
        when(repo.findBatch(10L, 42L)).thenReturn(batchRow("DRAFT_IMPORT", 0, 0L, null));
        BizException ex = assertThrows(BizException.class, () -> service.importSample(42L, "NOT_A_SAMPLE", null));
        assertEquals(45002, ex.getCode());
        verify(s3, never()).put(anyString(), any(), anyString());
    }

    @Test
    void importHappyPathIncrementsRevisionUploadsS3AndPersists() throws Exception {
        when(guard.require(TalentPermissionCatalog.INV_IMPORT)).thenReturn(allCtx());
        Map<String, Object> b = batchRow("DATA_CHECKED", 1, 3L, null);
        when(repo.findBatch(10L, 42L)).thenReturn(b);
        when(repo.lockBatch(10L, 42L)).thenReturn(batchRow("DATA_CHECKED", 1, 3L, null));
        RawRowRecord emp = empRow("E001", "IB", 2);
        List<RawRowRecord> rows = List.of(emp);
        ParsedWorkbook pw = new ParsedWorkbook(rows, Map.of("EMPLOYEE", 1), List.of("手机号"), 2, "UTF-8", "h");
        when(parser.parse(eq("员工底表.csv"), any(byte[].class))).thenReturn(pw);
        when(repo.updateBatchAfterImport(eq(42L), eq(3L), eq(2), eq("DATA_CHECKED"), eq("hash-1"),
                anyString(), anyString())).thenReturn(1);

        MockMultipartFile file = new MockMultipartFile("files", "员工底表.csv", "text/csv",
                "工号\nE001\n".getBytes(StandardCharsets.UTF_8));
        Map<String, Object> data = service.importMultipart(42L, List.of(file), 3L);

        assertEquals(2, data.get("revision"));
        assertEquals("DATA_CHECKED", data.get("batchStatus"));
        assertEquals(4L, data.get("version"));
        assertEquals(1, data.get("totalRows"));
        assertEquals(List.of("手机号"), data.get("ignoredSensitiveColumns"));
        assertEquals(2, data.get("ignoredSensitiveCellCount"));

        ArgumentCaptor<String> keyCap = ArgumentCaptor.forClass(String.class);
        verify(s3, times(1)).put(keyCap.capture(), any(byte[].class), anyString());
        assertTrue(keyCap.getValue().startsWith("talent/inventory/42/2/"), keyCap.getValue());

        ArgumentCaptor<List<InventoryImportRepository.StagingInsert>> stagingCap = ArgumentCaptor.forClass(List.class);
        verify(repo).insertStagingRows(eq(42L), eq(2), stagingCap.capture());
        assertEquals(1, stagingCap.getValue().size());
        assertEquals("E001", objectMapper.readTree(stagingCap.getValue().get(0).rawJson()).get("employee_no").asText());
        verify(repo).updateBatchAfterImport(eq(42L), eq(3L), eq(2), eq("DATA_CHECKED"), eq("hash-1"),
                anyString(), anyString());
        verify(auditService).record(eq(10L), eq(99L), eq("USER"), eq("INV_IMPORT_FILES"), eq("INVENTORY_BATCH"),
                eq("42"), anyString(), anyMap());
        verify(txManager).commit(txStatus);
        verify(txManager, never()).rollback(any());
    }

    @Test
    void importMultipleSameEntityCsvMergesFileMetadataWithoutUniqueCollision() {
        when(guard.require(TalentPermissionCatalog.INV_IMPORT)).thenReturn(allCtx());
        when(repo.findBatch(10L, 42L)).thenReturn(batchRow("DRAFT_IMPORT", 0, 0L, null));
        when(repo.lockBatch(10L, 42L)).thenReturn(batchRow("DRAFT_IMPORT", 0, 0L, null));
        when(parser.parse(eq("a.csv"), any(byte[].class)))
                .thenReturn(workbook(List.of(empRow("E001", "IB", 2), empRow("E002", "IB", 3))));
        when(parser.parse(eq("b.csv"), any(byte[].class)))
                .thenReturn(workbook(List.of(empRow("E003", "IB", 2))));
        when(repo.updateBatchAfterImport(anyLong(), anyLong(), anyInt(), anyString(), anyString(), anyString(), anyString()))
                .thenReturn(1);

        List<org.springframework.web.multipart.MultipartFile> multipartFiles = List.of(
                new MockMultipartFile("files", "a.csv", "text/csv", "x".getBytes(StandardCharsets.UTF_8)),
                new MockMultipartFile("files", "b.csv", "text/csv", "y".getBytes(StandardCharsets.UTF_8)));
        Map<String, Object> data = service.importMultipart(42L, multipartFiles, null);

        assertEquals(3, data.get("totalRows"));
        verify(repo, times(1)).insertFile(eq(10L), eq(42L), eq(1), eq("ROSTER"), isNull(), eq("a.csv"),
                anyString(), anyString(), anyLong(), any(), anyString(), anyString(), anyString(), eq(99L));
        ArgumentCaptor<List<InventoryImportRepository.StagingInsert>> cap = ArgumentCaptor.forClass(List.class);
        verify(repo).insertStagingRows(eq(42L), eq(1), cap.capture());
        assertEquals(3, cap.getValue().size());
        for (InventoryImportRepository.StagingInsert si : cap.getValue()) {
            assertEquals(555L, si.sourceFileId());
        }
    }

    @Test
    void importOutOfScopeOrgRowThrows45012WithZeroWrites() {
        TalentContext ctx = deptCtx(List.of(1L));
        when(guard.require(TalentPermissionCatalog.INV_IMPORT)).thenReturn(ctx);
        // 批次属于部门 1，允许范围内，但文件包含 RS 部门行
        when(repo.findBatch(10L, 42L)).thenReturn(batchRow("DRAFT_IMPORT", 0, 0L, 1L));
        when(repo.findOrgCodesByIds(10L, List.of(1L))).thenReturn(Set.of("IB"));
        when(parser.parse(anyString(), any(byte[].class)))
                .thenReturn(workbook(List.of(empRow("E001", "IB", 2), empRow("E002", "RS", 7))));
        when(ruleEngine.findOutOfScopeOrgRowIndices(anyList(), eq(Set.of("IB"))))
                .thenReturn(Map.of("RS", 7));

        MockMultipartFile file = new MockMultipartFile("file", "员工底表.csv", "text/csv", "a".getBytes());
        BizException ex = assertThrows(BizException.class,
                () -> service.importMultipart(42L, List.of(file), null));
        assertEquals(45012, ex.getCode());
        assertTrue(ex.getMessage().contains("RS(第7行)"), ex.getMessage());
        verify(s3, never()).put(anyString(), any(), anyString());
        verify(repo, never()).insertStagingRows(anyLong(), anyInt(), anyList());
        verify(repo, never()).insertFile(anyLong(), anyLong(), anyInt(), anyString(), any(), anyString(), anyString(),
                anyString(), anyLong(), any(), anyString(), anyString(), anyString(), anyLong());
        verify(repo, never()).lockBatch(anyLong(), anyLong());
        verify(repo, never()).updateBatchAfterImport(anyLong(), anyLong(), anyInt(), anyString(), anyString(), anyString(), anyString());
    }

    @Test
    void importLockedStatusesThrow45010() {
        when(guard.require(TalentPermissionCatalog.INV_IMPORT)).thenReturn(allCtx());
        for (String lockedStatus : List.of("PENDING_APPROVAL", "APPROVED", "ARCHIVED")) {
            when(repo.findBatch(10L, 42L)).thenReturn(batchRow(lockedStatus, 1, 1L, null));
            MockMultipartFile f = new MockMultipartFile("file", "a.csv", "text/csv", "x".getBytes());
            BizException ex = assertThrows(BizException.class,
                    () -> service.importMultipart(42L, List.of(f), null), lockedStatus);
            assertEquals(45010, ex.getCode());
        }
        verify(s3, never()).put(anyString(), any(), anyString());
    }

    @Test
    void importVersionMismatchThrows40004() {
        when(guard.require(TalentPermissionCatalog.INV_IMPORT)).thenReturn(allCtx());
        when(repo.findBatch(10L, 42L)).thenReturn(batchRow("DRAFT_IMPORT", 0, 3L, null));
        MockMultipartFile f = new MockMultipartFile("file", "a.csv", "text/csv", "x".getBytes());
        BizException ex = assertThrows(BizException.class, () -> service.importMultipart(42L, List.of(f), 2L));
        assertEquals(40004, ex.getCode());
        verify(s3, never()).put(anyString(), any(), anyString());
    }

    @Test
    void importS3FailureThrows60004AndRollsBackTransaction() {
        when(guard.require(TalentPermissionCatalog.INV_IMPORT)).thenReturn(allCtx());
        when(repo.findBatch(10L, 42L)).thenReturn(batchRow("DRAFT_IMPORT", 0, 0L, null));
        when(repo.lockBatch(10L, 42L)).thenReturn(batchRow("DRAFT_IMPORT", 0, 0L, null));
        when(parser.parse(anyString(), any(byte[].class))).thenReturn(workbook(List.of(empRow("E001", "IB", 2))));
        doThrow(new RuntimeException("minio unavailable")).when(s3).put(anyString(), any(byte[].class), anyString());

        MockMultipartFile f = new MockMultipartFile("file", "a.csv", "text/csv", "x".getBytes());
        BizException ex = assertThrows(BizException.class, () -> service.importMultipart(42L, List.of(f), null));
        assertEquals(60004, ex.getCode());
        verify(txManager).rollback(txStatus);
        verify(repo, never()).insertStagingRows(anyLong(), anyInt(), anyList());
        verify(repo, never()).updateBatchAfterImport(anyLong(), anyLong(), anyInt(), anyString(), anyString(), anyString(), anyString());
    }

    @Test
    void importParseExceptionKeepsOriginalCode() {
        when(guard.require(TalentPermissionCatalog.INV_IMPORT)).thenReturn(allCtx());
        when(repo.findBatch(10L, 42L)).thenReturn(batchRow("DRAFT_IMPORT", 0, 0L, null));
        when(parser.parse(anyString(), any(byte[].class)))
                .thenThrow(new InventoryParseException(45006, "单表数据行数超过上限"));
        MockMultipartFile f = new MockMultipartFile("file", "a.csv", "text/csv", "x".getBytes());
        BizException ex = assertThrows(BizException.class, () -> service.importMultipart(42L, List.of(f), null));
        assertEquals(45006, ex.getCode());
        assertTrue(ex.getMessage().contains("20000") || ex.getMessage().contains("上限"));
        verify(s3, never()).put(anyString(), any(), anyString());
    }

    @Test
    void importOrdinaryUploadNeverCreatesOrgsOrPositions() {
        when(guard.require(TalentPermissionCatalog.INV_IMPORT)).thenReturn(allCtx());
        when(repo.findBatch(10L, 42L)).thenReturn(batchRow("DRAFT_IMPORT", 0, 0L, null));
        when(repo.lockBatch(10L, 42L)).thenReturn(batchRow("DRAFT_IMPORT", 0, 0L, null));
        when(parser.parse(anyString(), any(byte[].class)))
                .thenReturn(workbook(List.of(empRow("E001", "UNKNOWN_ORG", 2))));
        when(repo.updateBatchAfterImport(anyLong(), anyLong(), anyInt(), anyString(), anyString(), anyString(), anyString()))
                .thenReturn(1);

        service.importMultipart(42L, List.of(new MockMultipartFile("file", "a.csv", "text/csv", "x".getBytes())), null);
        verify(repo, never()).ensureSampleOrg(anyLong(), anyString(), anyString(), anyInt());
        verify(repo, never()).ensureSamplePosition(anyLong(), anyString(), anyString(), anyString(), anyString(), org.mockito.ArgumentMatchers.anyBoolean(), anyInt());
    }

    @Test
    void validatePreservesAckForNonBlockerAndResetsBlocker() {
        when(guard.require(TalentPermissionCatalog.INV_IMPORT)).thenReturn(allCtx());
        when(repo.findBatch(10L, 42L)).thenReturn(batchRow("DATA_CHECKED", 1, 2L, null));
        when(repo.lockBatch(10L, 42L)).thenReturn(batchRow("DATA_CHECKED", 1, 2L, null));
        List<RawRowRecord> rows = List.of(empRow("E001", "IB", 2), empRow("E001", "IB", 3));
        when(repo.loadRawRows(42L, 1, null)).thenReturn(rows);

        IssueDraft warn = draft("R07_RATIO_OUT_OF_RANGE", "WARNING", "HIGH_POTENTIAL", "w1");
        IssueDraft blocker = draft("R02_DUPLICATE_KEY", "BLOCKER", "E001", "b1");
        when(ruleEngine.evaluate(anyList(), any(), anyMap())).thenReturn(new RuleEvalResult(
                List.of(warn, blocker),
                Map.of("blockerCount", 1L, "warningCount", 1L, "infoCount", 0L, "totalIssues", 2L), "hash-2"));

        Map<String, Object> oldWarn = new HashMap<>();
        oldWarn.put("fingerprint", warn.fingerprint());
        oldWarn.put("status", "ACKNOWLEDGED");
        oldWarn.put("handledBy", 88L);
        oldWarn.put("handleNote", "已核实比例偏高属于业务原因");
        oldWarn.put("handledAt", "2026-12-01 10:00:00+08");
        Map<String, Object> oldBlocker = new HashMap<>();
        oldBlocker.put("fingerprint", blocker.fingerprint());
        oldBlocker.put("status", "ACKNOWLEDGED");
        oldBlocker.put("handledBy", 88L);
        when(repo.findRawIssues(42L, 1)).thenReturn(List.of(oldWarn, oldBlocker));
        when(repo.findStagingRefs(42L, 1)).thenReturn(List.of(
                Map.of("id", 1001L, "entityType", "EMPLOYEE", "sheetName", "员工底表", "rowIndex", 2, "bizKey", "E001")));
        when(repo.updateBatchAfterValidate(eq(42L), eq(2L), eq("hash-2"), anyString(), anyString())).thenReturn(1);

        Map<String, Object> result = service.validateBatch(42L, 2L);
        assertEquals(1, result.get("revision"));
        assertEquals(3L, result.get("version"));
        assertEquals(1, result.get("blockerCount"));
        assertEquals(1, result.get("warningCount"));
        assertEquals(0, result.get("openWarningCount"));

        ArgumentCaptor<List<InventoryImportRepository.IssueInsert>> cap = ArgumentCaptor.forClass(List.class);
        verify(repo).deleteIssuesForRevision(10L, 42L, 1);
        verify(repo).insertIssues(eq(10L), eq(42L), eq(1), eq(7L), cap.capture());
        List<InventoryImportRepository.IssueInsert> inserted = cap.getValue();
        assertEquals(2, inserted.size());
        InventoryImportRepository.IssueInsert wIns = inserted.get(0);
        assertEquals("ACKNOWLEDGED", wIns.status());
        assertEquals("已核实比例偏高属于业务原因", wIns.handleNote());
        assertEquals(88L, wIns.handledBy());
        assertEquals("2026-12-01 10:00:00+08", wIns.handledAt());
        InventoryImportRepository.IssueInsert bIns = inserted.get(1);
        assertEquals("OPEN", bIns.status());
        assertNull(bIns.handleNote());
        verify(txManager).commit(txStatus);
    }

    @Test
    void reconcileBuildsSummaryAndRowsWithDiff() {
        when(guard.require(TalentPermissionCatalog.INV_VIEW)).thenReturn(allCtx());
        when(repo.findBatch(10L, 42L)).thenReturn(batchRow("DATA_CHECKED", 1, 1L, null));
        List<RawRowRecord> mixed = new ArrayList<>();
        mixed.add(empRow("E001", "IB", 2));
        mixed.add(empRow("E002", "IB", 3));
        mixed.add(empRow("E001", "IB", 4)); // 重复工号测试 distinctEmployeeCount
        Map<String, Object> estParsed = new HashMap<>();
        estParsed.put("org_code", "IB");
        estParsed.put("position_code", "IB-EXEC");
        estParsed.put("reported_headcount", 4);
        estParsed.put("authorized_headcount", 5);
        mixed.add(new RawRowRecord("ESTABLISHMENT", "编制", 2, "IB|IB-EXEC", Map.of(), estParsed));
        when(repo.loadRawRows(42L, 1, List.of("EMPLOYEE", "ESTABLISHMENT"))).thenReturn(mixed);

        Map<String, Object> res = service.reconcile(42L);
        Map<String, Object> summary = (Map<String, Object>) res.get("summary");
        assertEquals(3L, summary.get("rosterRows"));
        assertEquals(2, summary.get("distinctEmployees"));
        assertEquals(4L, summary.get("reportedTotal"));
        assertEquals(5L, summary.get("authorizedTotal"));
        List<Map<String, Object>> rows = (List<Map<String, Object>>) res.get("rows");
        assertEquals(1, rows.size());
        Map<String, Object> row = rows.get(0);
        assertEquals(3L, row.get("rosterRowCount"));
        assertEquals(4L, row.get("reportedHeadcount"));
        assertEquals(-1L, row.get("diff"));
        assertEquals(true, row.get("mismatch"));
    }

    @Test
    void stagingRowsReturnsRepoPageWithScopeFlags() {
        TalentContext ctx = deptCtx(List.of(1L));
        when(guard.require(TalentPermissionCatalog.INV_VIEW)).thenReturn(ctx);
        when(repo.findBatch(10L, 42L)).thenReturn(batchRow("DATA_CHECKED", 1, 1L, null));
        Map<String, Object> item = Map.of("id", 1001L, "rawJson", Map.of("a", "b"), "parsedJson", Map.of("a", "b"),
                "relatedIssueCount", 0);
        when(repo.findStagingPage(10L, 42L, 1, "EMPLOYEE", null, false, List.of(1L), 1, 20))
                .thenReturn(PageResult.of(1, 1, 20, List.of(item)));

        PageResult<Map<String, Object>> got = service.stagingRows(42L, "EMPLOYEE", null, 1, 20);
        assertEquals(1, got.total());
        assertTrue(got.items().get(0).get("rawJson") instanceof Map<?, ?>);
    }

    @Test
    void issuesPageReturnsFrontendFieldsAndRuleNames() {
        assertEquals("关键标识重复", InventoryImportRepository.ruleName("R02_DUPLICATE_KEY"));
        assertEquals("必填字段缺失", InventoryImportRepository.ruleName("R01_REQUIRED_MISSING"));
        when(guard.require(TalentPermissionCatalog.INV_VIEW)).thenReturn(allCtx());
        when(repo.findBatch(10L, 42L)).thenReturn(batchRow("DATA_CHECKED", 1, 1L, null));
        Map<String, Object> issue = new HashMap<>();
        issue.put("id", 1L);
        issue.put("ruleCode", "R02_DUPLICATE_KEY");
        issue.put("ruleName", InventoryImportRepository.ruleName("R02_DUPLICATE_KEY"));
        issue.put("severity", "BLOCKER");
        issue.put("status", "OPEN");
        issue.put("relatedRowIds", List.of(1000L, 1001L));
        when(repo.findIssuePage(eq(42L), eq(1), anyMap(), eq(true), anyList(), eq(1), eq(20)))
                .thenReturn(PageResult.of(1, 1, 20, List.of(issue)));

        PageResult<Map<String, Object>> got = service.issues(42L, Map.of("severity", "BLOCKER"), 1, 20);
        assertEquals(1, got.items().size());
        assertEquals(List.of(1000L, 1001L), got.items().get(0).get("relatedRowIds"));
    }

    @Test
    void ackBlockerThrows45023AndNeverWrites() {
        when(guard.require(TalentPermissionCatalog.INV_CALIBRATE)).thenReturn(allCtx());
        when(repo.findBatch(10L, 42L)).thenReturn(batchRow("DATA_CHECKED", 1, 2L, null));
        when(repo.lockBatch(10L, 42L)).thenReturn(batchRow("DATA_CHECKED", 1, 2L, null));
        when(repo.findIssueRow(10L, 42L, 9L)).thenReturn(new HashMap<>(Map.of(
                "id", 9L, "severity", "BLOCKER", "status", "OPEN")));

        BizException ex = assertThrows(BizException.class, () -> service.ackIssue(42L, 9L,
                Map.of("handleNote", "阻断问题也想跳过说明", "expectedVersion", 2)));
        assertEquals(45023, ex.getCode());
        verify(repo, never()).updateIssueAck(anyLong(), anyLong(), anyString());
        verify(repo, never()).touchBatchVersion(anyLong(), anyLong());
        verify(txManager).rollback(txStatus);
    }

    @Test
    void ackShortNoteThrowsParamInvalid() {
        when(guard.require(TalentPermissionCatalog.INV_CALIBRATE)).thenReturn(allCtx());
        when(repo.findBatch(10L, 42L)).thenReturn(batchRow("DATA_CHECKED", 1, 2L, null));
        when(repo.lockBatch(10L, 42L)).thenReturn(batchRow("DATA_CHECKED", 1, 2L, null));
        when(repo.findIssueRow(10L, 42L, 9L)).thenReturn(new HashMap<>(Map.of(
                "id", 9L, "severity", "WARNING", "status", "OPEN")));

        BizException ex = assertThrows(BizException.class,
                () -> service.ackIssue(42L, 9L, Map.of("handleNote", "  123  ")));
        assertEquals(CommonErrorCode.PARAM_INVALID.code(), ex.getCode());
        verify(repo, never()).updateIssueAck(anyLong(), anyLong(), anyString());
    }

    @Test
    void ackAlreadyAcknowledgedIsIdempotentWithoutVersionBump() {
        when(guard.require(TalentPermissionCatalog.INV_CALIBRATE)).thenReturn(allCtx());
        when(repo.findBatch(10L, 42L)).thenReturn(batchRow("DATA_CHECKED", 1, 5L, null));
        when(repo.lockBatch(10L, 42L)).thenReturn(batchRow("DATA_CHECKED", 1, 5L, null));
        when(repo.findIssueRow(10L, 42L, 9L)).thenReturn(new HashMap<>(Map.of(
                "id", 9L, "severity", "WARNING", "status", "ACKNOWLEDGED")));
        Map<String, Object> item = Map.of("id", 9L, "status", "ACKNOWLEDGED");
        when(repo.findIssueItemById(9L, true)).thenReturn(item);

        Map<String, Object> res = service.ackIssue(42L, 9L, Map.of("handleNote", "重复提交的旧说明", "expectedVersion", 1));
        assertEquals("ACKNOWLEDGED", res.get("status"));
        verify(repo, never()).updateIssueAck(anyLong(), anyLong(), anyString());
        verify(repo, never()).touchBatchVersion(anyLong(), anyLong());
    }

    @Test
    void ackOpenWarningSucceedsAndBumpsVersionAndAudits() {
        when(guard.require(TalentPermissionCatalog.INV_CALIBRATE)).thenReturn(allCtx());
        when(repo.findBatch(10L, 42L)).thenReturn(batchRow("DATA_CHECKED", 1, 2L, null));
        when(repo.lockBatch(10L, 42L)).thenReturn(batchRow("DATA_CHECKED", 1, 2L, null));
        when(repo.findIssueRow(10L, 42L, 9L)).thenReturn(new HashMap<>(Map.of(
                "id", 9L, "severity", "WARNING", "status", "OPEN")));
        when(repo.touchBatchVersion(42L, 2L)).thenReturn(1);
        Map<String, Object> item = Map.of("id", 9L, "status", "ACKNOWLEDGED", "ruleCode", "R07_RATIO_OUT_OF_RANGE");
        when(repo.findIssueItemById(9L, true)).thenReturn(item);

        Map<String, Object> res = service.ackIssue(42L, 9L, Map.of("handleNote", "已核对属于正常业务波动", "expectedVersion", 2));
        assertEquals("ACKNOWLEDGED", res.get("status"));
        verify(repo).updateIssueAck(9L, 99L, "已核对属于正常业务波动");
        verify(repo).touchBatchVersion(42L, 2L);
        verify(auditService).record(eq(10L), eq(99L), eq("USER"), eq("INV_ISSUE_ACK"), eq("INVENTORY_ISSUE"),
                eq("9"), anyString(), anyMap());
    }

    @Test
    void ackVersionMismatchThrows40004() {
        when(guard.require(TalentPermissionCatalog.INV_CALIBRATE)).thenReturn(allCtx());
        when(repo.findBatch(10L, 42L)).thenReturn(batchRow("DATA_CHECKED", 1, 3L, null));
        when(repo.lockBatch(10L, 42L)).thenReturn(batchRow("DATA_CHECKED", 1, 3L, null));
        when(repo.findIssueRow(10L, 42L, 9L)).thenReturn(new HashMap<>(Map.of(
                "id", 9L, "severity", "WARNING", "status", "OPEN")));
        BizException ex = assertThrows(BizException.class,
                () -> service.ackIssue(42L, 9L, Map.of("handleNote", "有效说明五个字以上", "expectedVersion", 1)));
        assertEquals(40004, ex.getCode());
    }

    @Test
    void statsFourModesUseDifferentSourcesAndCalculatorModes() {
        when(guard.require(TalentPermissionCatalog.INV_VIEW)).thenReturn(allCtx());
        when(repo.findBatch(10L, 42L)).thenReturn(batchRow("APPROVED", 1, 4L, null));

        Map<String, Object> raw = service.stats(42L, "RAW");
        assertEquals("RAW", raw.get("mode"));
        verify(repo).loadRawRows(42L, 1, null);
        assertEquals("DEDUP_PREVIEW", service.stats(42L, "dedup_preview").get("mode"));
        verify(repo, never()).findCalibrations(10L, 42L, 1);
        verify(repo, never()).findOfficialEvalRows(10L, 42L);

        when(repo.findCalibrations(10L, 42L, 1)).thenReturn(List.of(Map.of("employeeRowKey", "E001", "proposedPerf", "S")));
        Map<String, Object> draft = service.stats(42L, "CALIBRATION_DRAFT");
        assertEquals("CALIBRATION_DRAFT", draft.get("mode"));
        ArgumentCaptor<List<Map<String, Object>>> calCap = ArgumentCaptor.forClass(List.class);
        verify(statsCalculator).computeStats(eq("CALIBRATION_DRAFT"), anyList(), calCap.capture(), any());
        assertEquals("S", calCap.getValue().get(0).get("proposedPerf"));

        Map<String, Object> officialRow = new HashMap<>();
        officialRow.put("employeeNo", "E001");
        officialRow.put("performanceRating", "S");
        officialRow.put("potentialLevel", "HIGH");
        officialRow.put("jobLevel", "P1");
        officialRow.put("orgCode", "IB");
        officialRow.put("positionCode", "IB-EXEC");
        when(repo.findOfficialEvalRows(10L, 42L)).thenReturn(List.of(officialRow));
        Map<String, Object> official = service.stats(42L, "OFFICIAL");
        assertEquals("OFFICIAL", official.get("mode"));
        ArgumentCaptor<List<RawRowRecord>> offRowsCap = ArgumentCaptor.forClass(List.class);
        verify(statsCalculator).computeStats(eq("OFFICIAL"), offRowsCap.capture(), anyList(), any());
        assertEquals("S", offRowsCap.getValue().get(0).parsedMap().get("performance_rating"));
        assertEquals("HIGH", offRowsCap.getValue().get(0).parsedMap().get("potential_level"));
    }

    @Test
    void statsOfficialNonApprovedThrows40003AndOutOfScopeThrows20003() {
        when(guard.require(TalentPermissionCatalog.INV_VIEW)).thenReturn(allCtx());
        when(repo.findBatch(10L, 42L)).thenReturn(batchRow("DATA_CHECKED", 1, 1L, null));
        BizException ex = assertThrows(BizException.class, () -> service.stats(42L, "OFFICIAL"));
        assertEquals(40003, ex.getCode());

        when(guard.require(TalentPermissionCatalog.INV_VIEW)).thenReturn(deptCtx(List.of(1L)));
        when(repo.findBatch(10L, 42L)).thenReturn(batchRow("APPROVED", 1, 1L, 2L)); // scopeOrgId=2 不在管辖内
        BizException scopeEx = assertThrows(BizException.class, () -> service.stats(42L, "RAW"));
        assertEquals(20003, scopeEx.getCode());
    }

    @Test
    void successorsReturnsSummaryAndRows() {
        when(guard.require(TalentPermissionCatalog.INV_VIEW)).thenReturn(allCtx());
        when(repo.findBatch(10L, 42L)).thenReturn(batchRow("DATA_CHECKED", 1, 1L, null));
        Map<String, Object> res = service.successors(42L);
        assertNotNull(res.get("summary"));
        assertNotNull(res.get("rows"));
    }

    @Test
    void exportIssuesCsvHasBomEscapesFormulaAndAudits() {
        when(guard.require(TalentPermissionCatalog.INV_EXPORT)).thenReturn(allCtx());
        when(repo.findBatch(10L, 42L)).thenReturn(batchRow("DATA_CHECKED", 1, 1L, null));
        Map<String, Object> issue = new HashMap<>();
        issue.put("ruleCode", "R02_DUPLICATE_KEY");
        issue.put("ruleName", "关键标识重复");
        issue.put("severity", "BLOCKER");
        issue.put("rawValue", "=SUM(A1:A10)");
        issue.put("detail", "含\"引号\"的说明");
        issue.put("status", "OPEN");
        when(repo.findIssueRows(42L, 1, true, List.of())).thenReturn(List.of(issue));

        InventoryImportService.BinaryPayload p = service.export(42L, "issues");
        String csv = new String(p.bytes(), StandardCharsets.UTF_8);
        assertTrue(csv.startsWith("\uFEFF"));
        assertTrue(csv.contains("\"'=SUM(A1:A10)\""), csv);
        assertTrue(csv.contains("含\"\"引号\"\"的说明"), csv);
        assertEquals("inventory-42-issues.csv", p.fileName());
        assertTrue(p.contentType().startsWith("text/csv"));
        verify(auditService).record(eq(10L), eq(99L), eq("USER"), eq("INV_EXPORT"), eq("INVENTORY_BATCH"),
                eq("42"), anyString(), isNull());
    }

    @Test
    void exportUnknownTypeDefaultsToIssues() {
        when(guard.require(TalentPermissionCatalog.INV_EXPORT)).thenReturn(allCtx());
        when(repo.findBatch(10L, 42L)).thenReturn(batchRow("DATA_CHECKED", 1, 1L, null));
        when(repo.findIssueRows(42L, 1, true, List.of())).thenReturn(List.of());

        InventoryImportService.BinaryPayload p = service.export(42L, "unknown-type");
        assertEquals("inventory-42-issues.csv", p.fileName());
        verify(repo).findIssueRows(42L, 1, true, List.of());
    }

    @Test
    @SuppressWarnings("unchecked")
    void exportRateLimitExceededThrows60002() {
        StringRedisTemplate redis = org.mockito.Mockito.mock(StringRedisTemplate.class);
        ValueOperations<String, String> ops = org.mockito.Mockito.mock(ValueOperations.class);
        when(redisProvider.getIfAvailable()).thenReturn(redis);
        when(redis.opsForValue()).thenReturn(ops);
        when(ops.increment(anyString())).thenReturn(11L);

        when(guard.require(TalentPermissionCatalog.INV_EXPORT)).thenReturn(allCtx());
        when(repo.findBatch(10L, 42L)).thenReturn(batchRow("DATA_CHECKED", 1, 1L, null));

        BizException ex = assertThrows(BizException.class, () -> service.export(42L, "issues"));
        assertEquals(CommonErrorCode.RATE_LIMITED.code(), ex.getCode());
        verify(repo, never()).findIssueRows(anyLong(), anyInt(), org.mockito.ArgumentMatchers.anyBoolean(), anyList());
    }

    @Test
    void sampleFileValidAndUnknownCodes() {
        when(guard.require(TalentPermissionCatalog.INV_IMPORT)).thenReturn(allCtx());
        InventoryImportService.BinaryPayload p = service.sampleFile("NORMAL_SEED");
        assertEquals("NORMAL_SEED.xlsx", p.fileName());
        assertEquals(InventoryImportService.XLSX_MIME, p.contentType());
        assertTrue(p.bytes().length > 100);
        assertEquals('P', p.bytes()[0]);
        assertEquals('K', p.bytes()[1]);

        BizException ex = assertThrows(BizException.class, () -> service.sampleFile("BAD_CODE"));
        assertEquals(45002, ex.getCode());
    }

    @Test
    void templateXlsxAndCsvProduceFiles() {
        when(guard.require(TalentPermissionCatalog.INV_IMPORT)).thenReturn(allCtx());
        InventoryImportService.BinaryPayload xlsx = service.template("xlsx");
        assertEquals("inventory-template.xlsx", xlsx.fileName());
        assertTrue(xlsx.bytes().length > 0);

        InventoryImportService.BinaryPayload csvZip = service.template("csv");
        assertEquals("inventory-template-csv.zip", csvZip.fileName());
        assertEquals("application/zip", csvZip.contentType());
        assertTrue(csvZip.bytes().length > 0);
    }

    @Test
    void batchNotFoundThrows45001() {
        when(guard.require(TalentPermissionCatalog.INV_VIEW)).thenReturn(allCtx());
        when(repo.findBatch(10L, 999L)).thenReturn(null);
        BizException ex = assertThrows(BizException.class, () -> service.reconcile(999L));
        assertEquals(45001, ex.getCode());
    }

    @Test
    void realParserAndRuleEngineOnSampleWorkbookImportSucceeds() {
        when(guard.require(TalentPermissionCatalog.INV_IMPORT)).thenReturn(allCtx());
        when(repo.findBatch(10L, 42L)).thenReturn(batchRow("DRAFT_IMPORT", 0, 0L, null));
        when(repo.lockBatch(10L, 42L)).thenReturn(batchRow("DRAFT_IMPORT", 0, 0L, null));
        // 样包 org 与 position 已存在于参考主数据（样包导入也已确保）
        when(repo.loadOrgs(10L)).thenReturn(List.of(
                new OrgInfo(1L, "IB", "投行部", null), new OrgInfo(2L, "RS", "研究部", null),
                new OrgInfo(3L, "WM", "财富管理部", null), new OrgInfo(4L, "FT", "金融科技部", null),
                new OrgInfo(5L, "RC", "风控合规部", null), new OrgInfo(6L, "HRD", "人力资源部", null)));
        when(repo.loadPositions(10L)).thenReturn(List.of(
                new PositionInfo(1L, "IB-EXEC", "投行承做岗", 1L, "投行", true, 2),
                new PositionInfo(2L, "IB-PM", "投行项目负责人岗", 1L, "投行", true, 2),
                new PositionInfo(3L, "RS-LEAD", "资深研究负责人岗", 2L, "研究", true, 2),
                new PositionInfo(4L, "RS-ANALYST", "行业研究岗", 2L, "研究", false, 0),
                new PositionInfo(5L, "WM-ADVISOR", "财富管理投顾岗", 3L, "财富管理", true, 2),
                new PositionInfo(6L, "FT-DEV", "金融科技研发岗", 4L, "金融科技", false, 0),
                new PositionInfo(7L, "RC-COMPLY", "合规管理岗", 5L, "风控合规", false, 0),
                new PositionInfo(8L, "HR-SPECIALIST", "人力资源专员岗", 6L, "职能管理", false, 0)));

        InventoryImportService realCoreService = new InventoryImportService(repo, new InventoryParser(), sampleFactory,
                new InventoryRuleEngine(), new InventoryStatsCalculator(), guard, auditService, txManager,
                s3Provider, redisProvider, objectMapper);

        Map<String, Object> data = realCoreService.importSample(42L, "NORMAL_SEED", null);
        assertEquals(1, data.get("revision"));
        assertEquals(120, data.get("totalRows"));
        assertEquals("DATA_CHECKED", data.get("batchStatus"));

        ArgumentCaptor<List<InventoryImportRepository.StagingInsert>> stagingCap = ArgumentCaptor.forClass(List.class);
        verify(repo).insertStagingRows(eq(42L), eq(1), stagingCap.capture());
        Set<String> validEntityTypes = Set.of("EMPLOYEE", "ESTABLISHMENT", "SUCCESSOR", "PROJECT", "CONTROL_SUM");
        for (InventoryImportRepository.StagingInsert si : stagingCap.getValue()) {
            assertTrue(validEntityTypes.contains(si.entityType()), "V3 staging CHECK entity_type: " + si.entityType());
            assertNotNull(si.sheetName());
            assertNotNull(si.sourceFileId());
        }

        ArgumentCaptor<List<InventoryImportRepository.IssueInsert>> issueCap = ArgumentCaptor.forClass(List.class);
        verify(repo).insertIssues(eq(10L), eq(42L), eq(1), eq(7L), issueCap.capture());
        Set<String> validCategories = Set.of("MISSING", "HEADCOUNT", "RATIO", "SUCCESSOR", "PIPELINE",
                "REFERENCE", "LOGIC", "SCOPE", "FORMAT");
        Set<String> validSeverities = Set.of("BLOCKER", "WARNING", "INFO");
        for (InventoryImportRepository.IssueInsert ii : issueCap.getValue()) {
            assertTrue(validCategories.contains(ii.category()), "V3 issues CHECK category: " + ii.category());
            assertTrue(validSeverities.contains(ii.severity()), "V3 issues CHECK severity: " + ii.severity());
            assertNotNull(ii.detail());
        }
        verify(repo, times(6)).ensureSampleOrg(eq(10L), anyString(), anyString(), eq(1));
        verify(repo, times(8)).ensureSamplePosition(eq(10L), anyString(), anyString(), anyString(), anyString(),
                org.mockito.ArgumentMatchers.anyBoolean(), anyInt());
    }

    @Test
    void importR02IssuesPopulateRelatedStagingRowIdsAndOrgId() {
        when(guard.require(TalentPermissionCatalog.INV_IMPORT)).thenReturn(allCtx());
        when(repo.findBatch(10L, 42L)).thenReturn(batchRow("DRAFT_IMPORT", 0, 0L, null));
        when(repo.lockBatch(10L, 42L)).thenReturn(batchRow("DRAFT_IMPORT", 0, 0L, null));
        List<RawRowRecord> rows = List.of(empRow("E001", "IB", 2), empRow("E001", "IB", 5));
        when(parser.parse(anyString(), any(byte[].class))).thenReturn(workbook(rows));
        IssueDraft d1 = draft("R02_DUPLICATE_KEY", "BLOCKER", "E001", "row2");
        IssueDraft d2 = new IssueDraft(d1.ruleCode(), d1.severity(), d1.category(), d1.entityType(), "员工底表", 5,
                "E001", "IB", "employee_no", "E001", null, null, null, "重复第5行");
        when(ruleEngine.evaluate(anyList(), any(), anyMap())).thenReturn(new RuleEvalResult(
                List.of(d1, d2), Map.of("blockerCount", 2L, "warningCount", 0L, "infoCount", 0L), "hash-r02"));
        when(repo.updateBatchAfterImport(anyLong(), anyLong(), anyInt(), anyString(), anyString(), anyString(), anyString()))
                .thenReturn(1);

        Map<String, Object> res = service.importMultipart(42L,
                List.of(new MockMultipartFile("file", "a.csv", "text/csv", "x".getBytes())), null);
        assertEquals(2, res.get("blockerCount"));

        ArgumentCaptor<List<InventoryImportRepository.IssueInsert>> cap = ArgumentCaptor.forClass(List.class);
        verify(repo).insertIssues(eq(10L), eq(42L), eq(1), eq(7L), cap.capture());
        List<InventoryImportRepository.IssueInsert> issues = cap.getValue();
        assertEquals(2, issues.size());
        assertEquals(1000L, issues.get(0).stagingRowId());
        assertEquals(1L, issues.get(0).orgId());
        assertTrue(issues.get(0).relatedRowIdsJson().contains("1000"), issues.get(0).relatedRowIdsJson());
        assertTrue(issues.get(0).relatedRowIdsJson().contains("1001"), issues.get(0).relatedRowIdsJson());
    }

    @Test
    @SuppressWarnings("unchecked")
    void recheckLinksCompositeKeysWithinTheirOwnSheetEvenForLegacyProjectKeys() {
        when(guard.require(TalentPermissionCatalog.INV_IMPORT)).thenReturn(allCtx());
        when(repo.findBatch(10L, 42L)).thenReturn(batchRow("DATA_CHECKED", 1, 2L, null));
        when(repo.lockBatch(10L, 42L)).thenReturn(batchRow("DATA_CHECKED", 1, 2L, null));
        List<RawRowRecord> rows = new ArrayList<>();
        List<Map<String, Object>> refs = new ArrayList<>();
        List<IssueDraft> issues = new ArrayList<>();
        for (String type : List.of("ESTABLISHMENT", "PROJECT")) {
            for (int index : List.of(2, 3)) {
                String stored = type.equals("PROJECT") ? "IB" : "IB|A";
                rows.add(new RawRowRecord(type, type, index, stored, Map.of(), Map.of()));
                refs.add(Map.of("id", 1000L + rows.size(), "entityType", type, "sheetName", type,
                        "rowIndex", index, "bizKey", stored));
                issues.add(new IssueDraft("R02_DUPLICATE_KEY", "BLOCKER", "FORMAT", type, type,
                        index, "IB|A", null, "key", "IB|A", null, null, null, "重复"));
            }
        }
        when(repo.loadRawRows(42L, 1, null)).thenReturn(rows);
        when(repo.findStagingRefs(42L, 1)).thenReturn(refs);
        when(ruleEngine.evaluate(anyList(), any(), anyMap())).thenReturn(
                new RuleEvalResult(issues, Map.of("blockerCount", 4L), "test-hash"));
        service.validateBatch(42L, 2L);
        ArgumentCaptor<List<InventoryImportRepository.IssueInsert>> cap = ArgumentCaptor.forClass(List.class);
        verify(repo).insertIssues(eq(10L), eq(42L), eq(1), eq(7L), cap.capture());
        assertEquals(List.of("[1001,1002]", "[1001,1002]", "[1003,1004]", "[1003,1004]"),
                cap.getValue().stream().map(InventoryImportRepository.IssueInsert::relatedRowIdsJson).toList());
    }

    @Test
    void duplicateRowsHaveBoundedPayloadAndStableGroupId() {
        for (int count : new int[]{49,50,51,20000}) {
            List<IssueDraft> drafts = new ArrayList<>();
            List<InventoryImportService.StagingLoc> rows = new ArrayList<>();
            for (int i=0; i<count; i++) {
                drafts.add(new IssueDraft("R02_DUPLICATE_KEY","BLOCKER","LOGIC","EMPLOYEE",
                        "员工",i+2,"重复","IB","employee_no","重复",null,null,null,"重复"));
                rows.add(new InventoryImportService.StagingLoc((long)count-i,"EMPLOYEE","员工",i+2,"重复"));
            }
            var out = service.buildIssueInserts(drafts,rows,Map.of("IB",1L),"OPEN",null);
            assertEquals(count,out.size());
            for (var issue : out) {
                assertEquals(1L,issue.groupStagingId());
                assertEquals(count,issue.groupSize());
                assertEquals(count>50, "[]".equals(issue.relatedRowIdsJson()));
            }
            org.springframework.test.util.ReflectionTestUtils.setField(service,"pauseDuplicateGroups",true);
            if (count > 50) {
                assertEquals(45020,assertThrows(BizException.class,
                        () -> service.buildIssueInserts(drafts,rows,Map.of("IB",1L),"OPEN",null)).getCode());
            } else {
                var old = service.buildIssueInserts(drafts,rows,Map.of("IB",1L),"OPEN",null).get(0);
                org.junit.jupiter.api.Assertions.assertNull(old.groupStagingId());
                assertEquals(old.relatedRowIdsJson(),out.get(0).relatedRowIdsJson());
            }
            org.springframework.test.util.ReflectionTestUtils.setField(service,"pauseDuplicateGroups",false);
        }
    }

    @Test
    void duplicatePagesRespectOrganizationAndRevisionEvenDuringRefresh() {
        when(guard.require(TalentPermissionCatalog.INV_VIEW)).thenReturn(deptCtx(List.of(1L)));
        var current = batchRow("DATA_CHECKED",2,3L,1L);
        var next = batchRow("DATA_CHECKED",3,4L,1L);
        when(repo.findBatch(10L,42L)).thenReturn(batchRow("DATA_CHECKED",2,3L,2L),
                current,current,current,current,next);
        when(repo.relatedRows(10L,42L,5L,2,1,50,false,List.of(1L))).thenReturn(Map.of("total",3L));
        assertEquals(10002,assertThrows(BizException.class,() -> service.relatedRows(42L,5L,2,1,101)).getCode());
        assertEquals(20003,assertThrows(BizException.class,() -> service.relatedRows(42L,5L,2,1,50)).getCode());
        assertEquals(40004,assertThrows(BizException.class,() -> service.relatedRows(42L,5L,1,1,50)).getCode());
        assertEquals(3L,service.relatedRows(42L,5L,2,1,50).get("total"));
        assertEquals(40004,assertThrows(BizException.class,() -> service.relatedRows(42L,5L,2,1,50)).getCode());
    }
}
