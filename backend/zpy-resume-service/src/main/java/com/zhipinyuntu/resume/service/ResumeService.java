package com.zhipinyuntu.resume.service;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.zhipinyuntu.common.error.BizException;
import com.zhipinyuntu.common.error.CommonErrorCode;
import com.zhipinyuntu.resume.client.AiClient;
import com.zhipinyuntu.resume.domain.ResumeDocument;
import com.zhipinyuntu.resume.dto.ResumeRequest;
import com.zhipinyuntu.resume.dto.ResumeResponse;
import com.zhipinyuntu.resume.error.ResumeErrorCode;
import com.zhipinyuntu.resume.repository.ResumeRepository;
import org.springframework.stereotype.Service;

import java.time.OffsetDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 简历管理业务（M1_CONTRACTS §5，MongoDB 集合 resumes）。
 *
 * <ul>
 *   <li>本人简历列表（默认简历排前）、创建（首份自动默认）、更新（本人）、查看（本人或 ADMIN）、
 *       删除（本人；删除默认简历时把最早一份设为默认）；</li>
 *   <li>AI 诊断：调用 AI-PRS-02，失败 41003；成功保存 {@code lastDiagnosis + diagnosedAt}。</li>
 * </ul>
 *
 * @author zhipinyuntu
 */
@Service
public class ResumeService {

    /** 管理端角色：可查看任意简历。 */
    public static final String ROLE_ADMIN = "ADMIN";

    private final ResumeRepository resumeRepository;
    private final AiClient aiClient;
    private final ObjectMapper objectMapper;

    public ResumeService(ResumeRepository resumeRepository, AiClient aiClient, ObjectMapper objectMapper) {
        this.resumeRepository = resumeRepository;
        this.aiClient = aiClient;
        this.objectMapper = objectMapper;
    }

    /**
     * 本人简历列表（默认简历排前）。
     */
    public List<ResumeResponse> listMine(long uid) {
        return resumeRepository.findByUserId(uid).stream()
                .map(ResumeResponse::from)
                .toList();
    }

    /**
     * 创建简历：首份自动 {@code isDefault=true}；返回完整简历（{@code id} 为 UUID）。
     */
    public ResumeResponse create(long uid, ResumeRequest request) {
        boolean first = resumeRepository.countByUserId(uid) == 0;
        String now = OffsetDateTime.now().toString();
        ResumeDocument doc = new ResumeDocument();
        doc.setId(UUID.randomUUID().toString());
        doc.setUserId(uid);
        doc.setIsDefault(first);
        applyRequest(doc, request);
        doc.setCreatedAt(now);
        doc.setUpdatedAt(now);
        return ResumeResponse.from(resumeRepository.save(doc));
    }

    /**
     * 更新简历（仅本人；非本人 20003，不存在 41001）；保留 {@code isDefault/lastDiagnosis/diagnosedAt/createdAt}。
     */
    public ResumeResponse update(long uid, String id, ResumeRequest request) {
        ResumeDocument doc = requireOwned(uid, id);
        applyRequest(doc, request);
        doc.setUpdatedAt(OffsetDateTime.now().toString());
        return ResumeResponse.from(resumeRepository.save(doc));
    }

    /**
     * 查看单份简历：本人或 ADMIN；其他 20003；不存在 41001。
     */
    public ResumeResponse get(long uid, String role, String id) {
        ResumeDocument doc = resumeRepository.findById(id)
                .orElseThrow(() -> new BizException(ResumeErrorCode.RESUME_NOT_FOUND));
        if (!ROLE_ADMIN.equals(role) && doc.getUserId() != uid) {
            throw new BizException(CommonErrorCode.FORBIDDEN);
        }
        return ResumeResponse.from(doc);
    }

    /**
     * 删除简历（仅本人）；若删除的是默认简历，则把该用户最早创建的一份剩余简历设为默认。
     */
    public void delete(long uid, String id) {
        ResumeDocument doc = requireOwned(uid, id);
        boolean wasDefault = doc.getIsDefault();
        resumeRepository.deleteById(doc.getId());
        if (!wasDefault) {
            return;
        }
        resumeRepository.findEarliestByUserId(uid).ifPresent(next -> {
            next.setIsDefault(true);
            next.setUpdatedAt(OffsetDateTime.now().toString());
            resumeRepository.save(next);
        });
    }

    /**
     * AI 简历诊断（本人）：调 AI-PRS-02；成功保存 {@code lastDiagnosis + diagnosedAt} 并返回诊断结果；
     * AI 失败 → 41003（不修改已有诊断）。
     */
    public Map<String, Object> diagnose(long uid, String id) {
        ResumeDocument doc = requireOwned(uid, id);
        Map<String, Object> resumeJson = objectMapper.convertValue(
                ResumeResponse.from(doc), new TypeReference<Map<String, Object>>() {
                });
        Map<String, Object> diagnosis;
        try {
            diagnosis = aiClient.diagnose(resumeJson);
        } catch (BizException ex) {
            if (ex.getCode() == ResumeErrorCode.AI_DIAGNOSE_FAILED.code()) {
                throw ex;
            }
            throw new BizException(ResumeErrorCode.AI_DIAGNOSE_FAILED);
        } catch (RuntimeException ex) {
            throw new BizException(ResumeErrorCode.AI_DIAGNOSE_FAILED);
        }
        String now = OffsetDateTime.now().toString();
        doc.setLastDiagnosis(new LinkedHashMap<>(diagnosis));
        doc.setDiagnosedAt(now);
        doc.setUpdatedAt(now);
        resumeRepository.save(doc);
        return diagnosis;
    }

    /**
     * 读取简历并校验归属（不存在 41001，非本人 20003）。
     */
    private ResumeDocument requireOwned(long uid, String id) {
        ResumeDocument doc = resumeRepository.findById(id)
                .orElseThrow(() -> new BizException(ResumeErrorCode.RESUME_NOT_FOUND));
        if (doc.getUserId() != uid) {
            throw new BizException(CommonErrorCode.FORBIDDEN);
        }
        return doc;
    }

    private static void applyRequest(ResumeDocument doc, ResumeRequest request) {
        if (request == null) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "请求体不能为空");
        }
        doc.setBasic(request.basic());
        doc.setIntent(request.intent());
        doc.setEducations(request.educations() == null ? List.of() : request.educations());
        doc.setExperiences(request.experiences() == null ? List.of() : request.experiences());
        doc.setProjects(request.projects() == null ? List.of() : request.projects());
        doc.setSkills(request.skills() == null ? List.of() : request.skills());
        doc.setSelfEvaluation(request.selfEvaluation() == null ? "" : request.selfEvaluation());
        doc.setAttachment(request.attachment());
    }
}
