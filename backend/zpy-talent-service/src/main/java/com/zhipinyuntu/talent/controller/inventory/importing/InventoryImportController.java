package com.zhipinyuntu.talent.controller.inventory.importing;

import com.zhipinyuntu.common.result.PageResult;
import com.zhipinyuntu.common.result.Result;
import com.zhipinyuntu.talent.inventory.importing.InventoryImportService;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.multipart.MultipartHttpServletRequest;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 盘点导入/批次查询/统计/导出/异常说明控制器。
 *
 * <p>注意：calibrations、submit/withdraw/approve/reject、approvals、insights 由另一代理 Controller 实现，本类不重复映射。</p>
 */
@RestController
@RequestMapping("/api/talent/inventory")
public class InventoryImportController {

    private final InventoryImportService service;

    public InventoryImportController(InventoryImportService service) {
        this.service = service;
    }

    @GetMapping("/batches")
    public Result<PageResult<Map<String, Object>>> listBatches(
            @RequestParam(value = "status", required = false) String status,
            @RequestParam(value = "keyword", required = false) String keyword,
            @RequestParam(value = "page", defaultValue = "1") int page,
            @RequestParam(value = "pageSize", defaultValue = "20") int pageSize) {
        return Result.ok(service.listBatches(status, keyword, page, pageSize));
    }

    @PostMapping("/batches")
    public Result<Map<String, Object>> createBatch(@RequestBody(required = false) Map<String, Object> body) {
        return Result.ok(service.createBatch(body));
    }

    @GetMapping("/batches/{id}")
    public Result<Map<String, Object>> getBatch(@PathVariable("id") long id) {
        return Result.ok(service.getBatchDetail(id));
    }

    @GetMapping("/samples")
    public Result<List<Map<String, Object>>> listSamples() {
        return Result.ok(service.listSamples());
    }

    @GetMapping("/samples/{code}/file")
    public ResponseEntity<byte[]> sampleFile(@PathVariable("code") String code) {
        return toBinaryResponse(service.sampleFile(code));
    }

    @GetMapping("/template")
    public ResponseEntity<byte[]> template(@RequestParam(value = "format", defaultValue = "xlsx") String format) {
        return toBinaryResponse(service.template(format));
    }

