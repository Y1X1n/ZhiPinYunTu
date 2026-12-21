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
import com.zhipinyuntu.resume.domain.ResumeVisibility;
import com.zhipinyuntu.resume.dto.ResumeRequest;
import com.zhipinyuntu.resume.dto.ResumeResponse;
import com.zhipinyuntu.resume.dto.VisibilityResponse;
import com.zhipinyuntu.resume.repository.ResumeRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * ResumeService 单测：首份自动默认、归属校验（20003）、不存在（41001）、
 * 删除默认简历回补最早一份、AI 诊断成功保存 / 失败 41003；
 * M4：visibility 缺省归一 / 创建忽略请求 visibility / PUT 保留服务器 visibility、
 * 设默认唯一性（先全部 false 再置 true）、visibility 枚举校验与幂等返回；
 * M8：create / update / setDefault / setVisibility 成功后 best-effort 向量写入（含最新 visibility），
 * delete 后移除向量，embed / remove 抛错不影响主流程与返回。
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
        return requestWithVisibility(null);
    }

    private static ResumeRequest requestWithVisibility(String visibility) {
        return new ResumeRequest(
                new BasicInfo("李四", "13800000000", "ls@example.com", "男", "1998-01-01"),
                new Intent("北京", "后端开发", 20000, 30000, "FULL_TIME"),
                List.of(new Education("某大学", "计算机", "本科", "2016-09", "2020-06")),
                List.of(new Experience("某公司", "Java工程师", "2020-07", "2023-06", "负责后端")),
                List.of(new Project("某项目", "负责人", "2022-01", "2022-12", "架构设计")),
                List.of("Java", "MySQL"),
                "自我评价",
                new Attachment("resume/attachments/a.pdf", "a.pdf"),
                visibility);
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
        // 历史文档缺省 visibility → 输出 APPLICATIONS_ONLY
        assertThat(list.get(0).visibility()).isEqualTo("APPLICATIONS_ONLY");
        assertThat(list.get(1).visibility()).isEqualTo("APPLICATIONS_ONLY");
    }

    @Test
    void listMine_normalizesVisibilityValues() {
        ResumeDocument open = doc("open", UID, false, "2026-01-01T00:00:00+08:00");
        open.setVisibility("OPEN_TO_RECOMMEND");
        ResumeDocument blank = doc("blank", UID, false, "2026-01-02T00:00:00+08:00");
        blank.setVisibility("");
        ResumeDocument unknown = doc("unknown", UID, false, "2026-01-03T00:00:00+08:00");
        unknown.setVisibility("SOMETHING_ELSE");
        when(resumeRepository.findByUserId(UID)).thenReturn(List.of(open, blank, unknown));

        List<ResumeResponse> list = service.listMine(UID);

        assertThat(list).extracting(ResumeResponse::visibility)
                .containsExactly("OPEN_TO_RECOMMEND", "APPLICATIONS_ONLY", "APPLICATIONS_ONLY");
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
        assertThat(saved.getVisibility()).isEqualTo("APPLICATIONS_ONLY");
        assertThat(saved.getCreatedAt()).isNotBlank();
        assertThat(saved.getUpdatedAt()).isEqualTo(saved.getCreatedAt());
        assertThat(resp.id()).isEqualTo(saved.getId());
        assertThat(resp.isDefault()).isTrue();
        assertThat(resp.visibility()).isEqualTo("APPLICATIONS_ONLY");
        assertThat(resp.basic().getName()).isEqualTo("李四");
        assertThat(resp.educations()).hasSize(1);
        assertThat(resp.lastDiagnosis()).isNull();
    }

    @Test
    void create_withVisibilityInRequest_ignoresItAndStoresApplicationsOnly() {
        when(resumeRepository.countByUserId(UID)).thenReturn(0L);
        when(resumeRepository.save(any(ResumeDocument.class))).thenAnswer(inv -> inv.getArgument(0));

        ResumeResponse resp = service.create(UID, requestWithVisibility("OPEN_TO_RECOMMEND"));

        ArgumentCaptor<ResumeDocument> captor = ArgumentCaptor.forClass(ResumeDocument.class);
        verify(resumeRepository).save(captor.capture());
        assertThat(captor.getValue().getVisibility()).isEqualTo(ResumeVisibility.APPLICATIONS_ONLY.name());
        assertThat(resp.visibility()).isEqualTo("APPLICATIONS_ONLY");
    }

    @Test
    void create_withInvalidVisibilityInRequest_ignoresItAndStoresApplicationsOnly() {
        when(resumeRepository.countByUserId(UID)).thenReturn(1L);
        when(resumeRepository.save(any(ResumeDocument.class))).thenAnswer(inv -> inv.getArgument(0));

        ResumeResponse resp = service.create(UID, requestWithVisibility("BAD_VALUE"));

        assertThat(resp.visibility()).isEqualTo("APPLICATIONS_ONLY");
        ArgumentCaptor<ResumeDocument> captor = ArgumentCaptor.forClass(ResumeDocument.class);
        verify(resumeRepository).save(captor.capture());
        assertThat(captor.getValue().getVisibility()).isEqualTo("APPLICATIONS_ONLY");
    }

    @Test
    void create_secondResume_isDefaultFalse_andNullListsNormalized() {
        when(resumeRepository.countByUserId(UID)).thenReturn(1L);
        when(resumeRepository.save(any(ResumeDocument.class))).thenAnswer(inv -> inv.getArgument(0));
        ResumeRequest sparse = new ResumeRequest(new BasicInfo("王五", null, null, null, null),
                null, null, null, null, null, null, null, null);

        ResumeResponse resp = service.create(UID, sparse);

        assertThat(resp.isDefault()).isFalse();
        assertThat(resp.visibility()).isEqualTo("APPLICATIONS_ONLY");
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
    void update_preservesServerVisibility_evenWhenRequestBodyCarriesAnother() {
        ResumeDocument existing = doc(RESUME_ID, UID, true, "2026-01-01T00:00:00+08:00");
        existing.setVisibility("OPEN_TO_RECOMMEND");
        when(resumeRepository.findById(RESUME_ID)).thenReturn(Optional.of(existing));
        when(resumeRepository.save(any(ResumeDocument.class))).thenAnswer(inv -> inv.getArgument(0));

        ResumeResponse resp = service.update(UID, RESUME_ID, requestWithVisibility("APPLICATIONS_ONLY"));

        assertThat(resp.visibility()).isEqualTo("OPEN_TO_RECOMMEND");
        ArgumentCaptor<ResumeDocument> captor = ArgumentCaptor.forClass(ResumeDocument.class);
        verify(resumeRepository).save(captor.capture());
        assertThat(captor.getValue().getVisibility()).isEqualTo("OPEN_TO_RECOMMEND");
        assertThat(captor.getValue().getIsDefault()).isTrue();
    }

    @Test
    void update_withInvalidVisibilityInRequest_stillPreservesServerVisibility() {
        ResumeDocument existing = doc(RESUME_ID, UID, true, "2026-01-01T00:00:00+08:00");
        existing.setVisibility("OPEN_TO_RECOMMEND");
        when(resumeRepository.findById(RESUME_ID)).thenReturn(Optional.of(existing));
        when(resumeRepository.save(any(ResumeDocument.class))).thenAnswer(inv -> inv.getArgument(0));

        ResumeResponse resp = service.update(UID, RESUME_ID, requestWithVisibility("NOT_A_VISIBILITY"));

        assertThat(resp.visibility()).isEqualTo("OPEN_TO_RECOMMEND");
    }

    @Test
    void update_legacyDocWithoutVisibility_reportsApplicationsOnlyAndKeepsServerValue() {
        ResumeDocument existing = doc(RESUME_ID, UID, true, "2026-01-01T00:00:00+08:00");
        assertThat(existing.getVisibility()).isNull();
        when(resumeRepository.findById(RESUME_ID)).thenReturn(Optional.of(existing));
        when(resumeRepository.save(any(ResumeDocument.class))).thenAnswer(inv -> inv.getArgument(0));

        ResumeResponse resp = service.update(UID, RESUME_ID, requestWithVisibility("OPEN_TO_RECOMMEND"));

        assertThat(resp.visibility()).isEqualTo("APPLICATIONS_ONLY");
        ArgumentCaptor<ResumeDocument> captor = ArgumentCaptor.forClass(ResumeDocument.class);
        verify(resumeRepository).save(captor.capture());
        // 不改写服务器原值（缺省即 APPLICATIONS_ONLY，更新请求里的 OPEN_TO_RECOMMEND 被忽略）
        assertThat(captor.getValue().getVisibility()).isNull();
    }

    // ---- M4：设为默认 ----

    @Test
    void setDefault_clearsOthersFirstThenSetsTarget_onlyOneDefaultRemains() {
        ResumeDocument first = doc("res-1", UID, true, "2026-01-01T00:00:00+08:00");
        ResumeDocument second = doc("res-2", UID, false, "2026-01-02T00:00:00+08:00");
        List<ResumeDocument> store = new ArrayList<>(List.of(first, second));
        when(resumeRepository.findById("res-2")).thenReturn(Optional.of(second));
        when(resumeRepository.clearDefaultFlag(UID)).thenAnswer(inv -> {
            long modified = 0;
            for (ResumeDocument d : store) {
                if (d.getIsDefault()) {
                    d.setIsDefault(false);
                    modified++;
                }
            }
            return modified;
        });
        when(resumeRepository.save(any(ResumeDocument.class))).thenAnswer(inv -> inv.getArgument(0));

        ResumeResponse resp = service.setDefault(UID, "res-2");

        assertThat(resp.id()).isEqualTo("res-2");
        assertThat(resp.isDefault()).isTrue();
        assertThat(store).filteredOn(ResumeDocument::getIsDefault)
                .extracting(ResumeDocument::getId).containsExactly("res-2");
        assertThat(first.getIsDefault()).isFalse();
        InOrder order = inOrder(resumeRepository);
        order.verify(resumeRepository).clearDefaultFlag(UID);
        order.verify(resumeRepository).save(second);
    }

    @Test
    void setDefault_onAlreadyDefault_keepsItDefault() {
        ResumeDocument only = doc("res-1", UID, true, "2026-01-01T00:00:00+08:00");
        when(resumeRepository.findById("res-1")).thenReturn(Optional.of(only));
        when(resumeRepository.clearDefaultFlag(UID)).thenReturn(0L);
        when(resumeRepository.save(any(ResumeDocument.class))).thenAnswer(inv -> inv.getArgument(0));

        ResumeResponse resp = service.setDefault(UID, "res-1");

        assertThat(resp.isDefault()).isTrue();
        assertThat(only.getIsDefault()).isTrue();
        verify(resumeRepository).clearDefaultFlag(UID);
        verify(resumeRepository).save(only);
    }

    @Test
    void setDefault_missingResume_throws41001_andTouchesNothing() {
        when(resumeRepository.findById("nope")).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.setDefault(UID, "nope"))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(41001));
        verify(resumeRepository, never()).clearDefaultFlag(anyLong());
        verify(resumeRepository, never()).save(any());
    }

    @Test
    void setDefault_notOwner_throws20003_andTouchesNothing() {
        when(resumeRepository.findById(RESUME_ID))
                .thenReturn(Optional.of(doc(RESUME_ID, 999L, true, "2026-01-01T00:00:00+08:00")));
        assertThatThrownBy(() -> service.setDefault(UID, RESUME_ID))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(20003));
        verify(resumeRepository, never()).clearDefaultFlag(anyLong());
        verify(resumeRepository, never()).save(any());
    }

    // ---- M4：可见性 ----

    @Test
    void setVisibility_openToRecommend_updatesDocAndReturnsIdAndVisibility() {
        ResumeDocument existing = doc(RESUME_ID, UID, true, "2026-01-01T00:00:00+08:00");
        existing.setVisibility("APPLICATIONS_ONLY");
        when(resumeRepository.findById(RESUME_ID)).thenReturn(Optional.of(existing));
        when(resumeRepository.save(any(ResumeDocument.class))).thenAnswer(inv -> inv.getArgument(0));

        VisibilityResponse resp = service.setVisibility(UID, RESUME_ID, "OPEN_TO_RECOMMEND");

        assertThat(resp.id()).isEqualTo(RESUME_ID);
        assertThat(resp.visibility()).isEqualTo("OPEN_TO_RECOMMEND");
        ArgumentCaptor<ResumeDocument> captor = ArgumentCaptor.forClass(ResumeDocument.class);
        verify(resumeRepository).save(captor.capture());
        assertThat(captor.getValue().getVisibility()).isEqualTo("OPEN_TO_RECOMMEND");
        assertThat(captor.getValue().getUpdatedAt()).isNotEqualTo("2026-01-01T00:00:00+08:00");
        assertThat(captor.getValue().getIsDefault()).isTrue();
    }

    @Test
    void setVisibility_backToApplicationsOnly_updatesDoc() {
        ResumeDocument existing = doc(RESUME_ID, UID, true, "2026-01-01T00:00:00+08:00");
        existing.setVisibility("OPEN_TO_RECOMMEND");
        when(resumeRepository.findById(RESUME_ID)).thenReturn(Optional.of(existing));
        when(resumeRepository.save(any(ResumeDocument.class))).thenAnswer(inv -> inv.getArgument(0));

        VisibilityResponse resp = service.setVisibility(UID, RESUME_ID, "APPLICATIONS_ONLY");

        assertThat(resp.visibility()).isEqualTo("APPLICATIONS_ONLY");
        assertThat(existing.getVisibility()).isEqualTo("APPLICATIONS_ONLY");
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"BAD", "open_to_recommend", "Applications_Only", " OPEN_TO_RECOMMEND ", "OPEN"})
    void setVisibility_invalidValue_throws10002_andTouchesNothing(String invalid) {
        assertThatThrownBy(() -> service.setVisibility(UID, RESUME_ID, invalid))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(10002));
        verifyNoInteractions(resumeRepository);
    }

    @Test
    void setVisibility_missingResume_throws41001() {
        when(resumeRepository.findById(RESUME_ID)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.setVisibility(UID, RESUME_ID, "OPEN_TO_RECOMMEND"))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(41001));
        verify(resumeRepository, never()).save(any());
    }

    @Test
    void setVisibility_notOwner_throws20003_andDoesNotSave() {
        when(resumeRepository.findById(RESUME_ID))
                .thenReturn(Optional.of(doc(RESUME_ID, 999L, true, "2026-01-01T00:00:00+08:00")));
        assertThatThrownBy(() -> service.setVisibility(UID, RESUME_ID, "OPEN_TO_RECOMMEND"))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(20003));
        verify(resumeRepository, never()).save(any());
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

    // ---- M8 §6：简历向量 best-effort ----

    @Test
    void create_embedsSavedResumeWithVisibility() {
        when(resumeRepository.countByUserId(UID)).thenReturn(0L);
        when(resumeRepository.save(any(ResumeDocument.class))).thenAnswer(inv -> inv.getArgument(0));

        ResumeResponse resp = service.create(UID, request());

        ArgumentCaptor<ResumeDocument> captor = ArgumentCaptor.forClass(ResumeDocument.class);
        verify(aiClient).embedResume(captor.capture());
        ResumeDocument embedded = captor.getValue();
        assertThat(embedded.getId()).isEqualTo(resp.id());
        assertThat(embedded.getVisibility()).isEqualTo("APPLICATIONS_ONLY");
        assertThat(embedded.getSkills()).containsExactly("Java", "MySQL");
        verify(aiClient, never()).removeResume(any());
    }

    @Test
    void update_embedsLatestDocWithPreservedVisibility() {
        ResumeDocument existing = doc(RESUME_ID, UID, true, "2026-01-01T00:00:00+08:00");
        existing.setVisibility("OPEN_TO_RECOMMEND");
        when(resumeRepository.findById(RESUME_ID)).thenReturn(Optional.of(existing));
        when(resumeRepository.save(any(ResumeDocument.class))).thenAnswer(inv -> inv.getArgument(0));

        service.update(UID, RESUME_ID, request());

        ArgumentCaptor<ResumeDocument> captor = ArgumentCaptor.forClass(ResumeDocument.class);
        verify(aiClient).embedResume(captor.capture());
        assertThat(captor.getValue().getId()).isEqualTo(RESUME_ID);
        assertThat(captor.getValue().getVisibility()).isEqualTo("OPEN_TO_RECOMMEND");
        assertThat(captor.getValue().getSkills()).containsExactly("Java", "MySQL");
    }

    @Test
    void update_embedThrows_doesNotAffectReturn() {
        ResumeDocument existing = doc(RESUME_ID, UID, true, "2026-01-01T00:00:00+08:00");
        when(resumeRepository.findById(RESUME_ID)).thenReturn(Optional.of(existing));
        when(resumeRepository.save(any(ResumeDocument.class))).thenAnswer(inv -> inv.getArgument(0));
        doThrow(new RuntimeException("vector down")).when(aiClient).embedResume(any());

        ResumeResponse resp = service.update(UID, RESUME_ID, request());

        assertThat(resp.id()).isEqualTo(RESUME_ID);
        assertThat(resp.basic().getName()).isEqualTo("李四");
        verify(aiClient).embedResume(existing);
    }

    @Test
    void setDefault_embedsSavedResumeAndSwallowsEmbedFailure() {
        ResumeDocument only = doc("res-1", UID, true, "2026-01-01T00:00:00+08:00");
        only.setVisibility("OPEN_TO_RECOMMEND");
        when(resumeRepository.findById("res-1")).thenReturn(Optional.of(only));
        when(resumeRepository.clearDefaultFlag(UID)).thenReturn(0L);
        when(resumeRepository.save(any(ResumeDocument.class))).thenAnswer(inv -> inv.getArgument(0));
        doThrow(new RuntimeException("vector down")).when(aiClient).embedResume(any());

        ResumeResponse resp = service.setDefault(UID, "res-1");

        assertThat(resp.id()).isEqualTo("res-1");
        assertThat(resp.isDefault()).isTrue();
        assertThat(resp.visibility()).isEqualTo("OPEN_TO_RECOMMEND");
        verify(aiClient).embedResume(only);
    }

    @Test
    void setVisibility_embedsWithUpdatedVisibility() {
        ResumeDocument existing = doc(RESUME_ID, UID, true, "2026-01-01T00:00:00+08:00");
        existing.setVisibility("APPLICATIONS_ONLY");
        when(resumeRepository.findById(RESUME_ID)).thenReturn(Optional.of(existing));
        when(resumeRepository.save(any(ResumeDocument.class))).thenAnswer(inv -> inv.getArgument(0));

        service.setVisibility(UID, RESUME_ID, "OPEN_TO_RECOMMEND");

        ArgumentCaptor<ResumeDocument> captor = ArgumentCaptor.forClass(ResumeDocument.class);
        verify(aiClient).embedResume(captor.capture());
        assertThat(captor.getValue().getId()).isEqualTo(RESUME_ID);
        assertThat(captor.getValue().getVisibility()).isEqualTo("OPEN_TO_RECOMMEND");
    }

    @Test
    void setVisibility_embedThrows_doesNotAffectReturn() {
        ResumeDocument existing = doc(RESUME_ID, UID, true, "2026-01-01T00:00:00+08:00");
        existing.setVisibility("OPEN_TO_RECOMMEND");
        when(resumeRepository.findById(RESUME_ID)).thenReturn(Optional.of(existing));
        when(resumeRepository.save(any(ResumeDocument.class))).thenAnswer(inv -> inv.getArgument(0));
        doThrow(new RuntimeException("vector down")).when(aiClient).embedResume(any());

        VisibilityResponse resp = service.setVisibility(UID, RESUME_ID, "APPLICATIONS_ONLY");

        assertThat(resp.visibility()).isEqualTo("APPLICATIONS_ONLY");
    }

    @Test
    void delete_removesVectorAfterDeletingDoc() {
        when(resumeRepository.findById(RESUME_ID))
                .thenReturn(Optional.of(doc(RESUME_ID, UID, true, "2026-01-03T00:00:00+08:00")));
        when(resumeRepository.findEarliestByUserId(UID)).thenReturn(Optional.empty());

        service.delete(UID, RESUME_ID);

        InOrder order = inOrder(resumeRepository, aiClient);
        order.verify(resumeRepository).deleteById(RESUME_ID);
        order.verify(aiClient).removeResume(RESUME_ID);
        verify(aiClient, never()).embedResume(any());
    }

    @Test
    void delete_removeVectorThrows_stillCompletesPromotion() {
        ResumeDocument current = doc(RESUME_ID, UID, true, "2026-01-03T00:00:00+08:00");
        ResumeDocument earliest = doc("earliest", UID, false, "2026-01-01T00:00:00+08:00");
        when(resumeRepository.findById(RESUME_ID)).thenReturn(Optional.of(current));
        when(resumeRepository.findEarliestByUserId(UID)).thenReturn(Optional.of(earliest));
        when(resumeRepository.save(any(ResumeDocument.class))).thenAnswer(inv -> inv.getArgument(0));
        doThrow(new RuntimeException("vector down")).when(aiClient).removeResume(any());

        service.delete(UID, RESUME_ID);

        verify(resumeRepository).deleteById(RESUME_ID);
        verify(resumeRepository).save(earliest);
        assertThat(earliest.getIsDefault()).isTrue();
    }

    @Test
    void delete_notOwner_neverTouchesVector() {
        when(resumeRepository.findById(RESUME_ID))
                .thenReturn(Optional.of(doc(RESUME_ID, 999L, true, "2026-01-03T00:00:00+08:00")));

        assertThatThrownBy(() -> service.delete(UID, RESUME_ID))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(20003));
        verify(aiClient, never()).removeResume(any());
        verify(aiClient, never()).embedResume(any());
    }
}
