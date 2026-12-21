package com.zhipinyuntu.job.client;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

/**
 * ResumeClient 单测（MockRestServiceServer）：resume-service 响应解析（列表 / 分页包装 / 默认简历选择）、
 * 404 / 非 2xx / 非 0 业务码 / 空列表 / 无 Authorization 一律优雅降级为空（推荐走 LATEST）。
 */
class ResumeClientTest {

    private static final String BASE_URL = "http://resume.test";
    private static final String AUTH = "Bearer seeker-token";

    private MockRestServiceServer server;
    private ResumeClient client;

    @BeforeEach
    void setUp() {
        RestClient.Builder builder = RestClient.builder().baseUrl(BASE_URL);
        server = MockRestServiceServer.bindTo(builder).build();
        client = new ResumeClient(builder.build(), new ObjectMapper());
    }

    @Test
    void fetchDefaultResumeIntent_listResponse_picksDefaultResumeIntentAndSkills() {
        server.expect(requestTo(BASE_URL + "/api/resume/resumes/mine"))
                .andExpect(method(HttpMethod.GET))
                .andExpect(header(HttpHeaders.AUTHORIZATION, AUTH))
                .andRespond(withSuccess("""
                        {"code":0,"message":"ok","data":[
                          {"_id":"r2","isDefault":false,"intent":{"expectedCity":"北京","expectedCategory":"产品经理"},"skills":["Axure"]},
                          {"_id":"r1","isDefault":true,"intent":{"expectedCity":"上海","expectedCategory":"Java开发"},"skills":["Java","Spring Boot"]}
                        ]}
                        """, MediaType.APPLICATION_JSON));

        var result = client.fetchDefaultResumeIntent(AUTH);

        assertThat(result).isPresent();
        assertThat(result.get().expectedCity()).isEqualTo("上海");
        assertThat(result.get().expectedCategory()).isEqualTo("Java开发");
        assertThat(result.get().skills()).containsExactly("Java", "Spring Boot");
        server.verify();
    }

    @Test
    void fetchDefaultResumeIntent_pageResultResponse_supported() {
        server.expect(requestTo(BASE_URL + "/api/resume/resumes/mine"))
                .andRespond(withSuccess("""
                        {"code":0,"message":"ok","data":{"total":1,"page":1,"pageSize":10,"items":[
                          {"_id":"r1","isDefault":true,"intent":{"expectedCity":"深圳","expectedCategory":"前端开发"},"skills":["Vue"]}]}}
                        """, MediaType.APPLICATION_JSON));

        var result = client.fetchDefaultResumeIntent(AUTH);

        assertThat(result).isPresent();
        assertThat(result.get().expectedCity()).isEqualTo("深圳");
        assertThat(result.get().skills()).containsExactly("Vue");
    }

    @Test
    void fetchDefaultResumeIntent_noDefaultFlag_picksFirstResume() {
        server.expect(requestTo(BASE_URL + "/api/resume/resumes/mine"))
                .andRespond(withSuccess("""
                        {"code":0,"data":[{"_id":"r1","intent":{"expectedCity":"杭州","expectedCategory":"测试"},"skills":[]}]}
                        """, MediaType.APPLICATION_JSON));

        var result = client.fetchDefaultResumeIntent(AUTH);

        assertThat(result).isPresent();
        assertThat(result.get().expectedCity()).isEqualTo("杭州");
        assertThat(result.get().skills()).isEmpty();
    }

    @Test
    void fetchDefaultResumeIntent_404_returnsEmpty() {
        server.expect(requestTo(BASE_URL + "/api/resume/resumes/mine"))
                .andRespond(withStatus(HttpStatus.NOT_FOUND));

        assertThat(client.fetchDefaultResumeIntent(AUTH)).isEmpty();
    }

    @Test
    void fetchDefaultResumeIntent_500_returnsEmpty() {
        server.expect(requestTo(BASE_URL + "/api/resume/resumes/mine"))
                .andRespond(withStatus(HttpStatus.INTERNAL_SERVER_ERROR));

        assertThat(client.fetchDefaultResumeIntent(AUTH)).isEmpty();
    }

    @Test
    void fetchDefaultResumeIntent_emptyList_returnsEmpty() {
        server.expect(requestTo(BASE_URL + "/api/resume/resumes/mine"))
                .andRespond(withSuccess("{\"code\":0,\"data\":[]}", MediaType.APPLICATION_JSON));

        assertThat(client.fetchDefaultResumeIntent(AUTH)).isEmpty();
    }

