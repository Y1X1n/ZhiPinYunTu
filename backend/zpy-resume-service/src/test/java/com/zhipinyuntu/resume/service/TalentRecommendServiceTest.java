package com.zhipinyuntu.resume.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.zhipinyuntu.common.error.BizException;
import com.zhipinyuntu.resume.client.AiClient;
import com.zhipinyuntu.resume.client.JobClient;
import com.zhipinyuntu.resume.client.JobSnapshot;
import com.zhipinyuntu.resume.domain.BasicInfo;
import com.zhipinyuntu.resume.domain.Experience;
import com.zhipinyuntu.resume.domain.Intent;
import com.zhipinyuntu.resume.domain.Project;
import com.zhipinyuntu.resume.domain.ResumeDocument;
import com.zhipinyuntu.resume.dto.TalentRecommendResponse;
import com.zhipinyuntu.resume.dto.TalentSummary;
import com.zhipinyuntu.resume.error.ResumeErrorCode;
import com.zhipinyuntu.resume.repository.ResumeRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * 推荐候选人单测（M5_CONTRACTS §2 {@code GET /api/resume/talent/recommend}，Mockito 隔离 JobClient 与 Repository）：
 * 角色 20003、jobId 10002、职位不存在 40010、非 PUBLISHED 40002、仅 OPEN_TO_RECOMMEND、
 * 关键词命中打分（skills / selfEvaluation / 经历与项目 description）、matchedSkills 去重与封顶、
 * 排序（matchCount DESC, updatedAt DESC）、limit 钳制与脱敏摘要零敏感字段泄露；
 * M8 §6：向量召回追加 / 去重 / 仅开放简历 / limit / 降级。
 */
@ExtendWith(MockitoExtension.class)
class TalentRecommendServiceTest {

    private static final String HR = "HR";
    private static final long JOB_ID = 100L;

    @Mock
    private ResumeRepository resumeRepository;

    @Mock
    private JobClient jobClient;

    @Mock
    private AiClient aiClient;

    private TalentRecommendService service;

    @BeforeEach
    void setUp() {
        service = new TalentRecommendService(resumeRepository, jobClient, aiClient);
    }

    // ---- fixtures ----

    private static JobSnapshot job(String status, String title, String category, Object profile) {
        JsonNodeHolder holder = JsonNodeHolder.of(profile);
        return new JobSnapshot(JOB_ID, 7L, 5L, "某某科技", title, "职位描述", holder.node,
                "上海", category, "FULL_TIME", 20000, 35000, false, "3-5年", "本科", status);
    }

    /** 便于把 Map / JSON 字符串转为 JsonNode（模拟 job-service 快照返回）。 */
    private record JsonNodeHolder(com.fasterxml.jackson.databind.JsonNode node) {
        private static final ObjectMapper MAPPER = new ObjectMapper();

        static JsonNodeHolder of(Object profile) {
            if (profile == null) {
                return new JsonNodeHolder(null);
            }
            if (profile instanceof com.fasterxml.jackson.databind.JsonNode n) {
                return new JsonNodeHolder(n);
            }
            if (profile instanceof String s) {
                try {
                    return new JsonNodeHolder(MAPPER.readTree(s));
                } catch (Exception ex) {
                    throw new IllegalStateException(ex);
                }
            }
            return new JsonNodeHolder(MAPPER.valueToTree(profile));
        }
    }

    private static JobSnapshot javaJob() {
        return job("PUBLISHED", "Java后端开发工程师", "后端开发",
                Map.of("skills", List.of("Java", "Spring Boot"), "dimensions", List.of(), "summary", "后端"));
    }

    private static ResumeDocument doc(String id, String visibility, String updatedAt) {
        ResumeDocument d = new ResumeDocument();
        d.setId(id);
        d.setUserId(100L);
        d.setVisibility(visibility);
        d.setBasic(new BasicInfo("张三", "13912345678", "secret@example.com", "男", "1998-01-01"));
        d.setIntent(new Intent("上海", "Java开发", 20000, 30000, "FULL_TIME"));
        d.setSkills(List.of("Java"));
        d.setSelfEvaluation("沉稳可靠");
        d.setExperiences(List.of(new Experience("某公司", "高级工程师", "2021-03", "2023-08", "负责业务系统开发")));
        d.setProjects(List.of(new Project("某项目", "后端负责人", "2022-01", "2022-12", "参与需求评审")));
        d.setCreatedAt(updatedAt);
        d.setUpdatedAt(updatedAt);
        return d;
    }

