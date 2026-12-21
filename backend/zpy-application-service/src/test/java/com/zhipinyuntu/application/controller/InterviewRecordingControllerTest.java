package com.zhipinyuntu.application.controller;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.zhipinyuntu.application.dto.RecordingListResponse;
import com.zhipinyuntu.application.error.ApplicationErrorCode;
import com.zhipinyuntu.application.service.InterviewRecordingService;
import com.zhipinyuntu.application.service.InterviewRecordingService.RecordingFile;
import com.zhipinyuntu.common.auth.AuthUser;
import com.zhipinyuntu.common.auth.UserContext;
import com.zhipinyuntu.common.error.BizException;
import com.zhipinyuntu.common.error.CommonErrorCode;
import com.zhipinyuntu.common.result.Result;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;

import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * InterviewRecordingController 单测（M8_CONTRACTS §7）：HR 角色守卫（SEEKER / ADMIN 20003，不触达 service）、
 * 列表 Result 透传与 JSON 字段契约（inviteId / items / index / questionIndex / question / recordings /
 * key / fileName / contentType）、录音二进制 ResponseEntity（Content-Type / inline Content-Disposition / body）、
 * 业务异常（10002 / 40051）透传、空 key 透传由 service 校验。
 */
@ExtendWith(MockitoExtension.class)
class InterviewRecordingControllerTest {

    private static final long HR_UID = 7L;
    private static final long SEEKER_UID = 11L;
    private static final long ADMIN_UID = 1L;
    private static final long INVITE_ID = 500L;
    private static final String AUTH = "Bearer hr-token";

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Mock
    private InterviewRecordingService recordingService;

    private InterviewRecordingController controller;

    @BeforeEach
    void setUp() {
        controller = new InterviewRecordingController(recordingService);
    }

    @AfterEach
    void tearDown() {
        UserContext.clear();
    }

    @Test
    void recordings_asHr_returnsResultAndJsonShapeMatchesContract() throws Exception {
        UserContext.set(new AuthUser(HR_UID, "HR"));
        RecordingListResponse response = new RecordingListResponse(INVITE_ID, List.of(
                new RecordingListResponse.Item(0, 0, "请介绍 JVM 内存模型", List.of(
                        new RecordingListResponse.Recording("interview/audio/500/a.wav", "a.wav", "audio/wav")))));
        when(recordingService.listRecordings(INVITE_ID, AUTH)).thenReturn(response);

        Result<RecordingListResponse> result = controller.recordings(INVITE_ID, AUTH);

        assertThat(result.code()).isZero();
        assertThat(result.data()).isSameAs(response);
        JsonNode json = objectMapper.readTree(objectMapper.writeValueAsString(result.data()));
        assertThat(json.get("inviteId").asLong()).isEqualTo(INVITE_ID);
        JsonNode item = json.get("items").get(0);
        assertThat(item.get("index").asInt()).isZero();
        assertThat(item.get("questionIndex").asInt()).isZero();
        assertThat(item.get("question").asText()).isEqualTo("请介绍 JVM 内存模型");
        JsonNode recording = item.get("recordings").get(0);
        assertThat(recording.get("key").asText()).isEqualTo("interview/audio/500/a.wav");
        assertThat(recording.get("fileName").asText()).isEqualTo("a.wav");
        assertThat(recording.get("contentType").asText()).isEqualTo("audio/wav");
        verify(recordingService).listRecordings(INVITE_ID, AUTH);
    }

