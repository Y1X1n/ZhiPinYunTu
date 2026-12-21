package com.zhipinyuntu.job.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.zhipinyuntu.job.domain.Channel;
import com.zhipinyuntu.job.domain.Job;
import com.zhipinyuntu.job.domain.JobStatus;
import com.zhipinyuntu.job.repository.ChannelRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.mock.http.client.MockClientHttpRequest;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import java.lang.reflect.Field;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withException;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

/**
 * ChannelDispatchService 单测（M8_CONTRACTS §5.2）：HMAC-SHA256 签名 / 常量时间验签、PUBLISH / OFFLINE / PING 载荷与请求头、
 * 2xx → SUCCESS / 非 2xx 与异常 → FAILED（httpStatus、error 截断 300）、每次写 dist_deliveries、仅推送启用渠道。
 */
class ChannelDispatchServiceTest {

    private static final String SECRET = "channel-secret-123";
    private static final long JOB_ID = 1001L;
    private static final String UUID_REGEX =
            "[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}";

    private ChannelRepository channelRepository;
    private MockRestServiceServer server;
    private RestClient.Builder builder;
    private ChannelDispatchService service;
    private ChannelDispatchService strictService;
    private final ObjectMapper objectMapper = new ObjectMapper();

    @BeforeEach
    void setUp() {
        channelRepository = mock(ChannelRepository.class);
        builder = RestClient.builder();
        server = MockRestServiceServer.bindTo(builder).build();
        // 测试注入同步 Executor（Runnable::run），异步分发立即在同线程执行；默认放行本地测试域名
        service = new ChannelDispatchService(channelRepository, objectMapper, builder.build(),
                new WebhookUrlGuard(true), Runnable::run);
        strictService = new ChannelDispatchService(channelRepository, objectMapper, builder.build(),
                new WebhookUrlGuard(false), Runnable::run);
    }

    private static Channel channel(long id, String url) {
        return new Channel(id, "渠道" + id, url, SECRET, true, null, null);
    }

    private static Job job() {
        OffsetDateTime now = OffsetDateTime.of(2026, 12, 21, 10, 0, 0, 0, OffsetDateTime.now().getOffset());
        return new Job(JOB_ID, 42L, 7L, "某某科技", "Java后端开发工程师", "技术", "上海", "FULL_TIME",
                15000, 25000, false, "3-5年", "本科", 2, "负责后端开发", null, JobStatus.PUBLISHED,
                null, null, null, 10, 3, 1, now, now);
    }

    private JsonNode readBody(MockClientHttpRequest request) throws Exception {
        return objectMapper.readTree(request.getBodyAsBytes());
    }

    // ------------------------------------------------------------------ 签名

    @Test
    void signHex_matchesKnownHmacSha256Vector() {
        byte[] body = "hello".getBytes(StandardCharsets.UTF_8);
        String hex = ChannelDispatchService.signHex("secret", body);
        assertThat(hex).isEqualTo("88aab3ede8d3adf94d26ab90d3bafd4a2083070c3bcce9c014ee04a443847c0b");
        assertThat(ChannelDispatchService.signatureHeader("secret", body))
                .isEqualTo("sha256=" + hex);
    }

    @Test
    void verifySignature_acceptsPrefixedAndRawHex_rejectsMismatchAndMissing() {
        byte[] body = "{\"jobId\":1}".getBytes(StandardCharsets.UTF_8);
        String hex = ChannelDispatchService.signHex(SECRET, body);

        assertThat(ChannelDispatchService.verifySignature(SECRET, body, "sha256=" + hex)).isTrue();
        assertThat(ChannelDispatchService.verifySignature(SECRET, body, hex)).isTrue();
        assertThat(ChannelDispatchService.verifySignature(SECRET, body, "sha256=" + hex.toUpperCase())).isTrue();
        assertThat(ChannelDispatchService.verifySignature(SECRET, body, "sha256=deadbeef")).isFalse();
        assertThat(ChannelDispatchService.verifySignature(SECRET, body, null)).isFalse();
        assertThat(ChannelDispatchService.verifySignature(SECRET, body, "   ")).isFalse();
        assertThat(ChannelDispatchService.verifySignature("other-secret", body, "sha256=" + hex)).isFalse();
        assertThat(ChannelDispatchService.verifySignature(SECRET, "tampered".getBytes(StandardCharsets.UTF_8),
                "sha256=" + hex)).isFalse();
    }

    // ------------------------------------------------------------------ PUBLISH / OFFLINE

