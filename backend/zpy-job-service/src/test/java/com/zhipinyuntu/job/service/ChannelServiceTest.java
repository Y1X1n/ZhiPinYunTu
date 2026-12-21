package com.zhipinyuntu.job.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.zhipinyuntu.common.error.BizException;
import com.zhipinyuntu.common.result.PageResult;
import com.zhipinyuntu.job.domain.Channel;
import com.zhipinyuntu.job.dto.CallbackResponse;
import com.zhipinyuntu.job.dto.ChannelEvent;
import com.zhipinyuntu.job.dto.ChannelListItem;
import com.zhipinyuntu.job.dto.ChannelStats;
import com.zhipinyuntu.job.dto.ChannelTestResult;
import com.zhipinyuntu.job.dto.ChannelUpsertRequest;
import com.zhipinyuntu.job.dto.ChannelView;
import com.zhipinyuntu.job.repository.ChannelRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.nio.charset.StandardCharsets;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * ChannelService 单测（M8_CONTRACTS §5.2）：渠道 CRUD 校验 / 统计 / 不泄露 secret、测试推送、事件合并分页、
 * 回传验签与参数校验（40016 / 20003 / 10002 / count 钳制 / externalRef ≤100 / jobId 必填）。
 */
@ExtendWith(MockitoExtension.class)
class ChannelServiceTest {

    private static final String SECRET = "channel-secret-123";
    private static final long CHANNEL_ID = 1L;

    @Mock
    private ChannelRepository channelRepository;
    @Mock
    private ChannelDispatchService channelDispatchService;

    private final ObjectMapper objectMapper = new ObjectMapper().findAndRegisterModules();
    private ChannelService service;
    private ChannelService strictService;

    @BeforeEach
    void setUp() {
        service = new ChannelService(channelRepository, channelDispatchService, objectMapper,
                new WebhookUrlGuard(true));
        strictService = new ChannelService(channelRepository, channelDispatchService, objectMapper,
                new WebhookUrlGuard(false));
    }

    private static Channel channel(long id, boolean enabled) {
        OffsetDateTime time = OffsetDateTime.of(2026, 12, 21, 10, 0, 0, 0, OffsetDateTime.now().getOffset());
        return new Channel(id, "渠道" + id, "https://hook.test/" + id, SECRET, enabled, time, time);
    }

    private static String validJson(String jobIdPart, String eventPart, String countPart, String refPart) {
        StringBuilder sb = new StringBuilder("{");
        boolean first = true;
        for (String part : new String[]{jobIdPart, eventPart, countPart, refPart}) {
            if (part == null) {
                continue;
            }
            if (!first) {
                sb.append(',');
            }
            sb.append(part);
            first = false;
        }
        return sb.append('}').toString();
    }

    // ------------------------------------------------------------------ list

    @Test
    void listChannels_returnsStatsForEachChannelAndNeverLeaksSecret() throws Exception {
        Channel first = channel(1L, true);
        Channel second = channel(2L, false);
        when(channelRepository.listAll()).thenReturn(List.of(first, second));
        when(channelRepository.statsByChannel()).thenReturn(Map.of(1L, new ChannelStats(5, 4, 1, 2)));

        List<ChannelListItem> result = service.listChannels();

        assertThat(result).hasSize(2);
        assertThat(result.get(0).id()).isEqualTo(1L);
        assertThat(result.get(0).webhookUrl()).isEqualTo("https://hook.test/1");
        assertThat(result.get(0).stats()).isEqualTo(new ChannelStats(5, 4, 1, 2));
        assertThat(result.get(1).stats()).isEqualTo(new ChannelStats(0, 0, 0, 0));
        String json = objectMapper.writeValueAsString(result);
        assertThat(json).doesNotContain("secret");
        assertThat(json).doesNotContain(SECRET);
    }

    @Test
    void listChannels_empty_returnsEmptyWithoutStatsQuery() {
        when(channelRepository.listAll()).thenReturn(List.of());

        assertThat(service.listChannels()).isEmpty();
        verify(channelRepository, never()).statsByChannel();
    }