    @Test
    void recordings_asSeeker_throws20003WithoutCallingService() {
        UserContext.set(new AuthUser(SEEKER_UID, "SEEKER"));

        assertThatThrownBy(() -> controller.recordings(INVITE_ID, AUTH))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(20003));
        verifyNoInteractions(recordingService);
    }

    @Test
    void recordings_asAdmin_throws20003WithoutCallingService() {
        UserContext.set(new AuthUser(ADMIN_UID, "ADMIN"));

        assertThatThrownBy(() -> controller.recordings(INVITE_ID, AUTH))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(20003));
        verifyNoInteractions(recordingService);
    }

    @Test
    void recordings_missingInvite40040_propagates() {
        UserContext.set(new AuthUser(HR_UID, "HR"));
        when(recordingService.listRecordings(INVITE_ID, AUTH))
                .thenThrow(new BizException(ApplicationErrorCode.INVITE_NOT_FOUND));

        assertThatThrownBy(() -> controller.recordings(INVITE_ID, AUTH))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(40040));
    }

    @Test
    void recording_asHr_returnsBinaryWithContentTypeAndInlineDisposition() {
        UserContext.set(new AuthUser(HR_UID, "HR"));
        String key = "interview/audio/500/b7f1.wav";
        byte[] audio = "RIFF-fake-wav-bytes".getBytes(StandardCharsets.UTF_8);
        when(recordingService.downloadRecording(INVITE_ID, key, AUTH))
                .thenReturn(new RecordingFile(key, "b7f1.wav", "audio/wav", audio));

        ResponseEntity<byte[]> response = controller.recording(INVITE_ID, key, AUTH);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getHeaders().getContentType()).isEqualTo(MediaType.parseMediaType("audio/wav"));
        assertThat(response.getHeaders().getFirst(HttpHeaders.CONTENT_DISPOSITION))
                .isEqualTo("inline; filename=\"b7f1.wav\"");
        assertThat(response.getBody()).isEqualTo(audio);
        verify(recordingService).downloadRecording(INVITE_ID, key, AUTH);
    }

    @Test
    void recording_octetStreamContentTypeAndSanitizedFileName() {
        UserContext.set(new AuthUser(HR_UID, "HR"));
        String key = "interview/audio/500/weird.bin";
        byte[] data = new byte[]{9, 8, 7};
        when(recordingService.downloadRecording(INVITE_ID, key, AUTH))
                .thenReturn(new RecordingFile(key, "we\"ird\r\n.bin", "application/octet-stream", data));

        ResponseEntity<byte[]> response = controller.recording(INVITE_ID, key, AUTH);

        assertThat(response.getHeaders().getContentType())
                .isEqualTo(MediaType.parseMediaType("application/octet-stream"));
        String disposition = response.getHeaders().getFirst(HttpHeaders.CONTENT_DISPOSITION);
        assertThat(disposition).startsWith("inline; filename=\"");
        assertThat(disposition).doesNotContain("\r").doesNotContain("\n");
        assertThat(response.getBody()).isEqualTo(data);
    }

    @Test
    void recording_asSeeker_throws20003WithoutCallingService() {
        UserContext.set(new AuthUser(SEEKER_UID, "SEEKER"));

        assertThatThrownBy(() -> controller.recording(INVITE_ID, "interview/audio/500/a.wav", AUTH))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(20003));
        verifyNoInteractions(recordingService);
    }

    @Test
    void recording_emptyKey_isPassedThroughToServiceValidation() {
        UserContext.set(new AuthUser(HR_UID, "HR"));
        when(recordingService.downloadRecording(INVITE_ID, null, AUTH))
                .thenThrow(new BizException(CommonErrorCode.PARAM_INVALID, "录音标识不合法"));

        assertThatThrownBy(() -> controller.recording(INVITE_ID, null, AUTH))
                .isInstanceOfSatisfying(BizException.class, ex -> {
                    assertThat(ex.getCode()).isEqualTo(10002);
                    assertThat(ex.getMessage()).isEqualTo("录音标识不合法");
                });
        verify(recordingService).downloadRecording(INVITE_ID, null, AUTH);
    }

    @Test
    void recording_s3Missing40051_propagates() {
        UserContext.set(new AuthUser(HR_UID, "HR"));
        String key = "interview/audio/500/missing.wav";
        when(recordingService.downloadRecording(INVITE_ID, key, AUTH))
                .thenThrow(new BizException(ApplicationErrorCode.RECORDING_NOT_FOUND));

        assertThatThrownBy(() -> controller.recording(INVITE_ID, key, AUTH))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(40051));
    }
}