    @Test
    void dispatchPublish_sendsSignedPayloadAndRecordsSuccessDelivery() throws Exception {
        Channel channel = channel(1L, "http://sink.test/hook-a");
        when(channelRepository.listEnabled()).thenReturn(List.of(channel));
        AtomicReference<MockClientHttpRequest> captured = new AtomicReference<>();
        server.expect(requestTo("http://sink.test/hook-a"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(request -> captured.set((MockClientHttpRequest) request))
                .andRespond(withSuccess("{\"ok\":true}", MediaType.APPLICATION_JSON));

        service.dispatchPublish(job());

        server.verify();
        MockClientHttpRequest request = captured.get();
        assertThat(request.getHeaders().getFirst("X-Zpy-Event")).isEqualTo("PUBLISH");
        assertThat(request.getHeaders().getFirst("X-Zpy-Delivery")).matches(UUID_REGEX);
        assertThat(request.getHeaders().getContentType()).isEqualTo(MediaType.APPLICATION_JSON);
        byte[] raw = request.getBodyAsBytes();
        assertThat(request.getHeaders().getFirst("X-Zpy-Signature"))
                .isEqualTo("sha256=" + ChannelDispatchService.signHex(SECRET, raw));
        JsonNode payload = readBody(request);
        assertThat(payload.path("event").asText()).isEqualTo("PUBLISH");
        assertThat(payload.path("occurredAt").asText()).isNotBlank();
        JsonNode jobNode = payload.path("job");
        assertThat(jobNode.path("id").asLong()).isEqualTo(JOB_ID);
        assertThat(jobNode.path("title").asText()).isEqualTo("Java后端开发工程师");
        assertThat(jobNode.path("category").asText()).isEqualTo("技术");
        assertThat(jobNode.path("city").asText()).isEqualTo("上海");
        assertThat(jobNode.path("workType").asText()).isEqualTo("FULL_TIME");
        assertThat(jobNode.path("salaryMin").asInt()).isEqualTo(15000);
        assertThat(jobNode.path("salaryMax").asInt()).isEqualTo(25000);
        assertThat(jobNode.path("salaryNegotiable").asBoolean()).isFalse();
        assertThat(jobNode.path("experience").asText()).isEqualTo("3-5年");
        assertThat(jobNode.path("education").asText()).isEqualTo("本科");
        assertThat(jobNode.path("headcount").asInt()).isEqualTo(2);
        assertThat(jobNode.path("description").asText()).isEqualTo("负责后端开发");
        assertThat(jobNode.path("companyId").asLong()).isEqualTo(7L);
        assertThat(jobNode.path("companyName").asText()).isEqualTo("某某科技");
        verify(channelRepository).insertDelivery(1L, JOB_ID, "PUBLISH", "SUCCESS", 200, null);
    }

    @Test
    void dispatchOffline_sendsOfflineEvent() throws Exception {
        Channel channel = channel(2L, "http://sink.test/hook-b");
        when(channelRepository.listEnabled()).thenReturn(List.of(channel));
        AtomicReference<MockClientHttpRequest> captured = new AtomicReference<>();
        server.expect(requestTo("http://sink.test/hook-b"))
                .andExpect(request -> captured.set((MockClientHttpRequest) request))
                .andRespond(withSuccess("{}", MediaType.APPLICATION_JSON));

        service.dispatchOffline(job());

        server.verify();
        assertThat(captured.get().getHeaders().getFirst("X-Zpy-Event")).isEqualTo("OFFLINE");
        JsonNode payload = readBody(captured.get());
        assertThat(payload.path("event").asText()).isEqualTo("OFFLINE");
        assertThat(payload.path("job").path("id").asLong()).isEqualTo(JOB_ID);
        verify(channelRepository).insertDelivery(2L, JOB_ID, "OFFLINE", "SUCCESS", 200, null);
    }

    @Test
    void dispatchPublish_sendsToAllEnabledChannels_successAndFailureRecordedPerChannel() throws Exception {
        Channel ok = channel(1L, "http://sink.test/ok");
        Channel bad = channel(2L, "http://sink.test/bad");
        when(channelRepository.listEnabled()).thenReturn(List.of(ok, bad));
        server.expect(requestTo("http://sink.test/ok"))
                .andRespond(withSuccess("{}", MediaType.APPLICATION_JSON));
        server.expect(requestTo("http://sink.test/bad"))
                .andRespond(withStatus(HttpStatus.INTERNAL_SERVER_ERROR).body("downstream boom"));

        service.dispatchPublish(job());

        server.verify();
        verify(channelRepository).insertDelivery(1L, JOB_ID, "PUBLISH", "SUCCESS", 200, null);
        verify(channelRepository).insertDelivery(eq(2L), eq(JOB_ID), eq("PUBLISH"), eq("FAILED"), eq(500),
                org.mockito.ArgumentMatchers.argThat(error ->
                        error != null && error.contains("HTTP 500") && error.contains("downstream boom")
                                && error.length() <= 300));
    }

    @Test
    void dispatchPublish_non2xxLongBody_truncatesErrorTo300Chars() throws Exception {
        Channel bad = channel(1L, "http://sink.test/bad");
        when(channelRepository.listEnabled()).thenReturn(List.of(bad));
        server.expect(requestTo("http://sink.test/bad"))
                .andRespond(withStatus(HttpStatus.BAD_GATEWAY).body("e".repeat(500)));

        service.dispatchPublish(job());

        verify(channelRepository).insertDelivery(eq(1L), eq(JOB_ID), eq("PUBLISH"), eq("FAILED"), eq(502),
                org.mockito.ArgumentMatchers.argThat(error -> error != null && error.length() == 300));
    }

    @Test
    void dispatchPublish_exception_recordsFailedWithoutHttpStatus() throws Exception {
        Channel bad = channel(1L, "http://sink.test/timeout");
        when(channelRepository.listEnabled()).thenReturn(List.of(bad));
        server.expect(requestTo("http://sink.test/timeout"))
                .andRespond(withException(new SocketTimeoutException("read timed out")));

        service.dispatchPublish(job());

        verify(channelRepository).insertDelivery(eq(1L), eq(JOB_ID), eq("PUBLISH"), eq("FAILED"), isNull(),
                org.mockito.ArgumentMatchers.argThat(error -> error != null && error.length() <= 300));
    }

    @Test
    void dispatchPublish_noEnabledChannels_skipsHttpAndDelivery() {
        when(channelRepository.listEnabled()).thenReturn(List.of());

        service.dispatchPublish(job());

        server.verify();
        verify(channelRepository, never()).insertDelivery(anyLong(), anyLong(), any(), any(), any(), any());
    }

    @Test
    void dispatchPublish_repositoryFailure_isSwallowed() {
        when(channelRepository.listEnabled()).thenThrow(new IllegalStateException("db down"));

        assertThatCode(() -> service.dispatchPublish(job())).doesNotThrowAnyException();
        server.verify();
    }

    @Test
    void dispatchPublish_nullJob_isNoOp() {
        service.dispatchPublish(null);
        service.dispatchOffline(null);

        verifyNoInteractions(channelRepository);
        server.verify();
    }

    // ------------------------------------------------------------------ PING（测试推送）

    @Test
    void testPush_sendsPingAndRecordsDeliveryWithJobIdZero() throws Exception {
        Channel channel = channel(3L, "http://sink.test/ping");
        AtomicReference<MockClientHttpRequest> captured = new AtomicReference<>();
        server.expect(requestTo("http://sink.test/ping"))
                .andExpect(request -> captured.set((MockClientHttpRequest) request))
                .andRespond(withSuccess("{}", MediaType.APPLICATION_JSON));

        ChannelDispatchService.DeliveryOutcome outcome = service.testPush(channel);

        server.verify();
        assertThat(outcome.status()).isEqualTo("SUCCESS");
        assertThat(outcome.httpStatus()).isEqualTo(200);
        assertThat(outcome.error()).isNull();
        MockClientHttpRequest request = captured.get();
        assertThat(request.getHeaders().getFirst("X-Zpy-Event")).isEqualTo("PING");
        assertThat(request.getHeaders().getFirst("X-Zpy-Delivery")).matches(UUID_REGEX);
        byte[] raw = request.getBodyAsBytes();
        assertThat(request.getHeaders().getFirst("X-Zpy-Signature"))
                .isEqualTo("sha256=" + ChannelDispatchService.signHex(SECRET, raw));
        JsonNode payload = objectMapper.readTree(raw);
        assertThat(payload.path("event").asText()).isEqualTo("PING");
        assertThat(payload.path("occurredAt").asText()).isNotBlank();
        assertThat(payload.has("job")).isTrue();
        assertThat(payload.path("job").isNull()).isTrue();
        verify(channelRepository).insertDelivery(3L, 0L, "PING", "SUCCESS", 200, null);
    }

    @Test
    void testPush_failureReturnsFailedOutcomeAndRecordsDelivery() {
        Channel channel = channel(4L, "http://sink.test/fail");
        server.expect(requestTo("http://sink.test/fail"))
                .andRespond(withStatus(HttpStatus.SERVICE_UNAVAILABLE).body("unavailable"));

        ChannelDispatchService.DeliveryOutcome outcome = service.testPush(channel);

        assertThat(outcome.status()).isEqualTo("FAILED");
        assertThat(outcome.httpStatus()).isEqualTo(503);
        assertThat(outcome.error()).contains("HTTP 503");
        verify(channelRepository).insertDelivery(eq(4L), eq(0L), eq("PING"), eq("FAILED"), eq(503), any());
    }

    // ------------------------------------------------------------------ SSRF 守卫（每次请求前再次校验）

    @Test
    void testPush_privateHostRejectedByGuard_recordsFailedDeliveryWithoutHttpCall() {
        Channel channel = channel(5L, "http://127.0.0.1:18099/hook");

        ChannelDispatchService.DeliveryOutcome outcome = strictService.testPush(channel);

        server.verify();
        assertThat(outcome.status()).isEqualTo("FAILED");
        assertThat(outcome.httpStatus()).isNull();
        assertThat(outcome.error()).isEqualTo("Webhook 地址不允许指向内网或保留地址");
        verify(channelRepository).insertDelivery(eq(5L), eq(0L), eq("PING"), eq("FAILED"), isNull(),
                eq("Webhook 地址不允许指向内网或保留地址"));
    }

    @Test
    void testPush_unresolvableHostRejectedByGuard_recordsFailedDelivery() {
        Channel channel = channel(6L, "https://zpy-nonexistent-webhook-host.invalid/hook");

        ChannelDispatchService.DeliveryOutcome outcome = strictService.testPush(channel);

        server.verify();
        assertThat(outcome.status()).isEqualTo("FAILED");
        assertThat(outcome.httpStatus()).isNull();
        assertThat(outcome.error()).isEqualTo("Webhook 域名无法解析");
        verify(channelRepository).insertDelivery(eq(6L), eq(0L), eq("PING"), eq("FAILED"), isNull(),
                eq("Webhook 域名无法解析"));
    }

    @Test
    void dispatchPublish_privateHostRejectedByGuard_recordsFailedDeliveryForEachChannel() {
        Channel reserved = channel(1L, "http://10.0.0.8/hook");
        Channel metadata = channel(2L, "http://169.254.169.254/latest/meta-data");
        when(channelRepository.listEnabled()).thenReturn(List.of(reserved, metadata));

        strictService.dispatchPublish(job());

        server.verify();
        verify(channelRepository).insertDelivery(eq(1L), eq(JOB_ID), eq("PUBLISH"), eq("FAILED"), isNull(),
                eq("Webhook 地址不允许指向内网或保留地址"));
        verify(channelRepository).insertDelivery(eq(2L), eq(JOB_ID), eq("PUBLISH"), eq("FAILED"), isNull(),
                eq("Webhook 地址不允许指向内网或保留地址"));
    }

    @Test
    void dispatchPublish_publicHostAllowedWithStrictGuard_sendsRequest() {
        Channel channel = channel(1L, "http://93.184.216.34/hook");
        when(channelRepository.listEnabled()).thenReturn(List.of(channel));
        server.expect(requestTo("http://93.184.216.34/hook"))
                .andRespond(withSuccess("{}", MediaType.APPLICATION_JSON));

        strictService.dispatchPublish(job());

        server.verify();
        verify(channelRepository).insertDelivery(1L, JOB_ID, "PUBLISH", "SUCCESS", 200, null);
    }

    @Test
    void truncate_limitsLength() {
        assertThat(ChannelDispatchService.truncate(null, 10)).isNull();
        assertThat(ChannelDispatchService.truncate("abc", 10)).isEqualTo("abc");
        assertThat(ChannelDispatchService.truncate("0123456789abc", 10)).isEqualTo("0123456789");
    }

    // ------------------------------------------------------------------ 默认线程池（有界队列 + 拒绝丢弃 + @PreDestroy 关闭）

    @Test
    void defaultExecutor_isBoundedDaemonPoolWithDiscardHandlerAndShutsDownOnPreDestroy() throws Exception {
        ChannelDispatchService defaultService = new ChannelDispatchService(channelRepository, objectMapper,
                RestClient.builder().build(), new WebhookUrlGuard(true));
        Field executorField = ChannelDispatchService.class.getDeclaredField("executor");
        executorField.setAccessible(true);
        ThreadPoolExecutor pool = (ThreadPoolExecutor) executorField.get(defaultService);

        assertThat(pool.getCorePoolSize()).isEqualTo(2);
        assertThat(pool.getMaximumPoolSize()).isEqualTo(2);
        assertThat(pool.getQueue()).isInstanceOf(LinkedBlockingQueue.class);
        assertThat(pool.getQueue().remainingCapacity()).isEqualTo(500);
        // 拒绝策略仅记录 warn 并丢弃，不抛异常
        assertThatCode(() -> pool.getRejectedExecutionHandler().rejectedExecution(() -> { }, pool))
                .doesNotThrowAnyException();

        defaultService.shutdown();

        assertThat(pool.isShutdown()).isTrue();
    }
}
