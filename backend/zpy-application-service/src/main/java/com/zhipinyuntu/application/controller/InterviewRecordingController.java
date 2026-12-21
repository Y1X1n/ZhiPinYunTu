package com.zhipinyuntu.application.controller;

import com.zhipinyuntu.application.dto.RecordingListResponse;
import com.zhipinyuntu.application.service.InterviewRecordingService;
import com.zhipinyuntu.application.service.InterviewRecordingService.RecordingFile;
import com.zhipinyuntu.common.result.Result;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 面试录音回放接口（M8_CONTRACTS §7 / HR-INT-03 {@code /api/application}；仅 HR 且属于邀约所属企业）。
 *
 * <ul>
 *   <li>GET {@code /interviews/{inviteId}/recordings}：录音列表（读 Mongo 会话 items，仅 audioKeys 非空题目）；</li>
 *   <li>GET {@code /interviews/{inviteId}/recording?key=...}：录音二进制（key 须为
 *       {@code interview/audio/{inviteId}/} 前缀，否则 10002；S3 缺失 / 异常 40051）。</li>
 * </ul>
 *
 * @author zhipinyuntu
 */
@RestController
@RequestMapping("/api/application")
public class InterviewRecordingController {

    private final InterviewRecordingService recordingService;

    public InterviewRecordingController(InterviewRecordingService recordingService) {
        this.recordingService = recordingService;
    }

    /**
     * 录音列表（HR 本企业）：SEEKER / 其他角色 20003；邀约不存在 40040；跨企业 20003；
     * 无会话 / 无录音返回 {@code {inviteId, items: []}}。
     */
    @GetMapping("/interviews/{inviteId}/recordings")
    public Result<RecordingListResponse> recordings(
            @PathVariable("inviteId") long inviteId,
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization) {
        Roles.requireHr();
        return Result.ok(recordingService.listRecordings(inviteId, authorization));
    }

    /**
     * 录音回放（HR 本企业）：返回 {@code ResponseEntity<byte[]>}（Content-Type 按扩展名，
     * {@code Content-Disposition: inline; filename="..."}）；key 非法 10002；缺失 / 异常 40051。
     */
    @GetMapping("/interviews/{inviteId}/recording")
    public ResponseEntity<byte[]> recording(
            @PathVariable("inviteId") long inviteId,
            @RequestParam(value = "key", required = false) String key,
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization) {
        Roles.requireHr();
        RecordingFile file = recordingService.downloadRecording(inviteId, key, authorization);
        String safeName = file.fileName().replaceAll("[\"\\\\\\r\\n]", "_");
        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType(file.contentType()))
                .header(HttpHeaders.CONTENT_DISPOSITION, "inline; filename=\"" + safeName + "\"")
                .body(file.data());
    }
}
