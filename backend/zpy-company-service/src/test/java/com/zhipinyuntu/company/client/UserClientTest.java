package com.zhipinyuntu.company.client;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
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
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

/**
 * UserClient 单测（MockRestServiceServer）：带 X-Internal-Token 调用 user-service 内部按手机号查询；
 * 成功解析 {id, nickname, phone, role, status}，业务错误（21001 / 10002）、HTTP 异常、非法响应一律返回 empty。
 */
class UserClientTest {

    private static final String BASE_URL = "http://user.test";
    private static final String TOKEN = "test-internal-token";
    private static final String PHONE = "13912345678";

    private MockRestServiceServer server;
    private UserClient client;

    @BeforeEach
    void setUp() {
        RestClient.Builder builder = RestClient.builder().baseUrl(BASE_URL);
        server = MockRestServiceServer.bindTo(builder).build();
        client = new UserClient(builder.build(), new ObjectMapper(), TOKEN);
    }

    @Test
    void findByPhone_sendsInternalToken_andParsesUserInfo() {
        server.expect(requestTo(BASE_URL + "/api/user/internal/users/by-phone/" + PHONE))
                .andExpect(method(HttpMethod.GET))
                .andExpect(header("X-Internal-Token", TOKEN))
                .andRespond(withSuccess("{\"code\":0,\"message\":\"ok\",\"data\":{\"id\":11,\"nickname\":\"小招\","
                        + "\"phone\":\"" + PHONE + "\",\"role\":\"HR\",\"status\":\"ACTIVE\"}}",
                        MediaType.APPLICATION_JSON));

        Optional<UserClient.UserInfo> user = client.findByPhone(PHONE);

        assertThat(user).isPresent();
        assertThat(user.get().id()).isEqualTo(11L);
        assertThat(user.get().nickname()).isEqualTo("小招");
        assertThat(user.get().phone()).isEqualTo(PHONE);
        assertThat(user.get().role()).isEqualTo("HR");
        assertThat(user.get().status()).isEqualTo("ACTIVE");
        server.verify();
    }

    @Test
    void findByPhone_userNotFound21001_returnsEmpty() {
        server.expect(requestTo(BASE_URL + "/api/user/internal/users/by-phone/" + PHONE))
                .andRespond(withSuccess("{\"code\":21001,\"message\":\"用户不存在\",\"data\":null}",
                        MediaType.APPLICATION_JSON));

        assertThat(client.findByPhone(PHONE)).isEmpty();
        server.verify();
    }

    @Test
    void findByPhone_httpError_returnsEmpty() {
        server.expect(requestTo(BASE_URL + "/api/user/internal/users/by-phone/" + PHONE))
                .andRespond(withServerError());

        assertThat(client.findByPhone(PHONE)).isEmpty();
    }

    @Test
    void findByPhone_forbidden403_returnsEmpty() {
        server.expect(requestTo(BASE_URL + "/api/user/internal/users/by-phone/" + PHONE))
                .andRespond(withStatus(org.springframework.http.HttpStatus.FORBIDDEN)
                        .contentType(MediaType.APPLICATION_JSON)
                        .body("{\"code\":20003,\"message\":\"无权限访问\",\"data\":null}"));

        assertThat(client.findByPhone(PHONE)).isEmpty();
    }

    @Test
    void findByPhone_missingData_returnsEmpty() {
        server.expect(requestTo(BASE_URL + "/api/user/internal/users/by-phone/" + PHONE))
                .andRespond(withSuccess("{\"code\":0,\"message\":\"ok\",\"data\":null}",
                        MediaType.APPLICATION_JSON));

        assertThat(client.findByPhone(PHONE)).isEmpty();
        server.verify();
    }
}
