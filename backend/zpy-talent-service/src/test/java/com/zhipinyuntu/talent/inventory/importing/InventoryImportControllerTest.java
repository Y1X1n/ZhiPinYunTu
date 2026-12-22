package com.zhipinyuntu.talent.inventory.importing;

import com.zhipinyuntu.common.result.Result;
import com.zhipinyuntu.talent.controller.inventory.importing.InventoryImportController;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.mock.web.MockMultipartHttpServletRequest;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.DeleteMapping;

import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class InventoryImportControllerTest {

    @Mock
    private InventoryImportService service;

    private InventoryImportController controller;

    @BeforeEach
    void setUp() {
        controller = new InventoryImportController(service);
    }

    @Test
    void multipartImportMergesFilesAndFileParamNames() {
        MockMultipartHttpServletRequest req = new MockMultipartHttpServletRequest();
        req.addFile(new MockMultipartFile("files", "a.xlsx", "application/octet-stream",
                "a".getBytes(StandardCharsets.UTF_8)));
        req.addFile(new MockMultipartFile("file", "b.csv", "text/csv",
                "b".getBytes(StandardCharsets.UTF_8)));
        req.addParameter("expectedVersion", "3");

        when(service.importMultipart(eq(7L), anyList(), eq(3L))).thenReturn(Map.of("revision", 1));
        Result<Map<String, Object>> res = controller.importMultipart(7L, req);
        assertEquals(0, res.code());

        verify(service).importMultipart(eq(7L), argThat(list -> {
            List<?> l = (List<?>) list;
            return l.size() == 2;
        }), eq(3L));
    }

    @Test
    void multipartImportWorksWithOnlyFilesParam() {
        MockMultipartHttpServletRequest req = new MockMultipartHttpServletRequest();
        req.addFile(new MockMultipartFile("files", "a.csv", "text/csv", "a".getBytes(StandardCharsets.UTF_8)));
        when(service.importMultipart(eq(7L), anyList(), eq(null))).thenReturn(Map.of("revision", 1));

        controller.importMultipart(7L, req);
        verify(service).importMultipart(eq(7L), argThat(list -> ((List<?>) list).size() == 1), eq(null));
    }

    @Test
    void jsonImportDelegatesSampleCodeAndExpectedVersion() {
        when(service.importSample(7L, "NORMAL_SEED", 5L)).thenReturn(Map.of("revision", 2));
        Result<Map<String, Object>> res = controller.importJson(7L,
                Map.of("samplePackageCode", "NORMAL_SEED", "expectedVersion", 5));
        assertEquals(0, res.code());
        verify(service).importSample(7L, "NORMAL_SEED", 5L);
    }

    @Test
    void binarySampleFileHasExpectedHeaders() {
        byte[] bytes = new byte[]{1, 2, 3};
        when(service.sampleFile("NORMAL_SEED")).thenReturn(new InventoryImportService.BinaryPayload(
                bytes, InventoryImportService.XLSX_MIME, "NORMAL_SEED.xlsx"));
        ResponseEntity<byte[]> resp = controller.sampleFile("NORMAL_SEED");
        assertEquals(200, resp.getStatusCode().value());
        assertNotNull(resp.getHeaders().getFirst(HttpHeaders.CONTENT_DISPOSITION));
        assertTrue(resp.getHeaders().getFirst(HttpHeaders.CONTENT_DISPOSITION).contains("filename=\"NORMAL_SEED.xlsx\""),
                resp.getHeaders().getFirst(HttpHeaders.CONTENT_DISPOSITION));
        assertEquals(InventoryImportService.XLSX_MIME, resp.getHeaders().getContentType().toString());
    }

    @Test
    void templateEndpointDefaultsToXlsx() {
        when(service.template("xlsx")).thenReturn(new InventoryImportService.BinaryPayload(
                new byte[]{1}, InventoryImportService.XLSX_MIME, "inventory-template.xlsx"));
        ResponseEntity<byte[]> resp = controller.template("xlsx");
        assertEquals(200, resp.getStatusCode().value());
        verify(service).template("xlsx");
    }

    @Test
    void mappingPathsDoNotOverlapApprovalAgentEndpoints() {
        List<String> forbiddenExact = List.of(
                "/calibrations", "/submit", "/withdraw", "/approve", "/reject", "/approvals", "/insights");
        for (Method m : InventoryImportController.class.getDeclaredMethods()) {
            assertMappingNotForbidden(m.getAnnotation(GetMapping.class) == null ? null
                    : m.getAnnotation(GetMapping.class).value(), forbiddenExact, m.getName());
            assertMappingNotForbidden(m.getAnnotation(PostMapping.class) == null ? null
                    : m.getAnnotation(PostMapping.class).value(), forbiddenExact, m.getName());
            assertMappingNotForbidden(m.getAnnotation(PutMapping.class) == null ? null
                    : m.getAnnotation(PutMapping.class).value(), forbiddenExact, m.getName());
            assertMappingNotForbidden(m.getAnnotation(DeleteMapping.class) == null ? null
                    : m.getAnnotation(DeleteMapping.class).value(), forbiddenExact, m.getName());
        }
    }

    private static void assertMappingNotForbidden(String[] paths, List<String> forbiddenExact, String methodName) {
        if (paths == null) {
            return;
        }
        for (String p : paths) {
            assertFalse(forbiddenExact.contains(p), methodName + " 不应映射审批代理路径: " + p);
            assertFalse(p.startsWith("/calibrations"), methodName + " 不应映射 /calibrations: " + p);
        }
    }

    @Test
    void ackAndValidateAndStatsEndpointsWrapResultOk() {
        when(service.ackIssue(1L, 2L, Map.of("handleNote", "有效说明五个字"))).thenReturn(Map.of("id", 2L));
        assertEquals(0, controller.ackIssue(1L, 2L, Map.of("handleNote", "有效说明五个字")).code());

        when(service.validateBatch(1L, 4L)).thenReturn(Map.of("version", 5L));
        assertEquals(0, controller.validate(1L, Map.of("expectedVersion", 4)).code());

        when(service.stats(1L, "RAW")).thenReturn(Map.of("mode", "RAW"));
        assertEquals("RAW", ((Map<?, ?>) controller.stats(1L, "RAW").data()).get("mode"));
    }
}
