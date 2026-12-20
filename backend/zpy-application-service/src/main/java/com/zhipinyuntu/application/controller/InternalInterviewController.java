package com.zhipinyuntu.application.controller;

import com.zhipinyuntu.application.dto.QuestionsPutRequest;
import com.zhipinyuntu.application.dto.QuestionsPutResponse;
import com.zhipinyuntu.application.dto.ReportPostRequest;
import com.zhipinyuntu.application.dto.ReportPostResponse;
import com.zhipinyuntu.application.service.InterviewInviteService;
import com.zhipinyuntu.common.auth.InternalApi;
import com.zhipinyuntu.common.result.Result;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 面试邀约内部接口（{@code @InternalApi}，X-Internal-Token；hub-service 调用，不经网关对外暴露；
 * M2_CONTRACTS §1.2）。
 *
 * @author zhipinyuntu
 */
@RestController
@RequestMapping("/api/application/internal/interview-invites")
public class InternalInterviewController {

    private final InterviewInviteService inviteService;

    public InternalInterviewController(InterviewInviteService inviteService) {
        this.inviteService = inviteService;
    }

    /**
     * 回写 AI 出题结果：body {@code {questions:[{index, text, dimension, difficulty?}]}}；
     * 仅当邀约仍 CONFIRMED 时生效（其他状态幂等返回成功不写入）；返回 {@code {id, questionsReady}}。
     */
    @InternalApi
    @PutMapping("/{id}/questions")
    public Result<QuestionsPutResponse> putQuestions(@PathVariable("id") long id,
                                                     @RequestBody(required = false) QuestionsPutRequest request) {
        return Result.ok(inviteService.putQuestions(id, request));
    }

    /**
     * 回写面试评估报告：body {@code {report: {...}, itemScores:[...]}}；写 Mongo 会话文档 report / itemScores、
     * 置 report_ready=true（幂等）、追加 timeline 并通知 HR 与候选人；返回 {@code {id, reportReady:true}}。
     */
    @InternalApi
    @PostMapping("/{id}/report")
    public Result<ReportPostResponse> postReport(@PathVariable("id") long id,
                                                 @RequestBody(required = false) ReportPostRequest request) {
        return Result.ok(inviteService.postReport(id, request));
    }
}
