package com.zhipinyuntu.application.service;

import com.zhipinyuntu.application.domain.InterviewInvite;
import com.zhipinyuntu.application.domain.InterviewSession;
import com.zhipinyuntu.application.domain.InterviewSessionItem;
import com.zhipinyuntu.application.dto.RecordingListResponse;
import com.zhipinyuntu.application.error.ApplicationErrorCode;
import com.zhipinyuntu.application.repository.InterviewSessionRepository;
import com.zhipinyuntu.application.service.InterviewRecordingService.RecordingFile;
import com.zhipinyuntu.common.error.BizException;
import com.zhipinyuntu.common.error.CommonErrorCode;
import com.zhipinyuntu.common.storage.S3StorageClient;
import com.zhipinyuntu.common.storage.StorageException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.nio.charset.StandardCharsets;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * InterviewRecordingService 单测（M8_CONTRACTS §7 录音回放）：列表组装（audioKeys 多条 / 仅非空题目 / 无录音 /
 * 无会话）、Content-Type 扩展名映射、鉴权分支（跨企业 20003、无企业 20003、不存在 40040）、key 前缀与空 key 校验
 * 10002、S3 缺失 / 异常 40051、成功返回字节。
 */
@ExtendWith(MockitoExtension.class)
class InterviewRecordingServiceTest {

    private static final long HR_UID = 7L;
    private static final long SEEKER_UID = 11L;
    private static final long COMPANY_ID = 5L;
    private static final long JOB_ID = 100L;
    private static final long APP_ID = 1001L;
    private static final long INVITE_ID = 500L;
    private static final String HR_AUTH = "Bearer hr-token";

    @Mock
    private InterviewInviteService inviteService;
    @Mock
    private InterviewSessionRepository sessionRepository;
    @Mock
    private S3StorageClient s3StorageClient;

    private InterviewRecordingService service;

    @BeforeEach
    void setUp() {
        service = new InterviewRecordingService(inviteService, sessionRepository, s3StorageClient);
    }

    private InterviewInvite invite() {
        OffsetDateTime now = OffsetDateTime.now();
        return new InterviewInvite(INVITE_ID, APP_ID, JOB_ID, COMPANY_ID, SEEKER_UID, HR_UID, "COMPLETED",
                "请按时参加", "Java基础", now.plusDays(1), now.plusDays(3), null, true, true, now, now);
    }

    private InterviewSessionItem item(int index, String question, String... audioKeys) {
        return new InterviewSessionItem(index, question, "专业能力", "答".repeat(index + 1), null, null,
                audioKeys == null ? null : new ArrayList<>(Arrays.asList(audioKeys)));
    }

    private InterviewSession session(InterviewSessionItem... items) {
        InterviewSession session = new InterviewSession();
        session.setId(String.valueOf(INVITE_ID));
        session.setInviteId(INVITE_ID);
        session.setApplicationId(APP_ID);
        session.setStatus("COMPLETED");
        session.setItems(new ArrayList<>(Arrays.asList(items)));
        session.setCurrentIndex(items.length);
        session.setStartedAt(OffsetDateTime.now().toString());
        session.setItemScores(new ArrayList<>());
        return session;
    }

    private static void assertBizCode(Runnable call, int expectedCode) {
        assertThatThrownBy(call::run).isInstanceOfSatisfying(BizException.class,
                ex -> assertThat(ex.getCode()).isEqualTo(expectedCode));
    }

    private void authorizeHr() {
        when(inviteService.requireHrCompanyInvite(INVITE_ID, HR_AUTH)).thenReturn(invite());
    }

    // ------------------------------------------------------------------
    // listRecordings
    // ------------------------------------------------------------------

