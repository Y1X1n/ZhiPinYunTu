package com.zhipinyuntu.talent.controller.coach;

import com.zhipinyuntu.common.result.PageResult;
import com.zhipinyuntu.common.result.Result;
import com.zhipinyuntu.talent.coach.service.CoachService;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.util.List;
import java.util.Map;

/**
 * 对外识人对练 REST（/api/talent/coach/**），统一 Result 包装（TTS/音频二进制流除外）。
 */
@RestController
@RequestMapping("/api/talent/coach")
public class CoachController {

    private final CoachService coachService;

    public CoachController(CoachService coachService) {
        this.coachService = coachService;
    }

    @GetMapping("/scenarios")
    public Result<List<Map<String, Object>>> scenarios(@RequestParam(required = false) String jobFamily) {
        return Result.ok(coachService.listScenarios(jobFamily));
    }

    @GetMapping("/candidates")
    public Result<List<Map<String, Object>>> candidates(@RequestParam(required = false) String jobFamily) {
        return Result.ok(coachService.listCandidates(jobFamily));
    }

    @PostMapping("/candidates/parse-resume")
    public Result<Map<String, Object>> parseResume(@RequestParam("file") MultipartFile file) {
        return Result.ok(coachService.parseResume(file));
    }

    @PostMapping("/candidates")
    public Result<Map<String, Object>> createCandidate(@RequestBody(required = false) Map<String, Object> body) {
        return Result.ok(coachService.createCandidate(body));
    }

    @GetMapping("/sessions")
    public Result<PageResult<Map<String, Object>>> sessions(
            @RequestParam(required = false) String status,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "10") int pageSize,
            @RequestParam(required = false) String scope) {
        return Result.ok(coachService.listSessions(status, page, pageSize, scope));
    }

    @PostMapping("/sessions")
    public Result<Map<String, Object>> createSession(
            @RequestBody(required = false) Map<String, Object> body,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey) {
        return Result.ok(coachService.createSession(body, idempotencyKey));
    }

    @PostMapping("/sessions/{id}/start")
    public Result<Map<String, Object>> start(@PathVariable("id") long id) {
        return Result.ok(coachService.startSession(id));
    }

    @GetMapping("/sessions/{id}")
    public Result<Map<String, Object>> getSession(@PathVariable("id") long id) {
        return Result.ok(coachService.getSession(id));
    }

    @PostMapping("/sessions/{id}/transcribe")
    public Result<Map<String, Object>> transcribe(@PathVariable("id") long id,
                                                 @RequestParam("file") MultipartFile file) {
        return Result.ok(coachService.transcribe(id, file));
    }

    @PostMapping("/sessions/{id}/turns")
    public Result<Map<String, Object>> turns(@PathVariable("id") long id,
                                             @RequestBody(required = false) Map<String, Object> body) {
        return Result.ok(coachService.submitTurn(id, body));
    }

    @PostMapping("/sessions/{id}/tts")
    public ResponseEntity<byte[]> tts(@PathVariable("id") long id,
                                      @RequestBody(required = false) Map<String, Object> body) {
        byte[] wav = coachService.tts(id, body);
        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType("audio/wav"))
                .contentLength(wav.length)
                .cacheControl(CacheControl.noStore())
                .body(wav);
    }

    @GetMapping("/sessions/{id}/audio")
    public ResponseEntity<byte[]> audio(@PathVariable("id") long id,
                                        @RequestParam(required = false) String key,
                                        @RequestParam(required = false) String kind) {
        CoachService.AudioPayload audio = coachService.audio(id, key, kind);
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_TYPE, audio.contentType())
                .contentLength(audio.data().length)
                .cacheControl(CacheControl.noStore())
                .body(audio.data());
    }

    @PostMapping("/sessions/{id}/finish")
    public Result<Map<String, Object>> finish(@PathVariable("id") long id,
                                              @RequestBody(required = false) Map<String, Object> body) {
        return Result.ok(coachService.finish(id, body));
    }

    @PostMapping("/sessions/{id}/abort")
    public Result<Map<String, Object>> abort(@PathVariable("id") long id,
                                             @RequestBody(required = false) Map<String, Object> body) {
        return Result.ok(coachService.abort(id, body));
    }

    @PostMapping("/sessions/{id}/report/retry")
    public Result<Map<String, Object>> retryReport(@PathVariable("id") long id) {
        return Result.ok(coachService.retryReport(id));
    }

    @PostMapping("/sessions/{id}/report/resume")
    public Result<Map<String, Object>> resumeReport(@PathVariable("id") long id,
                                                    @RequestBody(required = false) Map<String, Object> body) {
        return Result.ok(coachService.resumeReport(id, body));
    }

    @GetMapping("/sessions/{id}/report")
    public Result<Map<String, Object>> report(@PathVariable("id") long id) {
        return Result.ok(coachService.getReport(id));
    }

    @PostMapping("/sessions/{id}/reviews")
    public Result<Map<String, Object>> reviews(@PathVariable("id") long id,
                                               @RequestBody(required = false) Map<String, Object> body) {
        return Result.ok(coachService.addReview(id, body));
    }
}