    @Test
    void fetchDefaultResumeIntent_resumeWithoutIntentOrSkills_returnsEmpty() {
        server.expect(requestTo(BASE_URL + "/api/resume/resumes/mine"))
                .andRespond(withSuccess("{\"code\":0,\"data\":[{\"_id\":\"r1\",\"intent\":{},\"skills\":[]}]}",
                        MediaType.APPLICATION_JSON));

        assertThat(client.fetchDefaultResumeIntent(AUTH)).isEmpty();
    }

    @Test
    void fetchDefaultResumeIntent_profileOnlyResume_noIntentOrSkills_isParsedWithProfileText() {
        server.expect(requestTo(BASE_URL + "/api/resume/resumes/mine"))
                .andRespond(withSuccess("""
                        {"code":0,"data":[{"id":"resume-profile-only","isDefault":true,
                         "intent":{},"skills":[],
                         "selfEvaluation":"热爱后端开发，熟悉分布式系统"}]}
                        """, MediaType.APPLICATION_JSON));

        var result = client.fetchDefaultResumeIntent(AUTH);

        assertThat(result).isPresent();
        assertThat(result.get().resumeId()).isEqualTo("resume-profile-only");
        assertThat(result.get().profileText()).isEqualTo("自我评价：热爱后端开发，熟悉分布式系统");
        assertThat(result.get().expectedCity()).isNull();
        assertThat(result.get().expectedCategory()).isNull();
        assertThat(result.get().skills()).isEmpty();
    }

    @Test
    void fetchDefaultResumeIntent_experienceOnlyResume_isParsedWithProfileText() {
        server.expect(requestTo(BASE_URL + "/api/resume/resumes/mine"))
                .andRespond(withSuccess("""
                        {"code":0,"data":[{"_id":"resume-exp-only",
                         "experiences":[{"company":"某某科技","title":"后端工程师","description":"负责订单系统"}]}]}
                        """, MediaType.APPLICATION_JSON));

        var result = client.fetchDefaultResumeIntent(AUTH);

        assertThat(result).isPresent();
        assertThat(result.get().resumeId()).isEqualTo("resume-exp-only");
        assertThat(result.get().profileText()).contains("工作经历：某某科技 后端工程师 负责订单系统");
    }

    @Test
    void fetchDefaultResumeIntent_picksLatestExperienceAndProjectByStartDateDesc() {
        server.expect(requestTo(BASE_URL + "/api/resume/resumes/mine"))
                .andRespond(withSuccess("""
                        {"code":0,"data":[{"id":"resume-unordered","isDefault":true,
                         "experiences":[
                           {"company":"旧公司","title":"实习生","startDate":"2019-07","endDate":"2021-06","description":"旧经历"},
                           {"company":"新公司","title":"高级工程师","startDate":"2022-03","endDate":"至今","description":"新经历"}
                         ],
                         "projects":[
                           {"name":"旧项目","role":"开发","startDate":"2021-01","endDate":"2021-12","description":"旧项目描述"},
                           {"name":"新项目","role":"负责人","startDate":"2023-05","endDate":"至今","description":"新项目描述"}
                         ]}]}
                        """, MediaType.APPLICATION_JSON));

        var result = client.fetchDefaultResumeIntent(AUTH);

        assertThat(result).isPresent();
        assertThat(result.get().profileText())
                .contains("工作经历：新公司 高级工程师 新经历")
                .contains("项目经历：新项目 负责人 新项目描述")
                .doesNotContain("旧公司").doesNotContain("旧经历")
                .doesNotContain("旧项目").doesNotContain("旧项目描述");
    }

    @Test
    void fetchDefaultResumeIntent_missingStartDateFallsBackToFirstEntry() {
        server.expect(requestTo(BASE_URL + "/api/resume/resumes/mine"))
                .andRespond(withSuccess("""
                        {"code":0,"data":[{"id":"resume-no-date","isDefault":true,
                         "experiences":[
                           {"company":"首段公司","title":"工程师","description":"首段描述"},
                           {"company":"无日期公司","title":"顾问","description":"无日期描述"}
                         ],
                         "projects":[
                           {"name":"首个项目","role":"后端","description":"首个描述"}
                         ]}]}
                        """, MediaType.APPLICATION_JSON));

        var result = client.fetchDefaultResumeIntent(AUTH);

        assertThat(result).isPresent();
        assertThat(result.get().profileText())
                .contains("工作经历：首段公司 工程师 首段描述")
                .contains("项目经历：首个项目 后端 首个描述")
                .doesNotContain("无日期公司");
    }

