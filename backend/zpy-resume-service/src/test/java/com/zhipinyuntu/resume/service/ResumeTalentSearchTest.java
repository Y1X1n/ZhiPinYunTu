package com.zhipinyuntu.resume.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.zhipinyuntu.common.error.BizException;
import com.zhipinyuntu.common.result.PageResult;
import com.zhipinyuntu.resume.client.AiClient;
import com.zhipinyuntu.resume.domain.BasicInfo;
import com.zhipinyuntu.resume.domain.Experience;
import com.zhipinyuntu.resume.domain.Intent;
import com.zhipinyuntu.resume.domain.ResumeDocument;
import com.zhipinyuntu.resume.dto.TalentSummary;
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
import java.util.function.Function;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * 人才搜索单测（M4_CONTRACTS §2 {@code GET /api/resume/talent/search}）：
 * HR 角色校验 20003、仅 OPEN_TO_RECOMMEND（缺省字段不算）、脱敏摘要与敏感字段零泄露、
 * keyword / city / category 过滤、updatedAt DESC 排序与分页。
 */
@ExtendWith(MockitoExtension.class)
class ResumeTalentSearchTest {

    private static final String HR = "HR";

    @Mock
    private ResumeRepository resumeRepository;

    @Mock
    private AiClient aiClient;

    private ResumeService service;

    @BeforeEach
    void setUp() {
        service = new ResumeService(resumeRepository, aiClient, new ObjectMapper());
    }

    private static ResumeDocument doc(String id, String visibility, String name, String city, String category,
                                      String updatedAt) {
        ResumeDocument d = new ResumeDocument();
        d.setId(id);
        d.setUserId(100L);
        d.setVisibility(visibility);
        d.setBasic(new BasicInfo(name, "13912345678", "secret@example.com", "男", "1998-01-01"));
        d.setIntent(new Intent(city, category, 15000, 25000, "FULL_TIME"));
        d.setSkills(List.of("Java"));
        d.setSelfEvaluation("沉稳可靠");
        d.setExperiences(List.of(new Experience("甲公司", "工程师", "2020-07", "2023-06", "负责核心系统开发")));
        d.setCreatedAt(updatedAt);
        d.setUpdatedAt(updatedAt);
        return d;
    }

    private static ResumeDocument open(String id, String updatedAt) {
        return doc(id, "OPEN_TO_RECOMMEND", "张三", "上海", "移动端开发", updatedAt);
    }

    private static Map<String, TalentSummary> byId(PageResult<TalentSummary> page) {
        return page.items().stream().collect(Collectors.toMap(TalentSummary::resumeId, Function.identity()));
    }

    private static List<String> ids(PageResult<TalentSummary> page) {
        return page.items().stream().map(TalentSummary::resumeId).toList();
    }

