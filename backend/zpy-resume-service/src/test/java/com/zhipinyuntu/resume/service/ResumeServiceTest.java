package com.zhipinyuntu.resume.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.zhipinyuntu.common.error.BizException;
import com.zhipinyuntu.resume.client.AiClient;
import com.zhipinyuntu.resume.domain.Attachment;
import com.zhipinyuntu.resume.domain.BasicInfo;
import com.zhipinyuntu.resume.domain.Education;
import com.zhipinyuntu.resume.domain.Experience;
import com.zhipinyuntu.resume.domain.Intent;
import com.zhipinyuntu.resume.domain.Project;
import com.zhipinyuntu.resume.domain.ResumeDocument;
import com.zhipinyuntu.resume.dto.ResumeRequest;
import com.zhipinyuntu.resume.dto.ResumeResponse;
import com.zhipinyuntu.resume.repository.ResumeRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * ResumeService 单测：首份自动默认、归属校验（20003）、不存在（41001）、
 * 删除默认简历回补最早一份、AI 诊断成功保存 / 失败 41003。
 */
@ExtendWith(MockitoExtension.class)
class ResumeServiceTest {

    private static final long UID = 11L;
    private static final String RESUME_ID = "11111111-1111-1111-1111-111111111111";

    @Mock
    private ResumeRepository resumeRepository;

    @Mock
    private AiClient aiClient;

    private ResumeService service;

    @BeforeEach
    void setUp() {
        service = new ResumeService(resumeRepository, aiClient, new ObjectMapper());
    }

    private static ResumeDocument doc(String id, long userId, boolean isDefault, String createdAt) {
        ResumeDocument d = new ResumeDocument();
        d.setId(id);
        d.setUserId(userId);
        d.setIsDefault(isDefault);
        d.setBasic(new BasicInfo("张三", "13900000000", "zs@example.com", null, null));
        d.setIntent(new Intent("上海", "Java开发", 15000, 25000, "FULL_TIME"));
        d.setSkills(List.of("Java", "Spring Boot"));
        d.setSelfEvaluation("踏实肯干");
        d.setCreatedAt(createdAt);
        d.setUpdatedAt(createdAt);
        return d;
    }

    private static ResumeRequest request() {
        return new ResumeRequest(
                new BasicInfo("李四", "13800000000", "ls@example.com", "男", "1998-01-01"),
                new Intent("北京", "后端开发", 20000, 30000, "FULL_TIME"),
                List.of(new Education("某大学", "计算机", "本科", "2016-09", "2020-06")),
                List.of(new Experience("某公司", "Java工程师", "2020-07", "2023-06", "负责后端")),
                List.of(new Project("某项目", "负责人", "2022-01", "2022-12", "架构设计")),
                List.of("Java", "MySQL"),
                "自我评价",
                new Attachment("resume/attachments/a.pdf", "a.pdf"));
    }

    @Test
    void listMine_mapsDocuments() {
        when(resumeRepository.findByUserId(UID)).thenReturn(List.of(
                doc("a", UID, true, "2026-01-01T00:00:00+08:00"),
                doc("b", UID, false, "2026-01-02T00:00:00+08:00")));

        List<ResumeResponse> list = service.listMine(UID);

        assertThat(list).hasSize(2);
        assertThat(list.get(0).id()).isEqualTo("a");
        assertThat(list.get(0).isDefault()).isTrue();
        assertThat(list.get(1).isDefault()).isFalse();
        assertThat(list.get(0).skills()).containsExactly("Java", "Spring Boot");
    }

    @Test
    void create_firstResume_isDefaultTrueAndUuidId() {
        when(resumeRepository.countByUserId(UID)).thenReturn(0L);
        when(resumeRepository.save(any(ResumeDocument.class))).thenAnswer(inv -> inv.getArgument(0));

        ResumeResponse resp = service.create(UID, request());

        ArgumentCaptor<ResumeDocument> captor = ArgumentCaptor.forClass(ResumeDocument.class);
        verify(resumeRepository).save(captor.capture());
        ResumeDocument saved = captor.getValue();
        assertThat(saved.getId()).matches("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}");
        assertThat(saved.getUserId()).isEqualTo(UID);
        assertThat(saved.getIsDefault()).isTrue();
        assertThat(saved.getCreatedAt()).isNotBlank();
        assertThat(saved.getUpdatedAt()).isEqualTo(saved.getCreatedAt());
        assertThat(resp.id()).isEqualTo(saved.getId());
        assertThat(resp.isDefault()).isTrue();
        assertThat(resp.basic().getName()).isEqualTo("李四");
        assertThat(resp.educations()).hasSize(1);
        assertThat(resp.lastDiagnosis()).isNull();
    }