    @Test
    void fetchDefaultResumeIntent_nonZeroCode_returnsEmpty() {
        server.expect(requestTo(BASE_URL + "/api/resume/resumes/mine"))
                .andRespond(withSuccess("{\"code\":20001,\"message\":\"未登录\",\"data\":null}",
                        MediaType.APPLICATION_JSON));

        assertThat(client.fetchDefaultResumeIntent(AUTH)).isEmpty();
    }

    @Test
    void fetchDefaultResumeIntent_missingAuthorization_returnsEmptyWithoutHttpCall() {
        assertThat(client.fetchDefaultResumeIntent(null)).isEmpty();
        assertThat(client.fetchDefaultResumeIntent("  ")).isEmpty();
        server.verify();
    }

    // ------------------------------------------------------------------ M8 向量字段（resumeId / profileText）

    @Test
    void fetchDefaultResumeIntent_richResume_parsesResumeIdAndProfileText() {
        server.expect(requestTo(BASE_URL + "/api/resume/resumes/mine"))
                .andRespond(withSuccess("""
                        {"code":0,"message":"ok","data":[
                          {"id":"resume-uid-1","isDefault":true,
                           "intent":{"expectedCity":"上海","expectedCategory":"Java开发"},
                           "skills":["Java","Spring Boot"],
                           "selfEvaluation":"5年后端经验，热爱技术",
                           "experiences":[
                             {"company":"某某科技","title":"高级后端工程师","description":"负责订单系统重构"},
                             {"company":"旧公司","title":"实习生","description":"旧经历"}
                           ],
                           "projects":[
                             {"name":"云图平台","role":"后端负责人","description":"微服务架构设计"}
                           ]}
                        ]}
                        """, MediaType.APPLICATION_JSON));

        var result = client.fetchDefaultResumeIntent(AUTH);

        assertThat(result).isPresent();
        assertThat(result.get().resumeId()).isEqualTo("resume-uid-1");
        assertThat(result.get().profileText())
                .contains("Java、Spring Boot")
                .contains("Java开发 上海")
                .contains("5年后端经验，热爱技术")
                .contains("高级后端工程师")
                .contains("负责订单系统重构")
                .contains("云图平台")
                .contains("微服务架构设计")
                .doesNotContain("旧公司");
    }

    @Test
    void fetchDefaultResumeIntent_underscoreIdFallbackAndNullProfileText() {
        server.expect(requestTo(BASE_URL + "/api/resume/resumes/mine"))
                .andRespond(withSuccess("""
                        {"code":0,"data":[{"_id":"mongo-id-1","isDefault":true,
                         "intent":{"expectedCity":"北京"},"skills":[]}]}
                        """, MediaType.APPLICATION_JSON));

        var result = client.fetchDefaultResumeIntent(AUTH);

        assertThat(result).isPresent();
        assertThat(result.get().resumeId()).isEqualTo("mongo-id-1");
        assertThat(result.get().profileText()).isEqualTo("求职意向：北京");
    }

    @Test
    void fetchDefaultResumeIntent_legacyMinimalResume_stillReturnsIntent() {
        server.expect(requestTo(BASE_URL + "/api/resume/resumes/mine"))
                .andRespond(withSuccess("""
                        {"code":0,"data":[{"id":"r1","isDefault":true,
                         "intent":{"expectedCity":"上海","expectedCategory":"Java开发"},"skills":["Java"]}]}
                        """, MediaType.APPLICATION_JSON));

        var result = client.fetchDefaultResumeIntent(AUTH);

        assertThat(result).isPresent();
        assertThat(result.get().expectedCity()).isEqualTo("上海");
        assertThat(result.get().expectedCategory()).isEqualTo("Java开发");
        assertThat(result.get().skills()).containsExactly("Java");
        assertThat(result.get().resumeId()).isEqualTo("r1");
        assertThat(result.get().profileText()).contains("技能：Java").contains("求职意向：Java开发 上海");
    }
}