    // ---- 角色校验 ----

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"SEEKER", "ADMIN", "hr", "Hr", "HR "})
    void nonHrRoles_throw20003_andNeverQueryRepository(String role) {
        assertThatThrownBy(() -> service.talentSearch(role, null, null, null, 1, 10))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(20003));
        verifyNoInteractions(resumeRepository);
    }

    // ---- 仅 OPEN_TO_RECOMMEND ----

    @Test
    void onlyOpenToRecommend_isSearched_legacyAndOtherVisibilityExcluded() {
        List<ResumeDocument> all = new ArrayList<>();
        all.add(doc("open-a", "OPEN_TO_RECOMMEND", "张三", "上海", "移动端开发", "2026-01-01T00:00:00+08:00"));
        all.add(doc("legacy-null", null, "李四", "上海", "移动端开发", "2026-01-02T00:00:00+08:00"));
        all.add(doc("legacy-empty", "", "王五", "上海", "移动端开发", "2026-01-03T00:00:00+08:00"));
        all.add(doc("apps-only", "APPLICATIONS_ONLY", "赵六", "上海", "移动端开发", "2026-01-04T00:00:00+08:00"));
        all.add(doc("lowercase", "open_to_recommend", "孙七", "上海", "移动端开发", "2026-01-05T00:00:00+08:00"));
        all.add(doc("open-b", "OPEN_TO_RECOMMEND", "周八", "北京", "后端开发", "2026-01-06T00:00:00+08:00"));
        when(resumeRepository.findOpenToRecommend()).thenReturn(all);

        PageResult<TalentSummary> page = service.talentSearch(HR, null, null, null, 1, 10);

        assertThat(page.total()).isEqualTo(2);
        assertThat(ids(page)).containsExactly("open-b", "open-a");
    }

    @Test
    void noOpenResumes_returnsEmptyPage() {
        when(resumeRepository.findOpenToRecommend()).thenReturn(List.of());

        PageResult<TalentSummary> page = service.talentSearch(HR, "Kotlin", "上海", "移动端", 1, 10);

        assertThat(page.total()).isZero();
        assertThat(page.page()).isEqualTo(1);
        assertThat(page.pageSize()).isEqualTo(10);
        assertThat(page.items()).isEmpty();
    }

    @Test
    void repositoryReturnsNull_returnsEmptyPage() {
        when(resumeRepository.findOpenToRecommend()).thenReturn(null);

        PageResult<TalentSummary> page = service.talentSearch(HR, null, null, null, 1, 10);

        assertThat(page.total()).isZero();
        assertThat(page.items()).isEmpty();
    }

    // ---- 脱敏 ----

    @Test
    void nameMasking_keepsFirstCharAndHidesRest() {
        when(resumeRepository.findOpenToRecommend()).thenReturn(List.of(
                doc("zhang", "OPEN_TO_RECOMMEND", "张三", "上海", "移动端开发", "2026-01-06T00:00:00+08:00"),
                doc("zhang-single", "OPEN_TO_RECOMMEND", "张", "上海", "移动端开发", "2026-01-05T00:00:00+08:00"),
                doc("compound", "OPEN_TO_RECOMMEND", "欧阳娜娜", "上海", "移动端开发", "2026-01-04T00:00:00+08:00"),
                doc("english", "OPEN_TO_RECOMMEND", "Alice", "上海", "移动端开发", "2026-01-03T00:00:00+08:00"),
                doc("null-name", "OPEN_TO_RECOMMEND", null, "上海", "移动端开发", "2026-01-02T00:00:00+08:00"),
                doc("blank-name", "OPEN_TO_RECOMMEND", "   ", "上海", "移动端开发", "2026-01-01T00:00:00+08:00")));

        Map<String, TalentSummary> map = byId(service.talentSearch(HR, null, null, null, 1, 10));

        assertThat(map.get("zhang").name()).isEqualTo("张*");
        assertThat(map.get("zhang-single").name()).isEqualTo("张*");
        assertThat(map.get("compound").name()).isEqualTo("欧*");
        assertThat(map.get("english").name()).isEqualTo("A*");
        assertThat(map.get("null-name").name()).isEqualTo("求*");
        assertThat(map.get("blank-name").name()).isEqualTo("求*");
    }

    @Test
    void summary_exposesOnlyWhitelistedFields_noSensitiveData() throws Exception {
        ResumeDocument d = doc("res-1", "OPEN_TO_RECOMMEND", "张三", "上海", "移动端开发", "2026-01-01T00:00:00+08:00");
        d.setBasic(new BasicInfo("张三", "13912345678", "secret@example.com", "男", "1998-01-01"));
        d.setIntent(new Intent("上海", "移动端开发", 20000, 30000, "FULL_TIME"));
        d.setSkills(List.of("Kotlin", "Android"));
        d.setSelfEvaluation("机密自我评价内容");
        d.setExperiences(List.of(new Experience("某公司", "高级工程师", "2021-03", "2023-08", "机密项目描述内容")));
        d.setEducations(List.of());
        d.setProjects(List.of());
        when(resumeRepository.findOpenToRecommend()).thenReturn(List.of(d));

        PageResult<TalentSummary> page = service.talentSearch(HR, null, null, null, 1, 10);
        TalentSummary item = page.items().get(0);
        assertThat(item.resumeId()).isEqualTo("res-1");
        assertThat(item.name()).isEqualTo("张*");
        assertThat(item.expectedCity()).isEqualTo("上海");
        assertThat(item.expectedCategory()).isEqualTo("移动端开发");
        assertThat(item.expectedSalaryMin()).isEqualTo(20000);
        assertThat(item.expectedSalaryMax()).isEqualTo(30000);
        assertThat(item.workType()).isEqualTo("FULL_TIME");
        assertThat(item.skills()).containsExactly("Kotlin", "Android");
        assertThat(item.latestExperience()).isEqualTo(
                new TalentSummary.LatestExperience("某公司", "高级工程师", "2021-03", "2023-08"));
        assertThat(item.updatedAt()).isEqualTo("2026-01-01T00:00:00+08:00");

        String json = new ObjectMapper().writeValueAsString(page);
        assertThat(json).contains("resumeId", "name", "expectedCity", "expectedCategory",
                "expectedSalaryMin", "expectedSalaryMax", "workType", "skills", "latestExperience",
                "company", "title", "startDate", "endDate", "updatedAt");
        assertThat(json)
                .doesNotContain("13912345678", "secret@example.com", "机密自我评价内容", "机密项目描述内容")
                .doesNotContain("\"phone\"", "\"email\"", "\"selfEvaluation\"", "\"description\"")
                .doesNotContain("\"basic\"", "\"intent\"", "\"experiences\"", "\"educations\"")
                .doesNotContain("\"projects\"", "\"userId\"", "\"attachment\"", "\"lastDiagnosis\"");
    }

    @Test
    void latestExperience_isMostRecentByStartDate_andNullWhenNoExperiences() {
        ResumeDocument d = open("res-1", "2026-01-01T00:00:00+08:00");
        d.setExperiences(List.of(
                new Experience("老公司", "初级工程师", "2018-07", "2020-06", "旧经历描述"),
                new Experience("新公司", "高级工程师", "2020-07", "至今", "最新经历描述"),
                new Experience("中间公司", "工程师", "2019-01", "2020-06", "中间经历描述")));
        ResumeDocument noExp = open("res-2", "2026-01-02T00:00:00+08:00");
        noExp.setExperiences(List.of());
        when(resumeRepository.findOpenToRecommend()).thenReturn(List.of(d, noExp));

        Map<String, TalentSummary> map = byId(service.talentSearch(HR, null, null, null, 1, 10));

        assertThat(map.get("res-1").latestExperience()).isEqualTo(
                new TalentSummary.LatestExperience("新公司", "高级工程师", "2020-07", "至今"));
        assertThat(map.get("res-2").latestExperience()).isNull();
    }

    @Test
    void latestExperience_sameStartDate_prefersLaterEndDate() {
        ResumeDocument d = open("res-1", "2026-01-01T00:00:00+08:00");
        d.setExperiences(List.of(
                new Experience("短经历公司", "工程师", "2020-07", "2021-06", null),
                new Experience("长经历公司", "工程师", "2020-07", "2023-06", null)));
        when(resumeRepository.findOpenToRecommend()).thenReturn(List.of(d));

        TalentSummary item = service.talentSearch(HR, null, null, null, 1, 10).items().get(0);

        assertThat(item.latestExperience().company()).isEqualTo("长经历公司");
        assertThat(item.latestExperience().endDate()).isEqualTo("2023-06");
    }

    // ---- keyword 过滤 ----

    @Test
    void keyword_matchesSkills_experienceDescription_selfEvaluation_andBasicName_ignoreCase() {
        ResumeDocument skillDoc = open("skill", "2026-01-06T00:00:00+08:00");
        skillDoc.setSkills(List.of("Kotlin", "Android"));
        ResumeDocument descDoc = open("desc", "2026-01-05T00:00:00+08:00");
        descDoc.setExperiences(List.of(new Experience("某公司", "工程师", "2020-01", "2021-01", "主导高并发网关重构")));
        ResumeDocument selfDoc = open("self", "2026-01-04T00:00:00+08:00");
        selfDoc.setSelfEvaluation("擅长跨端协作与性能优化");
        ResumeDocument nameDoc = open("name", "2026-01-03T00:00:00+08:00");
        nameDoc.setBasic(new BasicInfo("王小明", "13912345678", "x@example.com", null, null));
        ResumeDocument companyOnlyDoc = open("company-only", "2026-01-02T00:00:00+08:00");
        companyOnlyDoc.setBasic(new BasicInfo("王五", "13912345678", "x@example.com", null, null));
        companyOnlyDoc.setSkills(List.of("Android"));
        companyOnlyDoc.setExperiences(List.of(
                new Experience("Kotlin科技有限公司", "Kotlin专家", "2020-01", "2021-01", "负责业务开发")));
        companyOnlyDoc.setSelfEvaluation("认真负责");
        when(resumeRepository.findOpenToRecommend()).thenReturn(
                List.of(skillDoc, descDoc, selfDoc, nameDoc, companyOnlyDoc));

        assertThat(ids(service.talentSearch(HR, "kotlin", null, null, 1, 10))).containsExactly("skill");
        assertThat(ids(service.talentSearch(HR, "KOTLIN", null, null, 1, 10))).containsExactly("skill");
        assertThat(ids(service.talentSearch(HR, "高并发", null, null, 1, 10))).containsExactly("desc");
        assertThat(ids(service.talentSearch(HR, "跨端", null, null, 1, 10))).containsExactly("self");
        assertThat(ids(service.talentSearch(HR, "王小明", null, null, 1, 10))).containsExactly("name");
        assertThat(ids(service.talentSearch(HR, "小明", null, null, 1, 10))).containsExactly("name");
        assertThat(ids(service.talentSearch(HR, "不存在的关键词", null, null, 1, 10))).isEmpty();
    }

    @Test
    void keyword_doesNotMatchCompanyOrTitleOnly() {
        ResumeDocument companyOnlyDoc = open("company-only", "2026-01-02T00:00:00+08:00");
        companyOnlyDoc.setBasic(new BasicInfo("王五", "13912345678", "x@example.com", null, null));
        companyOnlyDoc.setSkills(List.of("Android"));
        companyOnlyDoc.setExperiences(List.of(
                new Experience("Kotlin科技有限公司", "Kotlin专家", "2020-01", "2021-01", "负责业务开发")));
        companyOnlyDoc.setSelfEvaluation("认真负责");
        when(resumeRepository.findOpenToRecommend()).thenReturn(List.of(companyOnlyDoc));

        assertThat(service.talentSearch(HR, "Kotlin", null, null, 1, 10).items()).isEmpty();
    }

    @Test
    void keyword_blankOrWhitespace_isTreatedAsNoFilter() {
        ResumeDocument a = open("a", "2026-01-02T00:00:00+08:00");
        ResumeDocument b = open("b", "2026-01-01T00:00:00+08:00");
        b.setSkills(List.of("Go"));
        when(resumeRepository.findOpenToRecommend()).thenReturn(List.of(a, b));

        assertThat(ids(service.talentSearch(HR, "   ", null, null, 1, 10))).containsExactly("a", "b");
    }

    // ---- city / category 过滤 ----

    @Test
    void city_exactMatchOnExpectedCity() {
        ResumeDocument shanghai = doc("sh", "OPEN_TO_RECOMMEND", "张三", "上海", "移动端开发", "2026-01-03T00:00:00+08:00");
        ResumeDocument shanghaiCity = doc("sh-city", "OPEN_TO_RECOMMEND", "李四", "上海市", "移动端开发", "2026-01-02T00:00:00+08:00");
        ResumeDocument beijing = doc("bj", "OPEN_TO_RECOMMEND", "王五", "北京", "移动端开发", "2026-01-01T00:00:00+08:00");
        ResumeDocument noIntent = doc("none", "OPEN_TO_RECOMMEND", "赵六", "上海", "移动端开发", "2025-12-31T00:00:00+08:00");
        noIntent.setIntent(null);
        when(resumeRepository.findOpenToRecommend()).thenReturn(List.of(shanghai, shanghaiCity, beijing, noIntent));

        assertThat(ids(service.talentSearch(HR, null, "上海", null, 1, 10))).containsExactly("sh");
        assertThat(ids(service.talentSearch(HR, null, " 上海 ", null, 1, 10))).containsExactly("sh");
        assertThat(ids(service.talentSearch(HR, null, "上海市", null, 1, 10))).containsExactly("sh-city");
        assertThat(ids(service.talentSearch(HR, null, "广州", null, 1, 10))).isEmpty();
    }

    @Test
    void category_containsIgnoreCaseOnExpectedCategory() {
        ResumeDocument mobile = doc("mobile", "OPEN_TO_RECOMMEND", "张三", "上海", "移动端开发", "2026-01-03T00:00:00+08:00");
        ResumeDocument java = doc("java", "OPEN_TO_RECOMMEND", "李四", "上海", "Java开发", "2026-01-02T00:00:00+08:00");
        ResumeDocument backend = doc("backend", "OPEN_TO_RECOMMEND", "王五", "上海", "后端开发", "2026-01-01T00:00:00+08:00");
        ResumeDocument noIntent = doc("none", "OPEN_TO_RECOMMEND", "赵六", "上海", "移动端开发", "2025-12-31T00:00:00+08:00");
        noIntent.setIntent(null);
        when(resumeRepository.findOpenToRecommend()).thenReturn(List.of(mobile, java, backend, noIntent));

        assertThat(ids(service.talentSearch(HR, null, null, "移动", 1, 10))).containsExactly("mobile");
        assertThat(ids(service.talentSearch(HR, null, null, "java", 1, 10))).containsExactly("java");
        assertThat(ids(service.talentSearch(HR, null, null, "JAVA", 1, 10))).containsExactly("java");
        assertThat(ids(service.talentSearch(HR, null, null, "开发", 1, 10)))
                .containsExactly("mobile", "java", "backend");
        assertThat(ids(service.talentSearch(HR, null, null, "算法", 1, 10))).isEmpty();
    }

    @Test
    void filters_combineAsIntersection() {
        ResumeDocument hit = open("hit", "2026-01-03T00:00:00+08:00");
        hit.setSkills(List.of("Kotlin"));
        ResumeDocument wrongCity = open("wrong-city", "2026-01-02T00:00:00+08:00");
        wrongCity.setIntent(new Intent("北京", "移动端开发", 1, 2, "FULL_TIME"));
        wrongCity.setSkills(List.of("Kotlin"));
        ResumeDocument wrongCategory = open("wrong-category", "2026-01-01T00:00:00+08:00");
        wrongCategory.setIntent(new Intent("上海", "后端开发", 1, 2, "FULL_TIME"));
        wrongCategory.setSkills(List.of("Kotlin"));
        ResumeDocument wrongKeyword = open("wrong-keyword", "2026-01-04T00:00:00+08:00");
        wrongKeyword.setSkills(List.of("Go"));
        when(resumeRepository.findOpenToRecommend()).thenReturn(List.of(hit, wrongCity, wrongCategory, wrongKeyword));

        assertThat(ids(service.talentSearch(HR, "Kotlin", "上海", "移动", 1, 10))).containsExactly("hit");
    }

    // ---- 排序与分页 ----

    @Test
    void sortedByUpdatedAtDesc_usingRealInstant_acrossOffsets_missingLast_idTieBreak() {
        ResumeDocument feb = open("feb", "2026-02-01T00:00:00+08:00");
        ResumeDocument jan = open("jan", "2026-01-01T00:00:00+08:00");
        // 2025-12-31T20:00:00Z == 2026-01-01T04:00:00+08:00（晚于 jan）
        ResumeDocument utc = open("utc", "2025-12-31T20:00:00Z");
        ResumeDocument missing = open("missing", null);
        ResumeDocument tieB = open("tie-b", "2026-02-01T00:00:00+08:00");
        when(resumeRepository.findOpenToRecommend()).thenReturn(List.of(jan, missing, utc, tieB, feb));

        assertThat(ids(service.talentSearch(HR, null, null, null, 1, 10)))
                .containsExactly("feb", "tie-b", "utc", "jan", "missing");
    }

    @Test
    void pagination_slicesFilteredSortedResults_andClampsParams() {
        List<ResumeDocument> docs = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            docs.add(open("r" + i, "2026-01-0" + (5 - i) + "T00:00:00+08:00"));
        }
        when(resumeRepository.findOpenToRecommend()).thenReturn(docs);

        PageResult<TalentSummary> p1 = service.talentSearch(HR, null, null, null, 1, 2);
        assertThat(p1.total()).isEqualTo(5);
        assertThat(p1.page()).isEqualTo(1);
        assertThat(p1.pageSize()).isEqualTo(2);
        assertThat(ids(p1)).containsExactly("r0", "r1");

        PageResult<TalentSummary> p2 = service.talentSearch(HR, null, null, null, 2, 2);
        assertThat(p2.total()).isEqualTo(5);
        assertThat(ids(p2)).containsExactly("r2", "r3");

        PageResult<TalentSummary> p3 = service.talentSearch(HR, null, null, null, 3, 2);
        assertThat(p3.total()).isEqualTo(5);
        assertThat(ids(p3)).containsExactly("r4");

        PageResult<TalentSummary> p4 = service.talentSearch(HR, null, null, null, 4, 2);
        assertThat(p4.total()).isEqualTo(5);
        assertThat(p4.page()).isEqualTo(4);
        assertThat(p4.items()).isEmpty();

        PageResult<TalentSummary> pageZero = service.talentSearch(HR, null, null, null, 0, 2);
        assertThat(pageZero.page()).isEqualTo(1);
        assertThat(ids(pageZero)).containsExactly("r0", "r1");

        PageResult<TalentSummary> sizeZero = service.talentSearch(HR, null, null, null, 1, 0);
        assertThat(sizeZero.pageSize()).isEqualTo(10);
        assertThat(ids(sizeZero)).containsExactly("r0", "r1", "r2", "r3", "r4");

        PageResult<TalentSummary> sizeHuge = service.talentSearch(HR, null, null, null, 1, 1000);
        assertThat(sizeHuge.pageSize()).isEqualTo(PageResult.MAX_PAGE_SIZE);
        assertThat(sizeHuge.total()).isEqualTo(5);
        assertThat(ids(sizeHuge)).hasSize(5);
    }

    @Test
    void pagination_totalReflectsFilteredCount_notAllOpenResumes() {
        List<ResumeDocument> docs = new ArrayList<>();
        for (int i = 0; i < 4; i++) {
            ResumeDocument d = open("hit-" + i, "2026-01-0" + (5 - i) + "T00:00:00+08:00");
            d.setSkills(List.of("Kotlin"));
            docs.add(d);
        }
        ResumeDocument other = open("other", "2026-01-09T00:00:00+08:00");
        other.setSkills(List.of("Go"));
        docs.add(other);
        when(resumeRepository.findOpenToRecommend()).thenReturn(docs);

        PageResult<TalentSummary> page = service.talentSearch(HR, "Kotlin", null, null, 2, 3);

        assertThat(page.total()).isEqualTo(4);
        assertThat(page.page()).isEqualTo(2);
        assertThat(page.pageSize()).isEqualTo(3);
        assertThat(ids(page)).containsExactly("hit-3");
    }
}
