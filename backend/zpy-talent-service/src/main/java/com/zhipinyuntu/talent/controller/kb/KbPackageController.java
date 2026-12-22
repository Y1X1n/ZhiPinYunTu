package com.zhipinyuntu.talent.controller.kb;

import com.zhipinyuntu.common.result.PageResult;
import com.zhipinyuntu.common.result.Result;
import com.zhipinyuntu.talent.kb.KbService;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

@RestController
@RequestMapping("/api/talent/kb")
public class KbPackageController {

    private final KbService kbService;

    public KbPackageController(KbService kbService) {
        this.kbService = kbService;
    }

    @GetMapping("/packages")
    public Result<PageResult<Map<String, Object>>> listPackages(
            @RequestParam(required = false) String status,
            @RequestParam(required = false) Integer page,
            @RequestParam(required = false) Integer pageSize) {
        return Result.ok(kbService.listPackages(status, page, pageSize));
    }

    @PostMapping("/packages")
    public Result<Map<String, Object>> createPackage(@RequestBody(required = false) Map<String, Object> body) {
        return Result.ok(kbService.createPackage(body));
    }

    @GetMapping("/packages/{id}")
    public Result<Map<String, Object>> getPackage(@PathVariable long id) {
        return Result.ok(kbService.getPackage(id));
    }

    @PutMapping("/packages/{id}")
    public Result<Map<String, Object>> updatePackage(@PathVariable long id,
                                                    @RequestBody(required = false) Map<String, Object> body) {
        return Result.ok(kbService.updatePackage(id, body));
    }

    @PostMapping("/packages/{id}/items")
    public Result<Map<String, Object>> createItem(@PathVariable("id") long packageId,
                                                 @RequestBody(required = false) Map<String, Object> body) {
        return Result.ok(kbService.createItem(packageId, body));
    }

    @PutMapping("/items/{itemId}")
    public Result<Map<String, Object>> updateItem(@PathVariable long itemId,
                                                 @RequestBody(required = false) Map<String, Object> body) {
        return Result.ok(kbService.updateItem(itemId, body));
    }

    @DeleteMapping("/items/{itemId}")
    public Result<Map<String, Object>> deleteItem(@PathVariable long itemId,
                                                 @RequestParam(required = false) Long version,
                                                 @RequestParam(required = false) Long expectedVersion) {
        return Result.ok(kbService.deleteItem(itemId, version != null ? version : expectedVersion));
    }

    @PostMapping("/packages/{id}/import-text")
    public Result<Map<String, Object>> importText(@PathVariable long id,
                                                 @RequestBody(required = false) Map<String, Object> body) {
        return Result.ok(kbService.importText(id, body));
    }

    @PostMapping("/packages/{id}/preview-search")
    public Result<Map<String, Object>> previewSearch(@PathVariable long id,
                                                    @RequestBody(required = false) Map<String, Object> body) {
        return Result.ok(kbService.previewSearch(id, body));
    }

    @PostMapping("/packages/{id}/publish")
    public Result<Map<String, Object>> publishPackage(@PathVariable long id,
                                                     @RequestBody(required = false) Map<String, Object> body) {
        return Result.ok(kbService.publishPackage(id, body));
    }

    @PostMapping("/packages/{id}/archive")
    public Result<Map<String, Object>> archivePackage(@PathVariable long id,
                                                     @RequestBody(required = false) Map<String, Object> body) {
        return Result.ok(kbService.archivePackage(id, body));
    }

    @GetMapping("/packages/{id}/diff/{otherId}")
    public Result<Map<String, Object>> diff(@PathVariable long id, @PathVariable long otherId) {
        return Result.ok(kbService.diff(id, otherId));
    }

    @PostMapping("/vector/rebuild")
    public Result<Map<String, Object>> rebuildVectors(@RequestBody(required = false) Map<String, Object> body) {
        return Result.ok(kbService.rebuildVectors(body));
    }
}