    @Test
    void create_secondResume_isDefaultFalse_andNullListsNormalized() {
        when(resumeRepository.countByUserId(UID)).thenReturn(1L);
        when(resumeRepository.save(any(ResumeDocument.class))).thenAnswer(inv -> inv.getArgument(0));
        ResumeRequest sparse = new ResumeRequest(new BasicInfo("王五", null, null, null, null),
                null, null, null, null, null, null, null);

        ResumeResponse resp = service.create(UID, sparse);

        assertThat(resp.isDefault()).isFalse();
        assertThat(resp.educations()).isEmpty();
        assertThat(resp.experiences()).isEmpty();
        assertThat(resp.projects()).isEmpty();
        assertThat(resp.skills()).isEmpty();
        assertThat(resp.selfEvaluation()).isEmpty();
        assertThat(resp.attachment()).isNull();
    }

    @Test
    void update_missingResume_throws41001() {
        when(resumeRepository.findById(RESUME_ID)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.update(UID, RESUME_ID, request()))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(41001));
    }

    @Test
    void update_notOwner_throws20003() {
        when(resumeRepository.findById(RESUME_ID))
                .thenReturn(Optional.of(doc(RESUME_ID, 999L, true, "2026-01-01T00:00:00+08:00")));
        assertThatThrownBy(() -> service.update(UID, RESUME_ID, request()))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(20003));
        verify(resumeRepository, never()).save(any());
    }

    @Test
    void update_owner_updatesEditableFieldsAndPreservesServerFields() {
        ResumeDocument existing = doc(RESUME_ID, UID, true, "2026-01-01T00:00:00+08:00");
        existing.setLastDiagnosis(Map.of("completenessScore", 60));
        existing.setDiagnosedAt("2026-01-02T00:00:00+08:00");
        when(resumeRepository.findById(RESUME_ID)).thenReturn(Optional.of(existing));
        when(resumeRepository.save(any(ResumeDocument.class))).thenAnswer(inv -> inv.getArgument(0));

        ResumeResponse resp = service.update(UID, RESUME_ID, request());

        assertThat(resp.id()).isEqualTo(RESUME_ID);
        assertThat(resp.basic().getName()).isEqualTo("李四");
        assertThat(resp.isDefault()).isTrue();
        assertThat(resp.lastDiagnosis()).containsEntry("completenessScore", 60);
        assertThat(resp.diagnosedAt()).isEqualTo("2026-01-02T00:00:00+08:00");
        assertThat(resp.createdAt()).isEqualTo("2026-01-01T00:00:00+08:00");
        assertThat(resp.updatedAt()).isNotEqualTo("2026-01-01T00:00:00+08:00");
    }

    @Test
    void get_owner_ok() {
        when(resumeRepository.findById(RESUME_ID))
                .thenReturn(Optional.of(doc(RESUME_ID, UID, true, "2026-01-01T00:00:00+08:00")));
        assertThat(service.get(UID, "SEEKER", RESUME_ID).id()).isEqualTo(RESUME_ID);
    }

    @Test
    void get_admin_canViewOthers() {
        when(resumeRepository.findById(RESUME_ID))
                .thenReturn(Optional.of(doc(RESUME_ID, 999L, true, "2026-01-01T00:00:00+08:00")));
        assertThat(service.get(1L, "ADMIN", RESUME_ID).userId()).isEqualTo(999L);
    }

    @Test
    void get_otherSeeker_throws20003() {
        when(resumeRepository.findById(RESUME_ID))
                .thenReturn(Optional.of(doc(RESUME_ID, 999L, true, "2026-01-01T00:00:00+08:00")));
        assertThatThrownBy(() -> service.get(UID, "SEEKER", RESUME_ID))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(20003));
    }

    @Test
    void get_missing_throws41001() {
        when(resumeRepository.findById(RESUME_ID)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.get(UID, "SEEKER", RESUME_ID))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(41001));
    }

    @Test
    void delete_notOwner_throws20003() {
        when(resumeRepository.findById(RESUME_ID))
                .thenReturn(Optional.of(doc(RESUME_ID, 999L, true, "2026-01-01T00:00:00+08:00")));
        assertThatThrownBy(() -> service.delete(UID, RESUME_ID))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(20003));
        verify(resumeRepository, never()).deleteById(any());
    }

    @Test
    void delete_default_promotesEarliestRemainingResume() {
        ResumeDocument current = doc(RESUME_ID, UID, true, "2026-01-03T00:00:00+08:00");
        ResumeDocument earliest = doc("earliest", UID, false, "2026-01-01T00:00:00+08:00");
        when(resumeRepository.findById(RESUME_ID)).thenReturn(Optional.of(current));
        when(resumeRepository.findEarliestByUserId(UID)).thenReturn(Optional.of(earliest));
        when(resumeRepository.save(any(ResumeDocument.class))).thenAnswer(inv -> inv.getArgument(0));

        service.delete(UID, RESUME_ID);

        verify(resumeRepository).deleteById(RESUME_ID);
        ArgumentCaptor<ResumeDocument> captor = ArgumentCaptor.forClass(ResumeDocument.class);
        verify(resumeRepository).save(captor.capture());
        assertThat(captor.getValue().getId()).isEqualTo("earliest");
        assertThat(captor.getValue().getIsDefault()).isTrue();
    }

    @Test
    void delete_nonDefault_doesNotPromote() {
        when(resumeRepository.findById(RESUME_ID))
                .thenReturn(Optional.of(doc(RESUME_ID, UID, false, "2026-01-03T00:00:00+08:00")));

        service.delete(UID, RESUME_ID);

        verify(resumeRepository).deleteById(RESUME_ID);
        verify(resumeRepository, never()).findEarliestByUserId(any(Long.class));
        verify(resumeRepository, never()).save(any());
    }

    @Test
    void delete_default_lastResume_noPromotion() {
        when(resumeRepository.findById(RESUME_ID))
                .thenReturn(Optional.of(doc(RESUME_ID, UID, true, "2026-01-03T00:00:00+08:00")));
        when(resumeRepository.findEarliestByUserId(UID)).thenReturn(Optional.empty());

        service.delete(UID, RESUME_ID);

        verify(resumeRepository).deleteById(RESUME_ID);
        verify(resumeRepository, never()).save(any());
    }

    @Test
    void diagnose_success_savesLastDiagnosisAndReturnsIt() {
        ResumeDocument existing = doc(RESUME_ID, UID, true, "2026-01-01T00:00:00+08:00");
        when(resumeRepository.findById(RESUME_ID)).thenReturn(Optional.of(existing));
        when(resumeRepository.save(any(ResumeDocument.class))).thenAnswer(inv -> inv.getArgument(0));
        Map<String, Object> diagnosis = Map.of(
                "completenessScore", 78,
                "issues", List.of(Map.of("severity", "LOW", "field", "selfEvaluation", "message", "可更具体")),
                "suggestions", List.of(),
                "matchAdvice", "建议投递 Java 后端岗位",
                "summary", "整体完整");
        when(aiClient.diagnose(any())).thenReturn(diagnosis);

        Map<String, Object> result = service.diagnose(UID, RESUME_ID);

        assertThat(result).containsEntry("completenessScore", 78);
        @SuppressWarnings("unchecked")
        ArgumentCaptor<Map<String, Object>> reqCaptor = ArgumentCaptor.forClass(Map.class);
        verify(aiClient).diagnose(reqCaptor.capture());
        assertThat(reqCaptor.getValue()).containsKeys("id", "basic", "intent", "skills");
        ArgumentCaptor<ResumeDocument> docCaptor = ArgumentCaptor.forClass(ResumeDocument.class);
        verify(resumeRepository).save(docCaptor.capture());
        assertThat(docCaptor.getValue().getLastDiagnosis()).containsEntry("completenessScore", 78);
        assertThat(docCaptor.getValue().getDiagnosedAt()).isNotBlank();
    }

    @Test
    void diagnose_aiFailure_throws41003_andKeepsOldDiagnosis() {
        ResumeDocument existing = doc(RESUME_ID, UID, true, "2026-01-01T00:00:00+08:00");
        existing.setLastDiagnosis(Map.of("completenessScore", 50));
        existing.setDiagnosedAt("2026-01-02T00:00:00+08:00");
        when(resumeRepository.findById(RESUME_ID)).thenReturn(Optional.of(existing));
        when(aiClient.diagnose(any())).thenThrow(new BizException(com.zhipinyuntu.common.error.CommonErrorCode.SERVICE_UNAVAILABLE));

        assertThatThrownBy(() -> service.diagnose(UID, RESUME_ID))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(41003));
        verify(resumeRepository, never()).save(any());
        assertThat(existing.getLastDiagnosis()).containsEntry("completenessScore", 50);
    }

    @Test
    void diagnose_notOwner_throws20003() {
        when(resumeRepository.findById(RESUME_ID))
                .thenReturn(Optional.of(doc(RESUME_ID, 999L, true, "2026-01-01T00:00:00+08:00")));
        assertThatThrownBy(() -> service.diagnose(UID, RESUME_ID))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(20003));
        verify(aiClient, never()).diagnose(any());
    }
}