    @Test
    void listRecordings_multipleAudioKeys_assemblesItemsAndMapsContentTypes() {
        authorizeHr();
        InterviewSession session = session(
                item(0, "请介绍 JVM 内存模型",
                        "interview/audio/500/aaa.wav", "interview/audio/500/bbb.webm"),
                item(1, "无录音题目"),
                item(2, "null 录音题目", (String[]) null),
                item(3, "多格式题目",
                        "interview/audio/500/ccc.mp3",
                        "interview/audio/500/ddd.ogg",
                        "interview/audio/500/eee.m4a",
                        "interview/audio/500/fff.bin"));
        when(sessionRepository.findByInviteId(INVITE_ID)).thenReturn(Optional.of(session));

        RecordingListResponse response = service.listRecordings(INVITE_ID, HR_AUTH);

        assertThat(response.inviteId()).isEqualTo(INVITE_ID);
        assertThat(response.items()).hasSize(2);

        RecordingListResponse.Item first = response.items().get(0);
        assertThat(first.index()).isZero();
        assertThat(first.questionIndex()).isZero();
        assertThat(first.question()).isEqualTo("请介绍 JVM 内存模型");
        assertThat(first.recordings()).containsExactly(
                new RecordingListResponse.Recording("interview/audio/500/aaa.wav", "aaa.wav", "audio/wav"),
                new RecordingListResponse.Recording("interview/audio/500/bbb.webm", "bbb.webm", "audio/webm"));

        RecordingListResponse.Item second = response.items().get(1);
        assertThat(second.index()).isEqualTo(3);
        assertThat(second.questionIndex()).isEqualTo(3);
        assertThat(second.question()).isEqualTo("多格式题目");
        assertThat(second.recordings()).containsExactly(
                new RecordingListResponse.Recording("interview/audio/500/ccc.mp3", "ccc.mp3", "audio/mpeg"),
                new RecordingListResponse.Recording("interview/audio/500/ddd.ogg", "ddd.ogg", "audio/ogg"),
                new RecordingListResponse.Recording("interview/audio/500/eee.m4a", "eee.m4a", "audio/mp4"),
                new RecordingListResponse.Recording("interview/audio/500/fff.bin", "fff.bin",
                        "application/octet-stream"));

        verify(inviteService).requireHrCompanyInvite(INVITE_ID, HR_AUTH);
        verifyNoInteractions(s3StorageClient);
    }

    @Test
    void listRecordings_noSession_returnsEmptyItems() {
        authorizeHr();
        when(sessionRepository.findByInviteId(INVITE_ID)).thenReturn(Optional.empty());

        RecordingListResponse response = service.listRecordings(INVITE_ID, HR_AUTH);

        assertThat(response.inviteId()).isEqualTo(INVITE_ID);
        assertThat(response.items()).isEmpty();
    }

    @Test
    void listRecordings_sessionWithoutAnyAudioKeys_returnsEmptyItems() {
        authorizeHr();
        when(sessionRepository.findByInviteId(INVITE_ID)).thenReturn(Optional.of(session(
                item(0, "无录音题目"),
                item(1, "空列表题目", new String[0]))));
        // item(1, "空列表题目", new String[0]) 等价于 audioKeys 为空列表

        RecordingListResponse response = service.listRecordings(INVITE_ID, HR_AUTH);

        assertThat(response.inviteId()).isEqualTo(INVITE_ID);
        assertThat(response.items()).isEmpty();
    }

    @Test
    void listRecordings_missingInvite_throws40040() {
        when(inviteService.requireHrCompanyInvite(INVITE_ID, HR_AUTH))
                .thenThrow(new BizException(ApplicationErrorCode.INVITE_NOT_FOUND));

        assertBizCode(() -> service.listRecordings(INVITE_ID, HR_AUTH), 40040);
        verifyNoInteractions(sessionRepository, s3StorageClient);
    }

    @Test
    void listRecordings_otherCompany_throws20003() {
        when(inviteService.requireHrCompanyInvite(INVITE_ID, HR_AUTH))
                .thenThrow(new BizException(CommonErrorCode.FORBIDDEN));

        assertBizCode(() -> service.listRecordings(INVITE_ID, HR_AUTH), 20003);
        verifyNoInteractions(sessionRepository, s3StorageClient);
    }

    @Test
    void listRecordings_seekerCaller_throws20003BeforeReadingSession() {
        when(inviteService.requireHrCompanyInvite(INVITE_ID, "Bearer seeker-token"))
                .thenThrow(new BizException(CommonErrorCode.FORBIDDEN));

        assertBizCode(() -> service.listRecordings(INVITE_ID, "Bearer seeker-token"), 20003);
        verifyNoInteractions(sessionRepository, s3StorageClient);
    }

    // ------------------------------------------------------------------
    // downloadRecording
    // ------------------------------------------------------------------

    @Test
    void downloadRecording_success_returnsBytesFileNameAndContentType() {
        authorizeHr();
        String key = "interview/audio/500/0f7c9a2e-1.wav";
        byte[] audio = "RIFF-fake-wav".getBytes(StandardCharsets.UTF_8);
        when(s3StorageClient.get(key)).thenReturn(audio);

        RecordingFile file = service.downloadRecording(INVITE_ID, key, HR_AUTH);

        assertThat(file.key()).isEqualTo(key);
        assertThat(file.fileName()).isEqualTo("0f7c9a2e-1.wav");
        assertThat(file.contentType()).isEqualTo("audio/wav");
        assertThat(file.data()).isEqualTo(audio);
        verify(s3StorageClient).get(key);
    }