    @PostMapping(value = "/batches/{id}/imports", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public Result<Map<String, Object>> importMultipart(@PathVariable("id") long id,
                                                       MultipartHttpServletRequest request) {
        List<MultipartFile> files = collectMultipartFiles(request);
        Long expectedVersion = parseLongParam(request.getParameter("expectedVersion"));
        String sampleCode = request.getParameter("samplePackageCode");
        if (files.isEmpty() && sampleCode != null && !sampleCode.isBlank()) {
            return Result.ok(service.importSample(id, sampleCode.trim(), expectedVersion));
        }
        return Result.ok(service.importMultipart(id, files, expectedVersion));
    }

    @PostMapping(value = "/batches/{id}/imports", consumes = MediaType.APPLICATION_JSON_VALUE)
    public Result<Map<String, Object>> importJson(@PathVariable("id") long id,
                                                  @RequestBody(required = false) Map<String, Object> body) {
        Map<String, Object> b = body == null ? Map.of() : body;
        Object codeObj = b.get("samplePackageCode");
        String samplePackageCode = codeObj == null ? null : String.valueOf(codeObj);
        Long expectedVersion = toLongFlexible(b.get("expectedVersion"));
        return Result.ok(service.importSample(id, samplePackageCode, expectedVersion));
    }

    @PostMapping("/batches/{id}/validate")
    public Result<Map<String, Object>> validate(@PathVariable("id") long id,
                                                @RequestBody(required = false) Map<String, Object> body) {
        Long expectedVersion = body == null ? null : toLongFlexible(body.get("expectedVersion"));
        return Result.ok(service.validateBatch(id, expectedVersion));
    }

    @GetMapping("/batches/{id}/reconcile")
    public Result<Map<String, Object>> reconcile(@PathVariable("id") long id) {
        return Result.ok(service.reconcile(id));
    }

    @GetMapping("/batches/{id}/staging-rows")
    public Result<PageResult<Map<String, Object>>> stagingRows(
            @PathVariable("id") long id,
            @RequestParam(value = "entityType", required = false) String entityType,
            @RequestParam(value = "keyword", required = false) String keyword,
            @RequestParam(value = "page", defaultValue = "1") int page,
            @RequestParam(value = "pageSize", defaultValue = "20") int pageSize) {
        return Result.ok(service.stagingRows(id, entityType, keyword, page, pageSize));
    }

    @GetMapping("/batches/{id}/issues")
    public Result<PageResult<Map<String, Object>>> issues(@PathVariable("id") long id,
                                                          @RequestParam Map<String, String> params) {
        Map<String, String> filters = new LinkedHashMap<>();
        for (String key : List.of("severity", "ruleCode", "status", "category")) {
            String v = params.get(key);
            if (v != null && !v.isBlank()) {
                filters.put(key, v);
            }
        }
        int page = parseIntSafe(params.get("page"), 1);
        int pageSize = parseIntSafe(params.get("pageSize"), 20);
        return Result.ok(service.issues(id, filters, page, pageSize));
    }

    @GetMapping("/batches/{id}/issues/{issueId}/related-rows")
    public Result<Map<String,Object>> relatedRows(@PathVariable("id") long id,
            @PathVariable("issueId") long issueId, @RequestParam("revision") int revision,
            @RequestParam(value="page",defaultValue="1") int page,
            @RequestParam(value="pageSize",defaultValue="50") int pageSize) {
        return Result.ok(service.relatedRows(id,issueId,revision,page,pageSize));
    }

    @PostMapping("/batches/{id}/issues/{issueId}/ack")
    public Result<Map<String, Object>> ackIssue(@PathVariable("id") long id,
                                                @PathVariable("issueId") long issueId,
                                                @RequestBody(required = false) Map<String, Object> body) {
        return Result.ok(service.ackIssue(id, issueId, body));
    }

    @GetMapping("/batches/{id}/stats")
    public Result<Map<String, Object>> stats(@PathVariable("id") long id,
                                             @RequestParam(value = "mode", required = false) String mode) {
        return Result.ok(service.stats(id, mode));
    }

    @GetMapping("/batches/{id}/successors")
    public Result<Map<String, Object>> successors(@PathVariable("id") long id) {
        return Result.ok(service.successors(id));
    }

    @GetMapping("/batches/{id}/export")
    public ResponseEntity<byte[]> export(@PathVariable("id") long id,
                                         @RequestParam(value = "type", required = false) String type) {
        return toBinaryResponse(service.export(id, type));
    }

    private static ResponseEntity<byte[]> toBinaryResponse(InventoryImportService.BinaryPayload p) {
        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType(p.contentType()))
                .header(HttpHeaders.CONTENT_DISPOSITION,
                        ContentDisposition.attachment().filename(p.fileName()).build().toString())
                .body(p.bytes());
    }

    static List<MultipartFile> collectMultipartFiles(MultipartHttpServletRequest request) {
        List<MultipartFile> files = new ArrayList<>();
        addAllUnique(files, request.getFiles("files"));
        addAllUnique(files, request.getFiles("file"));
        if (files.isEmpty() && request.getMultiFileMap() != null) {
            for (List<MultipartFile> group : request.getMultiFileMap().values()) {
                addAllUnique(files, group);
            }
        }
        return files;
    }

    private static void addAllUnique(List<MultipartFile> target, List<MultipartFile> source) {
        if (source == null) {
            return;
        }
        for (MultipartFile f : source) {
            if (f != null && !target.contains(f)) {
                target.add(f);
            }
        }
    }

    private static Long parseLongParam(String s) {
        if (s == null || s.isBlank()) {
            return null;
        }
        try {
            return Long.parseLong(s.trim());
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    private static int parseIntSafe(String s, int fallback) {
        Long v = parseLongParam(s);
        return v == null ? fallback : v.intValue();
    }

    private static Long toLongFlexible(Object v) {
        if (v == null) {
            return null;
        }
        if (v instanceof Number n) {
            return n.longValue();
        }
        return parseLongParam(String.valueOf(v));
    }
}