    // ------------------------------------------------------------------ create

    @Test
    void createChannel_success_trimsFieldsAndDefaultsEnabledTrue() {
        Channel saved = new Channel(9L, "新渠道", "https://hook.test/new", "secret-123", true, null, null);
        when(channelRepository.insert("新渠道", "https://hook.test/new", "secret-123", true))
                .thenReturn(Optional.of(saved));

        ChannelView view = service.createChannel(new ChannelUpsertRequest("  新渠道 ", " https://hook.test/new ",
                "secret-123", null));

        assertThat(view.id()).isEqualTo(9L);
        assertThat(view.name()).isEqualTo("新渠道");
        assertThat(view.webhookUrl()).isEqualTo("https://hook.test/new");
        assertThat(view.enabled()).isTrue();
        verify(channelRepository).insert("新渠道", "https://hook.test/new", "secret-123", true);
    }

    @Test
    void createChannel_enabledFalse_respected() {
        Channel saved = new Channel(9L, "新渠道", "http://hook.test/new", "secret-123", false, null, null);
        when(channelRepository.insert("新渠道", "http://hook.test/new", "secret-123", false))
                .thenReturn(Optional.of(saved));

        ChannelView view = service.createChannel(new ChannelUpsertRequest("新渠道", "http://hook.test/new",
                "secret-123", false));

        assertThat(view.enabled()).isFalse();
    }