    @Test
    void downloadRecording_unknownExtension_usesOctetStream() {
        authorizeHr();
        String key = "interview/audio/500/record.dat";
        when(s3StorageClient.get(key)).thenReturn(new byte[]{1, 2, 3});

        RecordingFile file = service.downloadRecording(INVITE_ID, key, HR_AUTH);

        assertThat(file.fileName()).isEqualTo("record.dat");
        assertThat(file.contentType()).isEqualTo("application/octet-stream");
        assertThat(file.data()).containsExactly(1, 2, 3);
    }

    @Test
    void downloadRecording_invalidKey_throws10002() {
        List<String> invalidKeys = Arrays.asList(
                null,
                "",
                "   ",
                "interview/audio/500/",
                "interview/audio/501/a.wav",
                "interview/audio/5001/a.wav",
                "interview/audio/50/a.wav",
                "interview/audio/500/../501/a.wav",
                "interview/audio/500/sub/../a.wav",
                "interview/video/500/a.wav",
                "other/audio/500/a.wav",
                "interview/audio/500\\a.wav");
        for (String key : invalidKeys) {
            authorizeHr();
            assertThatThrownBy(() -> service.downloadRecording(INVITE_ID, key, HR_AUTH))
                    .as("key=%s", key)
                    .isInstanceOfSatisfying(BizException.class, ex -> {
                        assertThat(ex.getCode()).isEqualTo(10002);
                        assertThat(ex.getMessage()).isEqualTo("录音标识不合法");
                    });
        }
        verifyNoInteractions(s3StorageClient);
    }

    @Test
    void downloadRecording_s3Missing_throws40051() {
        authorizeHr();
        String key = "interview/audio/500/missing.wav";
        when(s3StorageClient.get(key)).thenThrow(new StorageException("读取对象失败: key=" + key));

        assertBizCode(() -> service.downloadRecording(INVITE_ID, key, HR_AUTH), 40051);
    }

    @Test
    void downloadRecording_s3UnexpectedErrorOrNullBytes_throws40051() {
        authorizeHr();
        String key = "interview/audio/500/broken.m4a";
        when(s3StorageClient.get(key)).thenThrow(new IllegalStateException("minio down"));
        assertBizCode(() -> service.downloadRecording(INVITE_ID, key, HR_AUTH), 40051);

        String emptyKey = "interview/audio/500/empty.webm";
        when(s3StorageClient.get(emptyKey)).thenReturn(new byte[0]);
        assertBizCode(() -> service.downloadRecording(INVITE_ID, emptyKey, HR_AUTH), 40051);

        String nullKey = "interview/audio/500/null.ogg";
        when(s3StorageClient.get(nullKey)).thenReturn(null);
        assertBizCode(() -> service.downloadRecording(INVITE_ID, nullKey, HR_AUTH), 40051);
    }

    @Test
    void downloadRecording_missingInvite_throws40040() {
        when(inviteService.requireHrCompanyInvite(INVITE_ID, HR_AUTH))
                .thenThrow(new BizException(ApplicationErrorCode.INVITE_NOT_FOUND));

        assertBizCode(() -> service.downloadRecording(INVITE_ID, "interview/audio/500/a.wav", HR_AUTH), 40040);
        verifyNoInteractions(s3StorageClient);
    }

    @Test
    void downloadRecording_otherCompany_throws20003EvenForValidKey() {
        when(inviteService.requireHrCompanyInvite(INVITE_ID, HR_AUTH))
                .thenThrow(new BizException(CommonErrorCode.FORBIDDEN));

        assertBizCode(() -> service.downloadRecording(INVITE_ID, "interview/audio/500/a.wav", HR_AUTH), 20003);
        verifyNoInteractions(s3StorageClient);
    }

    // ------------------------------------------------------------------
    // 纯函数辅助
    // ------------------------------------------------------------------

    @Test
    void contentTypeOf_mapsAllSupportedExtensionsAndDefaults() {
        assertThat(InterviewRecordingService.contentTypeOf("interview/audio/500/a.WAV")).isEqualTo("audio/wav");
        assertThat(InterviewRecordingService.contentTypeOf("interview/audio/500/a.webm")).isEqualTo("audio/webm");
        assertThat(InterviewRecordingService.contentTypeOf("interview/audio/500/a.mp3")).isEqualTo("audio/mpeg");
        assertThat(InterviewRecordingService.contentTypeOf("interview/audio/500/a.ogg")).isEqualTo("audio/ogg");
        assertThat(InterviewRecordingService.contentTypeOf("interview/audio/500/a.m4a")).isEqualTo("audio/mp4");
        assertThat(InterviewRecordingService.contentTypeOf("interview/audio/500/noext"))
                .isEqualTo("application/octet-stream");
    }
}
