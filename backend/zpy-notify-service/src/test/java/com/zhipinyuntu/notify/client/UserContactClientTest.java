package com.zhipinyuntu.notify.client;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withServerError;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

/**
 * UserContactClient 单测（MockRestServiceServer）：带 X-Internal-Token 调用
 * {@code GET /api/user/internal/users/{id}/contact}，解析 {email, phone, nickname}；
 * 业务错误 / HTTP 异常 / 非法响应一律返回 empty。
 */
class UserContactClientTest {

    private static final String BASE_URL = "http://user.test";
    private static final String TOKEN = "test-internal-token";
    private static final String CONTACT_URL = BASE_URL + "/api/user/internal/users/42/contact";

    private MockRestServiceServer server;
    private UserContactClient client;

    @BeforeEach
    void setUp() {
        RestClient.Builder builder = RestClient.builder().baseUrl(BASE_URL);
        server = MockRestServiceServer.bindTo(builder).build();
        client = new UserContactClient(builder.build(), new ObjectMapper(), TOKEN);
    }

    @Test
    void findContact_sendsInternalToken_andParsesContact() {
        server.expect(requestTo(CONTACT_URL))
                .andExpect(method(HttpMethod.GET))
                .andExpect(header("X-Internal-Token", TOKEN))
                .andRespond(withSuccess("{\"code\":0,\"message\":\"ok\",\"data\":{\"id\":42,"
                        + "\"phone\":\"13800138000\",\"email\":\"seeker@example.com\","
                        + "\"nickname\":\"小张\",\"status\":\"ACTIVE\"}}", MediaType.APPLICATION_JSON));

        Optional<UserContactClient.UserContact> contact = client.findContact(42L);

        assertThat(contact).isPresent();
        assertThat(contact.get().email()).isEqualTo("seeker@example.com");
        assertThat(contact.get().phone()).isEqualTo("13800138000");
        assertThat(contact.get().nickname()).isEqualTo("小张");
        server.verify();
    }

    @Test
    void findContact_missingOptionalFields_returnsNulls() {
        server.expect(requestTo(CONTACT_URL))
                .andRespond(withSuccess("{\"code\":0,\"message\":\"ok\",\"data\":{\"id\":42,"
                        + "\"phone\":null,\"email\":\"  \",\"nickname\":\"小张\",\"status\":\"ACTIVE\"}}",
                        MediaType.APPLICATION_JSON));

        Optional<UserContactClient.UserContact> contact = client.findContact(42L);

        assertThat(contact).isPresent();
        assertThat(contact.get().phone()).isNull();
        assertThat(contact.get().email()).isNull();
        assertThat(contact.get().nickname()).isEqualTo("小张");
    }

    @Test
    void findContact_userNotFound21001_returnsEmpty() {
        server.expect(requestTo(CONTACT_URL))
                .andRespond(withSuccess("{\"code\":21001,\"message\":\"用户不存在\",\"data\":null}",
                        MediaType.APPLICATION_JSON));

        assertThat(client.findContact(42L)).isEmpty();
        server.verify();
    }

    @Test
    void findContact_httpServerError_returnsEmpty() {
        server.expect(requestTo(CONTACT_URL)).andRespond(withServerError());

        assertThat(client.findContact(42L)).isEmpty();
    }

    @Test
    void findContact_missingData_returnsEmpty() {
        server.expect(requestTo(CONTACT_URL))
                .andRespond(withSuccess("{\"code\":0,\"message\":\"ok\",\"data\":null}",
                        MediaType.APPLICATION_JSON));

        assertThat(client.findContact(42L)).isEmpty();
    }

    @Test
    void findContact_malformedJson_returnsEmpty() {
        server.expect(requestTo(CONTACT_URL))
                .andRespond(withSuccess("{not-json", MediaType.APPLICATION_JSON));

        assertThat(client.findContact(42L)).isEmpty();
    }

    @Test
    void findContact_nonPositiveUserId_returnsEmptyWithoutHttpCall() {
        assertThat(client.findContact(0L)).isEmpty();
        assertThat(client.findContact(-1L)).isEmpty();
        server.verify();
    }
}