    private static ResumeDocument open(String id, String updatedAt) {
        return doc(id, "OPEN_TO_RECOMMEND", updatedAt);
    }

    private static ResumeDocument resumeA() {
        ResumeDocument a = open("res-a", "2026-01-05T00:00:00+08:00");
        a.setSkills(List.of("Java", "Spring Boot"));
        a.setSelfEvaluation("负责后端服务开发，熟悉高并发");
        a.setExperiences(List.of(new Experience("甲公司", "高级工程师", "2021-03", "2023-08", "主导后端架构升级")));
        a.setProjects(List.of(new Project("网关项目", "后端负责人", "2022-01", "2022-12", "使用Spring Boot搭建服务")));
        return a;
    }

    private static ResumeDocument resumeB() {
        ResumeDocument b = open("res-b", "2026-02-01T00:00:00+08:00");
        b.setBasic(new BasicInfo("李四", "13800000000", "b@example.com", null, null));
        b.setSkills(List.of("Python"));
        b.setSelfEvaluation("熟悉Python脚本与数据分析");
        b.setExperiences(List.of(new Experience("乙公司", "工程师", "2020-01", "2022-01", "编写Python自动化脚本")));
        b.setProjects(List.of());
        return b;
    }

    // ---- 角色校验 ----

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"SEEKER", "ADMIN", "hr", "Hr", "HR ", " HR"})
    void nonHrRoles_throw20003_andNeverTouchJobOrRepository(String role) {
        assertThatThrownBy(() -> service.recommend(role, String.valueOf(JOB_ID), 10))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(20003));
        verifyNoInteractions(jobClient, resumeRepository);
    }

    // ---- jobId 校验 ----

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"   ", "abc", "12x", "1.5", "999999999999999999999999"})
    void missingOrNonNumericJobId_throws10002_andNeverCallsJob(String jobId) {
        assertThatThrownBy(() -> service.recommend(HR, jobId, 10))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(10002));
        verifyNoInteractions(jobClient, resumeRepository);
    }

    // ---- 职位不存在 / 非 PUBLISHED ----

    @Test
    void jobClientNotFound_throws40010_andNeverQueriesResumes() {
        when(jobClient.getJob(JOB_ID)).thenThrow(new BizException(ResumeErrorCode.JOB_NOT_FOUND));

        assertThatThrownBy(() -> service.recommend(HR, String.valueOf(JOB_ID), 10))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(40010));
        verifyNoInteractions(resumeRepository);
    }

    @Test
    void jobClientReturnsNull_throws40010() {
        when(jobClient.getJob(JOB_ID)).thenReturn(null);

        assertThatThrownBy(() -> service.recommend(HR, " " + JOB_ID + " ", 10))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(40010));
        verifyNoInteractions(resumeRepository);
    }

    @ParameterizedTest
    @ValueSource(strings = {"DRAFT", "REVIEWING", "REJECTED", "PAUSED", "OFFLINE", "EXPIRED", "published", ""})
    void nonPublishedJob_throws40002_andNeverQueriesResumes(String status) {
        when(jobClient.getJob(anyLong())).thenReturn(job(status, "Java后端开发工程师", "后端开发", null));

        assertThatThrownBy(() -> service.recommend(HR, String.valueOf(JOB_ID), 10))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(40002));
        verifyNoInteractions(resumeRepository);
    }

    @Test
    void nullStatusJob_throws40002() {
        when(jobClient.getJob(JOB_ID)).thenReturn(job(null, "Java后端开发工程师", "后端开发", null));

        assertThatThrownBy(() -> service.recommend(HR, String.valueOf(JOB_ID), 10))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(40002));
        verifyNoInteractions(resumeRepository);
    }

    // ---- 主流程：关键词 + 打分 + 脱敏摘要 ----

    @Test
    void recommend_scoresOpenResumes_returnsMatchedSkillsAndMaskedSummary() throws Exception {
        when(jobClient.getJob(JOB_ID)).thenReturn(javaJob());
        when(resumeRepository.findOpenToRecommend()).thenReturn(List.of(resumeA(), resumeB()));

        TalentRecommendResponse resp = service.recommend(HR, String.valueOf(JOB_ID), 10);

        assertThat(resp.jobId()).isEqualTo(JOB_ID);
        assertThat(resp.jobTitle()).isEqualTo("Java后端开发工程师");
        assertThat(resp.keywords()).containsExactly("Java", "Spring Boot", "Spring", "Boot", "后端");

        assertThat(resp.items()).hasSize(1);
        TalentRecommendResponse.Item item = resp.items().get(0);
        assertThat(item.resumeId()).isEqualTo("res-a");
        assertThat(item.name()).isEqualTo("张*");
        assertThat(item.expectedCity()).isEqualTo("上海");
        assertThat(item.expectedCategory()).isEqualTo("Java开发");
        assertThat(item.expectedSalaryMin()).isEqualTo(20000);
        assertThat(item.expectedSalaryMax()).isEqualTo(30000);
        assertThat(item.workType()).isEqualTo("FULL_TIME");
        assertThat(item.skills()).containsExactly("Java", "Spring Boot");
        assertThat(item.latestExperience())
                .isEqualTo(new TalentSummary.LatestExperience("甲公司", "高级工程师", "2021-03", "2023-08"));
        assertThat(item.updatedAt()).isEqualTo("2026-01-05T00:00:00+08:00");
        // Java / Spring Boot / Spring / Boot / 后端 均命中 → 5；技能原文命中 Java、Spring Boot，后端为关键词补齐
        assertThat(item.matchCount()).isEqualTo(5);
        assertThat(item.matchedSkills()).containsExactly("Java", "Spring Boot", "后端");

        // 敏感字段零泄露
        String json = new ObjectMapper().writeValueAsString(resp);
        assertThat(json).contains("resumeId", "name", "expectedCity", "expectedCategory",
                "expectedSalaryMin", "expectedSalaryMax", "workType", "skills", "latestExperience",
                "updatedAt", "matchedSkills", "matchCount", "jobId", "jobTitle", "keywords");
        assertThat(json)
                .doesNotContain("13912345678", "secret@example.com", "负责后端服务开发", "主导后端架构升级", "使用Spring Boot搭建服务")
                .doesNotContain("\"phone\"", "\"email\"", "\"selfEvaluation\"", "\"description\"")
                .doesNotContain("\"basic\"", "\"intent\"", "\"experiences\"", "\"projects\"", "\"userId\"");
    }

    @Test
    void onlyOpenToRecommendResumesAreScored_legacyAndOtherVisibilityExcluded() {
        ResumeDocument legacyNull = doc("legacy-null", null, "2026-03-01T00:00:00+08:00");
        legacyNull.setSkills(List.of("Java"));
        ResumeDocument legacyEmpty = doc("legacy-empty", "", "2026-03-02T00:00:00+08:00");
        legacyEmpty.setSkills(List.of("Java"));
        ResumeDocument appsOnly = doc("apps-only", "APPLICATIONS_ONLY", "2026-03-03T00:00:00+08:00");
        appsOnly.setSkills(List.of("Java"));
        ResumeDocument lowercase = doc("lowercase", "open_to_recommend", "2026-03-04T00:00:00+08:00");
        lowercase.setSkills(List.of("Java"));
        ResumeDocument openHit = open("open-hit", "2026-03-05T00:00:00+08:00");
        openHit.setSkills(List.of("Java"));
        when(jobClient.getJob(JOB_ID)).thenReturn(job("PUBLISHED", "Java后端", null, null));
        when(resumeRepository.findOpenToRecommend())
                .thenReturn(List.of(legacyNull, legacyEmpty, appsOnly, lowercase, openHit));

        TalentRecommendResponse resp = service.recommend(HR, String.valueOf(JOB_ID), 10);

        assertThat(resp.keywords()).containsExactly("Java", "后端");
        assertThat(resp.items()).extracting(TalentRecommendResponse.Item::resumeId)
                .containsExactly("open-hit");
    }

    @Test
    void matchesInSkillsSelfEvaluationExperienceAndProjectDescriptions_ignoreCase() {
        JobSnapshot kotlinJob = job("PUBLISHED", "Kotlin", null, null);
        ResumeDocument bySkill = open("by-skill", "2026-01-06T00:00:00+08:00");
        bySkill.setSkills(List.of("KOTLIN"));
        bySkill.setSelfEvaluation("");
        bySkill.setExperiences(List.of());
        bySkill.setProjects(List.of());
        ResumeDocument bySelf = open("by-self", "2026-01-05T00:00:00+08:00");
        bySelf.setSkills(List.of("Go"));
        bySelf.setSelfEvaluation("擅长 kotlin 协程");
        bySelf.setExperiences(List.of());
        bySelf.setProjects(List.of());
        ResumeDocument byExp = open("by-exp", "2026-01-04T00:00:00+08:00");
        byExp.setSkills(List.of("Go"));
        byExp.setSelfEvaluation("");
        byExp.setExperiences(List.of(new Experience("某公司", "工程师", "2020-01", "2021-01", "使用Kotlin开发")));
        byExp.setProjects(List.of());
        ResumeDocument byProject = open("by-project", "2026-01-03T00:00:00+08:00");
        byProject.setSkills(List.of("Go"));
        byProject.setSelfEvaluation("");
        byProject.setExperiences(List.of());
        byProject.setProjects(List.of(new Project("项目", "负责人", "2022-01", "2022-12", "Kotlin 客户端")));
        ResumeDocument companyOnly = open("company-only", "2026-01-02T00:00:00+08:00");
        companyOnly.setSkills(List.of("Go"));
        companyOnly.setSelfEvaluation("认真负责");
        companyOnly.setExperiences(List.of(new Experience("Kotlin科技", "Kotlin专家", "2020-01", "2021-01", "负责开发")));
        companyOnly.setProjects(List.of());
        when(jobClient.getJob(JOB_ID)).thenReturn(kotlinJob);
        when(resumeRepository.findOpenToRecommend())
                .thenReturn(List.of(bySkill, bySelf, byExp, byProject, companyOnly));

        TalentRecommendResponse resp = service.recommend(HR, String.valueOf(JOB_ID), 10);

        assertThat(resp.items()).extracting(TalentRecommendResponse.Item::resumeId)
                .containsExactly("by-skill", "by-self", "by-exp", "by-project");
        assertThat(resp.items()).allSatisfy(item -> assertThat(item.matchCount()).isEqualTo(1));
        // 技能原文命中保留简历大小写；仅描述 / 自评命中时以关键词原文补齐
        assertThat(resp.items().get(0).matchedSkills()).containsExactly("KOTLIN");
        assertThat(resp.items().get(1).matchedSkills()).containsExactly("Kotlin");
        assertThat(resp.items().get(2).matchedSkills()).containsExactly("Kotlin");
        assertThat(resp.items().get(3).matchedSkills()).containsExactly("Kotlin");
    }

    // ---- 排序 ----

    @Test
    void sortsByMatchCountDesc_thenUpdatedAtDesc_thenIdAsc() {
        // 关键词：Java, 后端
        JobSnapshot simple = job("PUBLISHED", "Java后端", null, null);
        ResumeDocument twoOlder = open("two-older", "2026-03-01T00:00:00+08:00");
        twoOlder.setSkills(List.of("Java"));
        twoOlder.setSelfEvaluation("后端开发");
        ResumeDocument twoNewer = open("two-newer", "2026-04-01T00:00:00+08:00");
        twoNewer.setSkills(List.of("Java"));
        twoNewer.setSelfEvaluation("后端开发");
        ResumeDocument twoTie = open("two-tie", "2026-04-01T00:00:00+08:00");
        twoTie.setSkills(List.of("Java"));
        twoTie.setSelfEvaluation("后端开发");
        ResumeDocument oneNewest = open("one-newest", "2026-05-01T00:00:00+08:00");
        oneNewest.setSkills(List.of("Java"));
        oneNewest.setSelfEvaluation("其他");
        when(jobClient.getJob(JOB_ID)).thenReturn(simple);
        when(resumeRepository.findOpenToRecommend())
                .thenReturn(List.of(twoOlder, oneNewest, twoTie, twoNewer));

        TalentRecommendResponse resp = service.recommend(HR, String.valueOf(JOB_ID), 10);

        assertThat(resp.items()).extracting(TalentRecommendResponse.Item::resumeId)
                .containsExactly("two-newer", "two-tie", "two-older", "one-newest");
        assertThat(resp.items()).extracting(TalentRecommendResponse.Item::matchCount)
                .containsExactly(2, 2, 2, 1);
    }

    @Test
    void updatedAtComparedAsRealInstantAcrossOffsets_missingTreatedAsOldest() {
        JobSnapshot simple = job("PUBLISHED", "Java后端", null, null);
        ResumeDocument feb = open("feb", "2026-02-01T00:00:00+08:00");
        feb.setSkills(List.of("Java"));
        feb.setSelfEvaluation("后端");
        // 2025-12-31T20:00:00Z == 2026-01-01T04:00:00+08:00（晚于 jan，早于 feb）
        ResumeDocument utc = open("utc", "2025-12-31T20:00:00Z");
        utc.setSkills(List.of("Java"));
        utc.setSelfEvaluation("后端");
        ResumeDocument jan = open("jan", "2026-01-01T00:00:00+08:00");
        jan.setSkills(List.of("Java"));
        jan.setSelfEvaluation("后端");
        ResumeDocument missing = open("missing", null);
        missing.setSkills(List.of("Java"));
        missing.setSelfEvaluation("后端");
        when(jobClient.getJob(JOB_ID)).thenReturn(simple);
        when(resumeRepository.findOpenToRecommend()).thenReturn(List.of(jan, missing, utc, feb));

        TalentRecommendResponse resp = service.recommend(HR, String.valueOf(JOB_ID), 10);

        assertThat(resp.items()).extracting(TalentRecommendResponse.Item::resumeId)
                .containsExactly("feb", "utc", "jan", "missing");
    }

    // ---- limit 钳制 ----

    @Test
    void limitClamped_highToMaxThirty_lowToOne() {
        JobSnapshot simple = job("PUBLISHED", "Java", null, null);
        List<ResumeDocument> docs = new ArrayList<>();
        for (int i = 0; i < 35; i++) {
            ResumeDocument d = open(String.format("r%02d", i), "2026-01-01T00:00:00+08:00");
            d.setSkills(List.of("Java"));
            d.setSelfEvaluation("");
            d.setExperiences(List.of());
            d.setProjects(List.of());
            docs.add(d);
        }
        when(jobClient.getJob(JOB_ID)).thenReturn(simple);
        when(resumeRepository.findOpenToRecommend()).thenReturn(docs);

        TalentRecommendResponse maxed = service.recommend(HR, String.valueOf(JOB_ID), 100);
        assertThat(maxed.items()).hasSize(30);
        assertThat(maxed.items()).extracting(TalentRecommendResponse.Item::resumeId)
                .startsWith("r00")
                .endsWith("r29");

        assertThat(service.recommend(HR, String.valueOf(JOB_ID), 1).items()).hasSize(1);
        assertThat(service.recommend(HR, String.valueOf(JOB_ID), 10).items()).hasSize(10);
        assertThat(service.recommend(HR, String.valueOf(JOB_ID), 0).items()).hasSize(1);
        assertThat(service.recommend(HR, String.valueOf(JOB_ID), -5).items()).hasSize(1);
    }

    @Test
    void clampLimit_directBounds() {
        assertThat(TalentRecommendService.clampLimit(Integer.MIN_VALUE)).isEqualTo(1);
        assertThat(TalentRecommendService.clampLimit(0)).isEqualTo(1);
        assertThat(TalentRecommendService.clampLimit(1)).isEqualTo(1);
        assertThat(TalentRecommendService.clampLimit(10)).isEqualTo(10);
        assertThat(TalentRecommendService.clampLimit(30)).isEqualTo(30);
        assertThat(TalentRecommendService.clampLimit(31)).isEqualTo(30);
        assertThat(TalentRecommendService.clampLimit(Integer.MAX_VALUE)).isEqualTo(30);
    }

    // ---- matchedSkills 细节 ----

    @Test
    void matchedSkills_prefersResumeSkillOriginalCase_dedupedAndCappedAtTen() {
        JobSnapshot job = job("PUBLISHED",
                "Java Spring Hibernate Kafka Redis MySQL Docker Git Linux Maven Gradle AWS", null, null);
        ResumeDocument d = open("many-skills", "2026-01-01T00:00:00+08:00");
        d.setSkills(List.of("java", "spotify", "SPRING", "Hibernate", "Kafka", "Redis", "MySQL",
                "Docker", "Git", "Linux", "Maven", "Gradle", "AWS"));
        d.setSelfEvaluation("");
        d.setExperiences(List.of());
        d.setProjects(List.of());
        when(jobClient.getJob(JOB_ID)).thenReturn(job);
        when(resumeRepository.findOpenToRecommend()).thenReturn(List.of(d));

        TalentRecommendResponse resp = service.recommend(HR, String.valueOf(JOB_ID), 10);

        TalentRecommendResponse.Item item = resp.items().get(0);
        assertThat(item.matchedSkills()).hasSize(TalentRecommendService.MAX_MATCHED_SKILLS);
        // 前 10 个命中技能（保留简历原文大小写，"java" 去重后只保留首个）
        assertThat(item.matchedSkills()).containsExactly(
                "java", "SPRING", "Hibernate", "Kafka", "Redis", "MySQL", "Docker", "Git", "Linux", "Maven");
        assertThat(item.matchCount()).isEqualTo(12);
    }

    @Test
    void matchedSkills_fallsBackToMatchedKeyword_whenResumeSkillsDoNotMatch() {
        JobSnapshot job = job("PUBLISHED", "高并发", null, null);
        ResumeDocument d = open("desc-only", "2026-01-01T00:00:00+08:00");
        d.setSkills(List.of("Go"));
        d.setSelfEvaluation("有高并发系统经验");
        d.setExperiences(List.of());
        d.setProjects(List.of());
        when(jobClient.getJob(JOB_ID)).thenReturn(job);
        when(resumeRepository.findOpenToRecommend()).thenReturn(List.of(d));

        TalentRecommendResponse resp = service.recommend(HR, String.valueOf(JOB_ID), 10);

        TalentRecommendResponse.Item item = resp.items().get(0);
        assertThat(item.matchCount()).isEqualTo(1);
        assertThat(item.matchedSkills()).containsExactly("高并发");
    }

    @Test
    void matchedSkills_dedupesCaseInsensitiveDuplicates_andSkipsCoveredKeywords() {
        JobSnapshot job = job("PUBLISHED", "Java后端", null, null);
        ResumeDocument d = open("dup", "2026-01-01T00:00:00+08:00");
        d.setSkills(List.of("Java", "java", "JAVA"));
        d.setSelfEvaluation("后端");
        d.setExperiences(List.of());
        d.setProjects(List.of());
        when(jobClient.getJob(JOB_ID)).thenReturn(job);
        when(resumeRepository.findOpenToRecommend()).thenReturn(List.of(d));

        TalentRecommendResponse resp = service.recommend(HR, String.valueOf(JOB_ID), 10);

        TalentRecommendResponse.Item item = resp.items().get(0);
        assertThat(item.matchCount()).isEqualTo(2);
        assertThat(item.matchedSkills()).containsExactly("Java", "后端");
    }

    // ---- 空结果 / 边界 ----

    @Test
    void noMatchingResume_returnsEmptyItems_withKeywordsStillPopulated() {
        when(jobClient.getJob(JOB_ID)).thenReturn(javaJob());
        when(resumeRepository.findOpenToRecommend()).thenReturn(List.of(resumeB()));

        TalentRecommendResponse resp = service.recommend(HR, String.valueOf(JOB_ID), 10);

        assertThat(resp.jobId()).isEqualTo(JOB_ID);
        assertThat(resp.jobTitle()).isEqualTo("Java后端开发工程师");
        assertThat(resp.keywords()).isNotEmpty();
        assertThat(resp.items()).isEmpty();
    }

    @Test
    void repositoryReturnsNullOrEmpty_returnsEmptyItems() {
        when(jobClient.getJob(JOB_ID)).thenReturn(javaJob());
        when(resumeRepository.findOpenToRecommend()).thenReturn(null);
        assertThat(service.recommend(HR, String.valueOf(JOB_ID), 10).items()).isEmpty();

        when(resumeRepository.findOpenToRecommend()).thenReturn(List.of());
        assertThat(service.recommend(HR, String.valueOf(JOB_ID), 10).items()).isEmpty();
    }

    @Test
    void jobWithoutUsableKeywords_returnsEmptyItemsWithoutScoring() {
        when(jobClient.getJob(JOB_ID)).thenReturn(job("PUBLISHED", "开发工程师", "的", null));
        when(resumeRepository.findOpenToRecommend()).thenReturn(List.of(resumeA()));

        TalentRecommendResponse resp = service.recommend(HR, String.valueOf(JOB_ID), 10);

        assertThat(resp.keywords()).isEmpty();
        assertThat(resp.items()).isEmpty();
        verify(jobClient).getJob(JOB_ID);
    }

    @Test
    void snapshotWithoutId_fallsBackToRequestedJobId() {
        JobSnapshot noId = new JobSnapshot(null, 7L, 5L, "某某科技", "Java", "d", null,
                "上海", null, "FULL_TIME", 1, 2, false, "不限", "不限", "PUBLISHED");
        when(jobClient.getJob(JOB_ID)).thenReturn(noId);
        when(resumeRepository.findOpenToRecommend()).thenReturn(List.of());

        assertThat(service.recommend(HR, String.valueOf(JOB_ID), 10).jobId()).isEqualTo(JOB_ID);
    }

    // ---- M8 §6：向量召回补充追加 ----

    @Test
    void vectorHits_appendedAfterRuleResults_deduped_scoredAndMasked() throws Exception {
        when(jobClient.getJob(JOB_ID)).thenReturn(javaJob());
        when(resumeRepository.findOpenToRecommend()).thenReturn(List.of(resumeA(), resumeB()));
        // limit=3 → topK = min(3*2, 30) = 6
        when(aiClient.recommendResumes("100", "Java后端开发工程师 Java Spring Boot Spring Boot 后端", 6))
                .thenReturn(List.of("res-a", "res-vec", "res-c", "res-d"));

        ResumeDocument vecNoKeyword = open("res-vec", "2026-01-10T00:00:00+08:00");
        vecNoKeyword.setBasic(new BasicInfo("王小明", "13700000000", "vec-secret@example.com", null, null));
        vecNoKeyword.setSkills(List.of("Go"));
        vecNoKeyword.setSelfEvaluation("做事认真");
        vecNoKeyword.setExperiences(List.of());
        vecNoKeyword.setProjects(List.of());
        ResumeDocument vecHit = open("res-c", "2026-01-11T00:00:00+08:00");
        vecHit.setSkills(List.of("Java"));
        vecHit.setSelfEvaluation("");
        vecHit.setExperiences(List.of());
        vecHit.setProjects(List.of());
        // 一次批量取回（跳过已在规则结果中的 res-a；res-d 缺失）
        when(resumeRepository.findByIds(List.of("res-vec", "res-c", "res-d")))
                .thenReturn(List.of(vecNoKeyword, vecHit));

        TalentRecommendResponse resp = service.recommend(HR, String.valueOf(JOB_ID), 3);

        // 规则命中 res-a 在前且只出现一次；向量命中去重后按 AI 顺序追加；res-d 因 limit 截断
        assertThat(resp.items()).extracting(TalentRecommendResponse.Item::resumeId)
                .containsExactly("res-a", "res-vec", "res-c");
        verify(resumeRepository, never()).findById(anyString());
        verify(resumeRepository, times(1)).findByIds(List.of("res-vec", "res-c", "res-d"));
        assertThat(resp.items().get(0).matchCount()).isEqualTo(5);
        // 向量追加项用同一 score 计算（可能 0）并同样脱敏
        assertThat(resp.items().get(1).matchCount()).isZero();
        assertThat(resp.items().get(1).matchedSkills()).isEmpty();
        assertThat(resp.items().get(1).name()).isEqualTo("王*");
        assertThat(resp.items().get(2).matchCount()).isEqualTo(1);
        assertThat(resp.items().get(2).matchedSkills()).containsExactly("Java");

        String json = new ObjectMapper().writeValueAsString(resp);
        assertThat(json).contains("res-a", "res-vec", "res-c")
                .doesNotContain("13700000000", "vec-secret@example.com", "做事认真")
                .doesNotContain("\"phone\"", "\"email\"", "\"selfEvaluation\"");
        verify(aiClient).recommendResumes("100", "Java后端开发工程师 Java Spring Boot Spring Boot 后端", 6);
    }

    @Test
    void vectorHits_onlyOpenToRecommend_skipsClosedMissingAndDuplicateIds() {
        when(jobClient.getJob(JOB_ID)).thenReturn(javaJob());
        when(resumeRepository.findOpenToRecommend()).thenReturn(List.of(resumeB()));
        when(aiClient.recommendResumes("100", "Java后端开发工程师 Java Spring Boot Spring Boot 后端", 20))
                .thenReturn(List.of("closed", "missing", "open-no-keyword", "open-no-keyword"));

        ResumeDocument closed = doc("closed", "APPLICATIONS_ONLY", "2026-01-10T00:00:00+08:00");
        closed.setSkills(List.of("Java"));
        ResumeDocument openNoKeyword = open("open-no-keyword", "2026-01-11T00:00:00+08:00");
        openNoKeyword.setSkills(List.of("Go"));
        openNoKeyword.setSelfEvaluation("");
        openNoKeyword.setExperiences(List.of());
        openNoKeyword.setProjects(List.of());
        when(resumeRepository.findByIds(List.of("closed", "missing", "open-no-keyword")))
                .thenReturn(List.of(closed, openNoKeyword));

        TalentRecommendResponse resp = service.recommend(HR, String.valueOf(JOB_ID), 10);

        assertThat(resp.items()).extracting(TalentRecommendResponse.Item::resumeId)
                .containsExactly("open-no-keyword");
        assertThat(resp.items().get(0).matchCount()).isZero();
        assertThat(resp.items().get(0).matchedSkills()).isEmpty();
        // 重复 id 去重后只做一次批量查询，不再逐条 findById
        verify(resumeRepository, times(1)).findByIds(List.of("closed", "missing", "open-no-keyword"));
        verify(resumeRepository, never()).findById(anyString());
    }

    @Test
    void vectorHits_cappedByLimit_andStopQueryingFurther() {
        when(jobClient.getJob(JOB_ID)).thenReturn(javaJob());
        when(resumeRepository.findOpenToRecommend()).thenReturn(List.of());
        when(aiClient.recommendResumes("100", "Java后端开发工程师 Java Spring Boot Spring Boot 后端", 4))
                .thenReturn(List.of("v1", "v2", "v3"));
        ResumeDocument v1 = open("v1", "2026-01-10T00:00:00+08:00");
        ResumeDocument v2 = open("v2", "2026-01-11T00:00:00+08:00");
        when(resumeRepository.findByIds(List.of("v1", "v2", "v3"))).thenReturn(List.of(v1, v2));

        TalentRecommendResponse resp = service.recommend(HR, String.valueOf(JOB_ID), 2);

        assertThat(resp.items()).extracting(TalentRecommendResponse.Item::resumeId)
                .containsExactly("v1", "v2");
        verify(resumeRepository, never()).findById(anyString());
    }

    @Test
    void vectorBatchLookupFailure_returnsRuleResultsUnchanged() {
        when(jobClient.getJob(JOB_ID)).thenReturn(javaJob());
        when(resumeRepository.findOpenToRecommend()).thenReturn(List.of(resumeA()));
        when(aiClient.recommendResumes("100", "Java后端开发工程师 Java Spring Boot Spring Boot 后端", 20))
                .thenReturn(List.of("res-vec"));
        when(resumeRepository.findByIds(List.of("res-vec")))
                .thenThrow(new RuntimeException("mongo down"));

        TalentRecommendResponse resp = service.recommend(HR, String.valueOf(JOB_ID), 10);

        assertThat(resp.items()).extracting(TalentRecommendResponse.Item::resumeId)
                .containsExactly("res-a");
        assertThat(resp.items().get(0).matchCount()).isEqualTo(5);
    }

    @Test
    void vectorFailure_returnsRuleResultsUnchanged() {
        when(jobClient.getJob(JOB_ID)).thenReturn(javaJob());
        when(resumeRepository.findOpenToRecommend()).thenReturn(List.of(resumeA(), resumeB()));
        when(aiClient.recommendResumes(anyString(), anyString(), anyInt()))
                .thenThrow(new RuntimeException("milvus down"));

        TalentRecommendResponse resp = service.recommend(HR, String.valueOf(JOB_ID), 10);

        assertThat(resp.items()).extracting(TalentRecommendResponse.Item::resumeId)
                .containsExactly("res-a");
        assertThat(resp.items().get(0).matchCount()).isEqualTo(5);
    }

    @Test
    void vectorSkippedWhenRuleResultsFillLimit() {
        when(jobClient.getJob(JOB_ID)).thenReturn(javaJob());
        when(resumeRepository.findOpenToRecommend())
                .thenReturn(List.of(resumeA(), resumeB()));

        TalentRecommendResponse resp = service.recommend(HR, String.valueOf(JOB_ID), 1);

        assertThat(resp.items()).extracting(TalentRecommendResponse.Item::resumeId)
                .containsExactly("res-a");
        verify(aiClient, never()).recommendResumes(anyString(), anyString(), anyInt());
    }

    @Test
    void vectorTopK_cappedAtThirty() {
        JobSnapshot simple = job("PUBLISHED", "Java", null, null);
        when(jobClient.getJob(JOB_ID)).thenReturn(simple);
        when(resumeRepository.findOpenToRecommend()).thenReturn(List.of());
        when(aiClient.recommendResumes("100", "Java Java", 30)).thenReturn(List.of());

        TalentRecommendResponse resp = service.recommend(HR, String.valueOf(JOB_ID), 25);

        assertThat(resp.items()).isEmpty();
        verify(aiClient).recommendResumes("100", "Java Java", 30);
    }

    @Test
    void vectorNoHits_returnsRuleResultsAsBefore() {
        when(resumeRepository.findOpenToRecommend()).thenReturn(List.of(resumeA()));
        when(jobClient.getJob(JOB_ID)).thenReturn(javaJob());
        when(aiClient.recommendResumes(anyString(), anyString(), anyInt())).thenReturn(List.of());

        TalentRecommendResponse resp = service.recommend(HR, String.valueOf(JOB_ID), 10);

        assertThat(resp.items()).extracting(TalentRecommendResponse.Item::resumeId)
                .containsExactly("res-a");
        verify(aiClient).recommendResumes(eq("100"),
                eq("Java后端开发工程师 Java Spring Boot Spring Boot 后端"), eq(20));
    }
}