    @Test
    void createChannel_invalidFields_throw10002WithoutInsert() {
        String longName = "名".repeat(51);
        String longUrl = "https://hook.test/" + "a".repeat(300);
        List<ChannelUpsertRequest> invalid = List.of(
                new ChannelUpsertRequest(null, "https://hook.test/a", "secret-123", null),
                new ChannelUpsertRequest("   ", "https://hook.test/a", "secret-123", null),
                new ChannelUpsertRequest(longName, "https://hook.test/a", "secret-123", null),
                new ChannelUpsertRequest("渠道", null, "secret-123", null),
                new ChannelUpsertRequest("渠道", "ftp://hook.test/a", "secret-123", null),
                new ChannelUpsertRequest("渠道", "hook.test/a", "secret-123", null),
                new ChannelUpsertRequest("渠道", longUrl, "secret-123", null),
                new ChannelUpsertRequest("渠道", "https://hook.test/a", null, null),
                new ChannelUpsertRequest("渠道", "https://hook.test/a", "short", null),
                new ChannelUpsertRequest("渠道", "https://hook.test/a", "s".repeat(65), null));

        for (ChannelUpsertRequest request : invalid) {
            assertThatThrownBy(() -> service.createChannel(request))
                    .as("request %s", request)
                    .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(10002));
        }
        verifyNoInteractions(channelRepository);
    }

    @Test
    void createChannel_privateOrReservedWebhookHost_throws10002WithoutInsert() {
        for (String url : List.of("http://127.0.0.1:8080/hook", "http://localhost/hook",
                "http://10.0.0.5/hook", "http://192.168.1.10/hook", "http://169.254.169.254/hook",
                "http://[::1]/hook", "http://[fc00::1]/hook")) {
            assertThatThrownBy(() -> strictService.createChannel(
                    new ChannelUpsertRequest("渠道", url, "secret-123", null)))
                    .as("url %s", url)
                    .isInstanceOfSatisfying(BizException.class, ex -> {
                        assertThat(ex.getCode()).isEqualTo(10002);
                        assertThat(ex.getMessage()).isEqualTo("Webhook 地址不允许指向内网或保留地址");
                    });
        }
        verifyNoInteractions(channelRepository);
    }

    @Test
    void createChannel_unresolvableWebhookHost_throws10002WithoutInsert() {
        assertThatThrownBy(() -> strictService.createChannel(
                new ChannelUpsertRequest("渠道", "https://zpy-nonexistent-webhook-host.invalid/hook",
                        "secret-123", null)))
                .isInstanceOfSatisfying(BizException.class, ex -> {
                    assertThat(ex.getCode()).isEqualTo(10002);
                    assertThat(ex.getMessage()).isEqualTo("Webhook 域名无法解析");
                });
        verifyNoInteractions(channelRepository);
    }

    @Test
    void createChannel_publicWebhookHost_allowedEvenWithStrictGuard() {
        Channel saved = new Channel(9L, "公网渠道", "https://93.184.216.34/hook", "secret-123", true, null, null);
        when(channelRepository.insert("公网渠道", "https://93.184.216.34/hook", "secret-123", true))
                .thenReturn(Optional.of(saved));

        ChannelView view = strictService.createChannel(
                new ChannelUpsertRequest("公网渠道", "https://93.184.216.34/hook", "secret-123", null));

        assertThat(view.id()).isEqualTo(9L);
        assertThat(view.webhookUrl()).isEqualTo("https://93.184.216.34/hook");
    }

    // ------------------------------------------------------------------ update

    @Test
    void updateChannel_notFound_throws40016() {
        when(channelRepository.findById(99L)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.updateChannel(99L, new ChannelUpsertRequest("x", null, null, null)))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(40016));
        verify(channelRepository, never()).update(anyLong(), any(), any(), any(), anyBoolean());
    }

    @Test
    void updateChannel_partial_fieldsKeepExistingValues() {
        Channel existing = channel(1L, true);
        Channel updated = new Channel(1L, "改名渠道", existing.webhookUrl(), existing.secret(), false,
                existing.createdAt(), existing.updatedAt());
        when(channelRepository.findById(1L)).thenReturn(Optional.of(existing));
        when(channelRepository.update(1L, "改名渠道", existing.webhookUrl(), existing.secret(), false))
                .thenReturn(Optional.of(updated));

        ChannelView view = service.updateChannel(1L, new ChannelUpsertRequest(" 改名渠道 ", null, "", false));

        assertThat(view.name()).isEqualTo("改名渠道");
        assertThat(view.enabled()).isFalse();
        verify(channelRepository).update(1L, "改名渠道", existing.webhookUrl(), existing.secret(), false);
    }

    @Test
    void updateChannel_secretProvided_isUpdated() {
        Channel existing = channel(1L, true);
        Channel updated = new Channel(1L, existing.name(), existing.webhookUrl(), "new-secret-456", true,
                existing.createdAt(), existing.updatedAt());
        when(channelRepository.findById(1L)).thenReturn(Optional.of(existing));
        when(channelRepository.update(1L, existing.name(), existing.webhookUrl(), "new-secret-456", true))
                .thenReturn(Optional.of(updated));

        ChannelView view = service.updateChannel(1L, new ChannelUpsertRequest(null, null, "new-secret-456", null));

        assertThat(view.name()).isEqualTo(existing.name());
        verify(channelRepository).update(1L, existing.name(), existing.webhookUrl(), "new-secret-456", true);
    }

    @Test
    void updateChannel_secretNull_keepsExistingSecret() {
        Channel existing = channel(1L, true);
        when(channelRepository.findById(1L)).thenReturn(Optional.of(existing));
        when(channelRepository.update(1L, existing.name(), "https://hook.test/new", existing.secret(), true))
                .thenReturn(Optional.of(new Channel(1L, existing.name(), "https://hook.test/new",
                        existing.secret(), true, existing.createdAt(), existing.updatedAt())));

        service.updateChannel(1L, new ChannelUpsertRequest(null, "https://hook.test/new", null, null));

        verify(channelRepository).update(1L, existing.name(), "https://hook.test/new", existing.secret(), true);
    }

    @Test
    void updateChannel_invalidFields_throw10002() {
        Channel existing = channel(1L, true);
        when(channelRepository.findById(1L)).thenReturn(Optional.of(existing));

        assertThatThrownBy(() -> service.updateChannel(1L, new ChannelUpsertRequest("x", "bad-url", null, null)))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(10002));
        assertThatThrownBy(() -> service.updateChannel(1L, new ChannelUpsertRequest(null, null, "short", null)))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(10002));
        assertThatThrownBy(() -> service.updateChannel(1L, new ChannelUpsertRequest(" ", null, null, null)))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(10002));
        verify(channelRepository, never()).update(anyLong(), any(), any(), any(), anyBoolean());
    }

    @Test
    void updateChannel_privateWebhookHost_throws10002WithoutUpdate() {
        Channel existing = channel(1L, true);
        when(channelRepository.findById(1L)).thenReturn(Optional.of(existing));

        for (String url : List.of("http://127.0.0.1/hook", "http://10.1.2.3/hook", "http://[::1]/hook")) {
            assertThatThrownBy(() -> strictService.updateChannel(1L,
                    new ChannelUpsertRequest(null, url, null, null)))
                    .as("url %s", url)
                    .isInstanceOfSatisfying(BizException.class, ex -> {
                        assertThat(ex.getCode()).isEqualTo(10002);
                        assertThat(ex.getMessage()).isEqualTo("Webhook 地址不允许指向内网或保留地址");
                    });
        }
        verify(channelRepository, never()).update(anyLong(), any(), any(), any(), anyBoolean());
    }

    // ------------------------------------------------------------------ delete

    @Test
    void deleteChannel_notFound_throws40016() {
        when(channelRepository.delete(9L)).thenReturn(0);

        assertThatThrownBy(() -> service.deleteChannel(9L))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(40016));
    }

    @Test
    void deleteChannel_success_deletesById() {
        when(channelRepository.delete(1L)).thenReturn(1);

        service.deleteChannel(1L);

        verify(channelRepository).delete(1L);
    }

    // ------------------------------------------------------------------ test push

    @Test
    void testPush_notFound_throws40016() {
        when(channelRepository.findById(9L)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.testPush(9L))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(40016));
        verifyNoInteractions(channelDispatchService);
    }

    @Test
    void testPush_success_mapsOutcome() {
        Channel existing = channel(1L, true);
        when(channelRepository.findById(1L)).thenReturn(Optional.of(existing));
        when(channelDispatchService.testPush(existing))
                .thenReturn(new ChannelDispatchService.DeliveryOutcome("SUCCESS", 200, null));

        ChannelTestResult result = service.testPush(1L);

        assertThat(result.status()).isEqualTo("SUCCESS");
        assertThat(result.httpStatus()).isEqualTo(200);
        assertThat(result.error()).isNull();
    }

    @Test
    void testPush_failure_mapsOutcome() {
        Channel existing = channel(1L, true);
        when(channelRepository.findById(1L)).thenReturn(Optional.of(existing));
        when(channelDispatchService.testPush(existing))
                .thenReturn(new ChannelDispatchService.DeliveryOutcome("FAILED", 500, "HTTP 500"));

        ChannelTestResult result = service.testPush(1L);

        assertThat(result.status()).isEqualTo("FAILED");
        assertThat(result.httpStatus()).isEqualTo(500);
        assertThat(result.error()).isEqualTo("HTTP 500");
    }

    // ------------------------------------------------------------------ events

    @Test
    void listEvents_notFound_throws40016() {
        when(channelRepository.findById(9L)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.listEvents(9L, 1, 10))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(40016));
    }

    @Test
    void listEvents_noRecords_returnsEmptyPageWithoutQueryingRows() {
        when(channelRepository.findById(1L)).thenReturn(Optional.of(channel(1L, true)));
        when(channelRepository.countDeliveries(1L)).thenReturn(0L);
        when(channelRepository.countCallbacks(1L)).thenReturn(0L);

        PageResult<ChannelEvent> result = service.listEvents(1L, 0, 500);

        assertThat(result.total()).isZero();
        assertThat(result.page()).isEqualTo(1);
        assertThat(result.pageSize()).isEqualTo(100);
        assertThat(result.items()).isEmpty();
        verify(channelRepository, never()).listEventsPage(anyLong(), anyInt(), anyLong());
    }

    @Test
    void listEvents_usesDatabaseMergedPageWithLimitAndOffset() {
        OffsetDateTime base = OffsetDateTime.of(2026, 12, 21, 10, 0, 0, 0, OffsetDateTime.now().getOffset());
        ChannelEvent delivery3 = new ChannelEvent("DELIVERY", 3L, "PUBLISH", 100L, "SUCCESS", 200, null,
                base.plusMinutes(3));
        ChannelEvent delivery1 = new ChannelEvent("DELIVERY", 1L, "PUBLISH", 100L, "SUCCESS", 200, null,
                base.plusMinutes(1));
        ChannelEvent callback4 = new ChannelEvent("CALLBACK", 4L, "VIEW", 100L, null, null, "ref-4",
                base.plusMinutes(4));
        ChannelEvent callback2 = new ChannelEvent("CALLBACK", 2L, "CLICK", 101L, null, null, null,
                base.plusMinutes(2));
        when(channelRepository.findById(1L)).thenReturn(Optional.of(channel(1L, true)));
        when(channelRepository.countDeliveries(1L)).thenReturn(2L);
        when(channelRepository.countCallbacks(1L)).thenReturn(2L);
        when(channelRepository.listEventsPage(1L, 2, 0L)).thenReturn(List.of(callback4, delivery3));
        when(channelRepository.listEventsPage(1L, 2, 2L)).thenReturn(List.of(callback2, delivery1));

        PageResult<ChannelEvent> page1 = service.listEvents(1L, 1, 2);
        PageResult<ChannelEvent> page2 = service.listEvents(1L, 2, 2);

        assertThat(page1.total()).isEqualTo(4);
        assertThat(page1.page()).isEqualTo(1);
        assertThat(page1.pageSize()).isEqualTo(2);
        assertThat(page1.items()).containsExactly(callback4, delivery3);
        assertThat(page2.total()).isEqualTo(4);
        assertThat(page2.page()).isEqualTo(2);
        assertThat(page2.items()).containsExactly(callback2, delivery1);
        verify(channelRepository).listEventsPage(1L, 2, 0L);
        verify(channelRepository).listEventsPage(1L, 2, 2L);
    }

    @Test
    void listEvents_sameTimestamp_idDescWinsFromDatabaseOrdering() {
        OffsetDateTime base = OffsetDateTime.of(2026, 12, 21, 10, 0, 0, 0, OffsetDateTime.now().getOffset());
        ChannelEvent delivery10 = new ChannelEvent("DELIVERY", 10L, "PUBLISH", 100L, "SUCCESS", 200, null, base);
        ChannelEvent callback9 = new ChannelEvent("CALLBACK", 9L, "VIEW", 100L, null, null, null, base);
        when(channelRepository.findById(1L)).thenReturn(Optional.of(channel(1L, true)));
        when(channelRepository.countDeliveries(1L)).thenReturn(1L);
        when(channelRepository.countCallbacks(1L)).thenReturn(1L);
        when(channelRepository.listEventsPage(1L, 10, 0L)).thenReturn(List.of(delivery10, callback9));

        PageResult<ChannelEvent> result = service.listEvents(1L, 1, 10);

        assertThat(result.items()).extracting(ChannelEvent::kind, ChannelEvent::id)
                .containsExactly(org.assertj.core.groups.Tuple.tuple("DELIVERY", 10L),
                        org.assertj.core.groups.Tuple.tuple("CALLBACK", 9L));
    }

    @Test
    void listEvents_deepPageBeyondTotal_returnsEmptyPageWithoutTableScan() {
        when(channelRepository.findById(1L)).thenReturn(Optional.of(channel(1L, true)));
        when(channelRepository.countDeliveries(1L)).thenReturn(3L);
        when(channelRepository.countCallbacks(1L)).thenReturn(2L);

        PageResult<ChannelEvent> beyond = service.listEvents(1L, 50, 10);
        PageResult<ChannelEvent> exactBoundary = service.listEvents(1L, 2, 5);

        assertThat(beyond.total()).isEqualTo(5);
        assertThat(beyond.page()).isEqualTo(50);
        assertThat(beyond.pageSize()).isEqualTo(10);
        assertThat(beyond.items()).isEmpty();
        assertThat(exactBoundary.total()).isEqualTo(5);
        assertThat(exactBoundary.page()).isEqualTo(2);
        assertThat(exactBoundary.items()).isEmpty();
        verify(channelRepository, never()).listEventsPage(anyLong(), anyInt(), anyLong());
    }

    // ------------------------------------------------------------------ callback

    private byte[] signedBody(String body) {
        return body.getBytes(StandardCharsets.UTF_8);
    }

    private String sign(byte[] body) {
        return ChannelDispatchService.signatureHeader(SECRET, body);
    }

    @Test
    void callback_channelNotFound_throws40016BeforeSignatureCheck() {
        when(channelRepository.findById(9L)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.handleCallback(9L, null, new byte[0]))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(40016));
        verify(channelRepository, never()).insertCallback(anyLong(), anyLong(), anyString(), anyInt(), any());
    }

    @Test
    void callback_missingSignature_throws20003() {
        when(channelRepository.findById(1L)).thenReturn(Optional.of(channel(1L, true)));
        byte[] body = signedBody("{\"jobId\":1,\"event\":\"VIEW\"}");

        assertThatThrownBy(() -> service.handleCallback(1L, null, body))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(20003));
        assertThatThrownBy(() -> service.handleCallback(1L, "  ", body))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(20003));
        verify(channelRepository, never()).insertCallback(anyLong(), anyLong(), anyString(), anyInt(), any());
    }

    @Test
    void callback_wrongSignature_throws20003() {
        when(channelRepository.findById(1L)).thenReturn(Optional.of(channel(1L, true)));
        byte[] body = signedBody("{\"jobId\":1,\"event\":\"VIEW\"}");
        String signature = ChannelDispatchService.signatureHeader("wrong-secret", body);

        assertThatThrownBy(() -> service.handleCallback(1L, signature, body))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(20003));
        verify(channelRepository, never()).insertCallback(anyLong(), anyLong(), anyString(), anyInt(), any());
    }

    @Test
    void callback_validSignature_insertsCallbackAndReturnsReceived() {
        when(channelRepository.findById(1L)).thenReturn(Optional.of(channel(1L, true)));
        byte[] body = signedBody("{\"jobId\":123,\"event\":\"VIEW\",\"count\":2,\"externalRef\":\"ref-1\"}");

        CallbackResponse response = service.handleCallback(1L, sign(body), body);

        assertThat(response.received()).isTrue();
        verify(channelRepository).insertCallback(1L, 123L, "VIEW", 2, "ref-1");
    }

    @Test
    void callback_defaultCountIsOne_andClampedBetween1And10000() {
        when(channelRepository.findById(1L)).thenReturn(Optional.of(channel(1L, true)));
        ArgumentCaptor<Integer> countCaptor = ArgumentCaptor.forClass(Integer.class);

        byte[] defaultBody = signedBody(validJson("\"jobId\":5", "\"event\":\"APPLICATION\"", null, null));
        service.handleCallback(1L, sign(defaultBody), defaultBody);

        byte[] zeroBody = signedBody(validJson("\"jobId\":5", "\"event\":\"CLICK\"", "\"count\":0", null));
        service.handleCallback(1L, sign(zeroBody), zeroBody);

        byte[] negativeBody = signedBody(validJson("\"jobId\":5", "\"event\":\"CLICK\"", "\"count\":-3", null));
        service.handleCallback(1L, sign(negativeBody), negativeBody);

        byte[] hugeBody = signedBody(validJson("\"jobId\":5", "\"event\":\"VIEW\"", "\"count\":999999", null));
        service.handleCallback(1L, sign(hugeBody), hugeBody);

        verify(channelRepository, org.mockito.Mockito.times(4))
                .insertCallback(eq(1L), eq(5L), anyString(), countCaptor.capture(), any());
        assertThat(countCaptor.getAllValues()).containsExactly(1, 1, 1, 10000);
    }

    @Test
    void callback_lowercaseEvent_normalizedToUppercase() {
        when(channelRepository.findById(1L)).thenReturn(Optional.of(channel(1L, true)));
        byte[] body = signedBody("{\"jobId\":7,\"event\":\"click\"}");

        service.handleCallback(1L, sign(body), body);

        verify(channelRepository).insertCallback(1L, 7L, "CLICK", 1, null);
    }

    @Test
    void callback_invalidEvent_throws10002() {
        when(channelRepository.findById(1L)).thenReturn(Optional.of(channel(1L, true)));
        byte[] body = signedBody("{\"jobId\":7,\"event\":\"UNKNOWN\"}");

        assertThatThrownBy(() -> service.handleCallback(1L, sign(body), body))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(10002));
        byte[] missingEvent = signedBody("{\"jobId\":7}");
        assertThatThrownBy(() -> service.handleCallback(1L, sign(missingEvent), missingEvent))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(10002));
        verify(channelRepository, never()).insertCallback(anyLong(), anyLong(), anyString(), anyInt(), any());
    }

    @Test
    void callback_missingOrInvalidJobId_throws10002() {
        when(channelRepository.findById(1L)).thenReturn(Optional.of(channel(1L, true)));
        for (String bodyText : List.of("{\"event\":\"VIEW\"}", "{\"jobId\":null,\"event\":\"VIEW\"}",
                "{\"jobId\":\"abc\",\"event\":\"VIEW\"}", "{\"jobId\":0,\"event\":\"VIEW\"}",
                "{\"jobId\":-1,\"event\":\"VIEW\"}")) {
            byte[] body = signedBody(bodyText);
            assertThatThrownBy(() -> service.handleCallback(1L, sign(body), body))
                    .as("body %s", bodyText)
                    .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(10002));
        }
        verify(channelRepository, never()).insertCallback(anyLong(), anyLong(), anyString(), anyInt(), any());
    }

    @Test
    void callback_externalRefOver100Chars_throws10002_andBlankBecomesNull() {
        when(channelRepository.findById(1L)).thenReturn(Optional.of(channel(1L, true)));
        byte[] tooLong = signedBody(validJson("\"jobId\":7", "\"event\":\"VIEW\"", null,
                "\"externalRef\":\"" + "r".repeat(101) + "\""));

        assertThatThrownBy(() -> service.handleCallback(1L, sign(tooLong), tooLong))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(10002));

        byte[] blankRef = signedBody(validJson("\"jobId\":7", "\"event\":\"VIEW\"", null,
                "\"externalRef\":\"   \""));
        service.handleCallback(1L, sign(blankRef), blankRef);
        verify(channelRepository).insertCallback(1L, 7L, "VIEW", 1, null);
    }

    @Test
    void callback_nonNumericCount_throws10002() {
        when(channelRepository.findById(1L)).thenReturn(Optional.of(channel(1L, true)));
        byte[] body = signedBody("{\"jobId\":7,\"event\":\"VIEW\",\"count\":\"many\"}");

        assertThatThrownBy(() -> service.handleCallback(1L, sign(body), body))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(10002));
    }

    @Test
    void callback_malformedJson_throws10002() {
        when(channelRepository.findById(1L)).thenReturn(Optional.of(channel(1L, true)));
        byte[] body = signedBody("not-json");

        assertThatThrownBy(() -> service.handleCallback(1L, sign(body), body))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(10002));
        byte[] arrayBody = signedBody("[1,2]");
        assertThatThrownBy(() -> service.handleCallback(1L, sign(arrayBody), arrayBody))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(10002));
    }

    @Test
    void callback_stringJobIdAccepted() {
        when(channelRepository.findById(1L)).thenReturn(Optional.of(channel(1L, true)));
        byte[] body = signedBody("{\"jobId\":\"88\",\"event\":\"VIEW\"}");

        service.handleCallback(1L, sign(body), body);

        verify(channelRepository).insertCallback(1L, 88L, "VIEW", 1, null);
    }

    @Test
    void callback_treePayloadCheck() throws Exception {
        // 确保合法回传 JSON 可被解析为对象（与 controller 原始字节透传一致）
        JsonNode node = objectMapper.readTree("{\"jobId\":1,\"event\":\"VIEW\"}");
        assertThat(node.path("jobId").asLong()).isEqualTo(1L);
    }
}
