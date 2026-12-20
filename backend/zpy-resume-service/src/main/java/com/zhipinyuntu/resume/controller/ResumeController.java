package com.zhipinyuntu.resume.controller;

import com.zhipinyuntu.common.auth.AuthUser;
import com.zhipinyuntu.common.auth.UserContext;
import com.zhipinyuntu.common.result.PageResult;
import com.zhipinyuntu.common.result.Result;
import com.zhipinyuntu.resume.dto.AttachmentParseResponse;
import com.zhipinyuntu.resume.dto.ResumeRequest;
import com.zhipinyuntu.resume.dto.ResumeResponse;
import com.zhipinyuntu.resume.dto.TalentRecommendResponse;
import com.zhipinyuntu.resume.dto.TalentSummary;
import com.zhipinyuntu.resume.dto.VisibilityRequest;
import com.zhipinyuntu.resume.dto.VisibilityResponse;
import com.zhipinyuntu.resume.service.ResumeAttachmentService;
import com.zhipinyuntu.resume.service.ResumeService;
import com.zhipinyuntu.resume.service.TalentRecommendService;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.util.List;
import java.util.Map;

/**
 * 简历接口（M1_CONTRACTS §5 {@code /api/resume}）。
 *
 * <p>除附件解析外均要求登录（AuthInterceptor 校验 JWT 并写入 {@link UserContext}）；
 * 归属校验在 {@link ResumeService} 内完成（本人 / ADMIN），越权返回 20003。</p>
 *
 * @author zhipinyuntu
 */
@RestController
@RequestMapping("/api/resume")
public class ResumeController {

    private final ResumeService resumeService;
    private final ResumeAttachmentService attachmentService;
    private final TalentRecommendService talentRecommendService;

    public ResumeController(ResumeService resumeService, ResumeAttachmentService attachmentService,
                            TalentRecommendService talentRecommendService) {
        this.resumeService = resumeService;
        this.attachmentService = attachmentService;
        this.talentRecommendService = talentRecommendService;
    }

    /**
     * 本人简历列表（默认简历排前）。
     */
    @GetMapping("/resumes/mine")
    public Result<List<ResumeResponse>> listMine() {
        return Result.ok(resumeService.listMine(UserContext.requireUid()));
    }

    /**
     * 创建简历（首份自动 isDefault=true）；body 为除 {@code _id/userId/isDefault} 外字段。
     */
    @PostMapping("/resumes")
    public Result<ResumeResponse> create(@RequestBody ResumeRequest request) {
        return Result.ok(resumeService.create(UserContext.requireUid(), request));
    }

    /**
     * 更新简历（本人）；非本人 20003，不存在 41001。
     */
    @PutMapping("/resumes/{id}")
    public Result<ResumeResponse> update(@PathVariable("id") String id, @RequestBody ResumeRequest request) {
        return Result.ok(resumeService.update(UserContext.requireUid(), id, request));
    }

    /**
     * 单份简历（本人或 ADMIN）。
     */
    @GetMapping("/resumes/{id}")
    public Result<ResumeResponse> get(@PathVariable("id") String id) {
        AuthUser user = UserContext.require();
        return Result.ok(resumeService.get(user.uid(), user.role(), id));
    }

    /**
     * 设为默认简历（本人，M4_CONTRACTS §2）：同用户其余置 false；不存在 41001，非本人 20003；返回简历对象。
     */
    @PostMapping("/resumes/{id}/default")
    public Result<ResumeResponse> setDefault(@PathVariable("id") String id) {
        return Result.ok(resumeService.setDefault(UserContext.requireUid(), id));
    }

    /**
     * 设置简历可见性（本人，M4_CONTRACTS §2）：body {@code {visibility}}，非法枚举 10002；返回 {@code {id, visibility}}。
     */
    @PutMapping("/resumes/{id}/visibility")
    public Result<VisibilityResponse> setVisibility(@PathVariable("id") String id,
                                                    @RequestBody(required = false) VisibilityRequest request) {
        return Result.ok(resumeService.setVisibility(UserContext.requireUid(), id,
                request == null ? null : request.visibility()));
    }

    /**
     * HR 人才搜索（M4_CONTRACTS §2）：仅 HR 角色（其他 20003）；仅检索 OPEN_TO_RECOMMEND 简历，返回脱敏摘要分页。
     */
    @GetMapping("/talent/search")
    public Result<PageResult<TalentSummary>> talentSearch(
            @RequestParam(value = "keyword", required = false) String keyword,
            @RequestParam(value = "city", required = false) String city,
            @RequestParam(value = "category", required = false) String category,
            @RequestParam(value = "page", defaultValue = "1") int page,
            @RequestParam(value = "pageSize", defaultValue = "10") int pageSize) {
        AuthUser user = UserContext.require();
        return Result.ok(resumeService.talentSearch(user.role(), keyword, city, category, page, pageSize));
    }

    /**
     * 推荐候选人（M5_CONTRACTS §2，HR-CAND-07 规则版）：仅 HR 角色（否则 20003）；jobId 缺失 / 非数字 10002；
     * 职位不存在 / 取快照失败 40010；非 PUBLISHED 职位 40002；从 OPEN_TO_RECOMMEND 简历中按关键词命中推荐。
     */
    @GetMapping("/talent/recommend")
    public Result<TalentRecommendResponse> talentRecommend(
            @RequestParam(value = "jobId", required = false) String jobId,
            @RequestParam(value = "limit", defaultValue = "10") int limit) {
        AuthUser user = UserContext.require();
        return Result.ok(talentRecommendService.recommend(user.role(), jobId, limit));
    }

    /**
     * 删除简历（本人）；删除默认简历时把最早一份设为默认。
     */
    @DeleteMapping("/resumes/{id}")
    public Result<Map<String, Object>> delete(@PathVariable("id") String id) {
        long uid = UserContext.requireUid();
        resumeService.delete(uid, id);
        return Result.ok(Map.of("id", id, "deleted", true));
    }

    /**
     * AI 简历诊断（本人）：调 AI-PRS-02，失败 41003；保存 lastDiagnosis + diagnosedAt；返回诊断结果。
     */
    @PostMapping("/resumes/{id}/diagnose")
    public Result<Map<String, Object>> diagnose(@PathVariable("id") String id) {
        return Result.ok(resumeService.diagnose(UserContext.requireUid(), id));
    }

    /**
     * 附件简历上传解析（multipart {@code file}，pdf/doc/docx ≤10MB）；存 S3 并转发 AI 解析，不落库。
     */
    @PostMapping("/attachments")
    public Result<AttachmentParseResponse> uploadAttachment(
            @RequestParam(value = "file", required = false) MultipartFile file) {
        UserContext.require();
        return Result.ok(attachmentService.uploadAndParse(file));
    }
}
