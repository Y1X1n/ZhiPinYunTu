package com.zhipinyuntu.application.controller;

import com.zhipinyuntu.application.dto.AnswerRequest;
import com.zhipinyuntu.application.dto.AnswerResponse;
import com.zhipinyuntu.application.dto.SessionView;
import com.zhipinyuntu.application.dto.TranscribeResponse;
import com.zhipinyuntu.application.service.InterviewRoomService;
import com.zhipinyuntu.common.result.Result;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

/**
 * AI 面试房间接口（M2_CONTRACTS §1.3 {@code /api/application}；仅 SEEKER 本人）。
 *
 * <ul>
 *   <li>POST {@code /interviews/{inviteId}/start}：进入面试房间（建或复用会话，断点恢复幂等）；</li>
 *   <li>GET {@code /interviews/{inviteId}/session}：查询当前会话视图（不含评分 / 报告）；</li>
 *   <li>POST {@code /interviews/{inviteId}/answers}：提交主问题 / 追问作答；</li>
 *   <li>POST {@code /interviews/{inviteId}/transcribe}：上传录音转写（multipart {@code file}，≤5MB）。</li>
 * </ul>
 *
 * @author zhipinyuntu
 */
@RestController
@RequestMapping("/api/application")
public class InterviewRoomController {

    private final InterviewRoomService roomService;

    public InterviewRoomController(InterviewRoomService roomService) {
        this.roomService = roomService;
    }

    /**
     * 进入 AI 面试房间（SEEKER 本人）：状态 / 截止 / 题目就绪校验，投递 INVITED→INTERVIEWING + timeline。
     */
    @PostMapping("/interviews/{inviteId}/start")
    public Result<SessionView> start(@PathVariable("inviteId") long inviteId) {
        long seekerUid = Roles.requireSeeker();
        return Result.ok(roomService.start(seekerUid, inviteId));
    }

    /**
     * 查询当前面试会话视图（SEEKER 本人）：无会话 40044；已过期 40042。
     */
    @GetMapping("/interviews/{inviteId}/session")
    public Result<SessionView> session(@PathVariable("inviteId") long inviteId) {
        long seekerUid = Roles.requireSeeker();
        return Result.ok(roomService.getSession(seekerUid, inviteId));
    }

    /**
     * 提交作答（SEEKER 本人）：body {@code {questionIndex, text, isFollowup?}}。
     */
    @PostMapping("/interviews/{inviteId}/answers")
    public Result<AnswerResponse> answer(@PathVariable("inviteId") long inviteId,
                                         @RequestBody(required = false) AnswerRequest request) {
        long seekerUid = Roles.requireSeeker();
        return Result.ok(roomService.answer(seekerUid, inviteId, request));
    }

    /**
     * 录音转写（SEEKER 本人）：multipart {@code file}（wav/webm/mp3 ≤5MB）；AI 未配置 / 失败 → 50002。
     */
    @PostMapping("/interviews/{inviteId}/transcribe")
    public Result<TranscribeResponse> transcribe(@PathVariable("inviteId") long inviteId,
                                                 @RequestParam(value = "file", required = false) MultipartFile file) {
        long seekerUid = Roles.requireSeeker();
        return Result.ok(roomService.transcribe(seekerUid, inviteId, file));
    }
}
