package com.zhipinyuntu.resume.service;

import com.zhipinyuntu.common.error.BizException;
import com.zhipinyuntu.common.storage.S3StorageClient;
import com.zhipinyuntu.common.storage.StorageException;
import com.zhipinyuntu.resume.client.AiClient;
import com.zhipinyuntu.resume.dto.AttachmentParseResponse;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.mock.web.MockMultipartFile;

import java.nio.charset.StandardCharsets;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * ResumeAttachmentService 单测：类型 / 大小校验（60001/60005/10002/10001）、
 * S3 key 规则 resume/attachments/{uuid}.{ext}、转发 AI 解析与失败 41004/60004。
 */
@ExtendWith(MockitoExtension.class)
class ResumeAttachmentServiceTest {

    private static final byte[] PDF_BYTES = "%PDF-1.4\n%test\n%%EOF\n".getBytes(StandardCharsets.UTF_8);
    private static final byte[] DOCX_BYTES = new byte[]{'P', 'K', 0x03, 0x04, 0x14, 0x00, 0x06, 0x00};
    private static final byte[] DOC_BYTES = new byte[]{
            (byte) 0xD0, (byte) 0xCF, 0x11, (byte) 0xE0, (byte) 0xA1, (byte) 0xB1, 0x1A, (byte) 0xE1, 0x00};

    @Mock
    private S3StorageClient s3StorageClient;

    @Mock
    private AiClient aiClient;

    private ResumeAttachmentService service;

    @BeforeEach
    void setUp() {
        service = new ResumeAttachmentService(s3StorageClient, aiClient);
    }

    @Test
    void upload_validPdf_storesAndForwardsToAi() {
        MockMultipartFile file = new MockMultipartFile("file", "我的简历.pdf", "application/pdf", PDF_BYTES);
        Map<String, Object> parsed = Map.of("basic", Map.of("name", "张三"), "skills", java.util.List.of("Java"));
        when(aiClient.parseResume(eq(PDF_BYTES), eq("resume.pdf"), any())).thenReturn(parsed);

        AttachmentParseResponse resp = service.uploadAndParse(file);

        ArgumentCaptor<String> keyCaptor = ArgumentCaptor.forClass(String.class);
        verify(s3StorageClient).put(keyCaptor.capture(), eq(PDF_BYTES), eq("application/pdf"));
        String key = keyCaptor.getValue();
        assertThat(key).startsWith("resume/attachments/").endsWith(".pdf");
        assertThat(key.substring("resume/attachments/".length(), key.length() - ".pdf".length()))
                .matches("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}");
        assertThat(resp.fileKey()).isEqualTo(key);
        assertThat(resp.fileName()).isEqualTo("我的简历.pdf");
        assertThat(resp.parsed()).containsKey("basic");
    }

    @Test
    void upload_validDocx_ok() {
        MockMultipartFile file = new MockMultipartFile("file", "resume.DOCX", null, DOCX_BYTES);
        when(aiClient.parseResume(eq(DOCX_BYTES), eq("resume.docx"), any())).thenReturn(Map.of("skills", java.util.List.of()));

        AttachmentParseResponse resp = service.uploadAndParse(file);

        verify(s3StorageClient).put(eq(resp.fileKey()), eq(DOCX_BYTES),
                eq("application/vnd.openxmlformats-officedocument.wordprocessingml.document"));
        assertThat(resp.fileKey()).endsWith(".docx");
        assertThat(resp.fileName()).isEqualTo("resume.DOCX");
    }

    @Test
    void upload_validDoc_ok() {
        MockMultipartFile file = new MockMultipartFile("file", "old.doc", null, DOC_BYTES);
        when(aiClient.parseResume(eq(DOC_BYTES), eq("resume.doc"), any())).thenReturn(Map.of());

        AttachmentParseResponse resp = service.uploadAndParse(file);

        verify(s3StorageClient).put(eq(resp.fileKey()), eq(DOC_BYTES), eq("application/msword"));
        assertThat(resp.fileKey()).endsWith(".doc");
    }

    @Test
    void upload_missingFile_throws10001() {
        assertThatThrownBy(() -> service.uploadAndParse(null))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(10001));
    }

    @Test
    void upload_tooLarge_throws60005() {
        byte[] huge = new byte[10 * 1024 * 1024 + 1];
        huge[0] = '%';
        huge[1] = 'P';
        huge[2] = 'D';
        huge[3] = 'F';
        huge[4] = '-';
        MockMultipartFile file = new MockMultipartFile("file", "big.pdf", "application/pdf", huge);

        assertThatThrownBy(() -> service.uploadAndParse(file))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(60005));
        verify(s3StorageClient, never()).put(anyString(), any(), anyString());
    }

    @Test
    void upload_disallowedExtension_throws60001() {
        MockMultipartFile file = new MockMultipartFile("file", "virus.exe", null, new byte[]{1, 2, 3});
        assertThatThrownBy(() -> service.uploadAndParse(file))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(60001));
    }

    @Test
    void upload_noExtension_throws60001() {
        MockMultipartFile file = new MockMultipartFile("file", "noext", null, PDF_BYTES);
        assertThatThrownBy(() -> service.uploadAndParse(file))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(60001));
    }

    @Test
    void upload_fakePdfContent_throws60001() {
        MockMultipartFile file = new MockMultipartFile("file", "fake.pdf", "application/pdf",
                "not a pdf".getBytes(StandardCharsets.UTF_8));
        assertThatThrownBy(() -> service.uploadAndParse(file))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(60001));
    }

    @Test
    void upload_emptyPdf_throws10002() {
        MockMultipartFile file = new MockMultipartFile("file", "empty.pdf", "application/pdf", new byte[0]);
        assertThatThrownBy(() -> service.uploadAndParse(file))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(10002));
    }

    @Test
    void upload_s3Failure_throws60004() {
        MockMultipartFile file = new MockMultipartFile("file", "a.pdf", "application/pdf", PDF_BYTES);
        doThrow(new StorageException("boom")).when(s3StorageClient).put(anyString(), any(), anyString());

        assertThatThrownBy(() -> service.uploadAndParse(file))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(60004));
        verify(aiClient, never()).parseResume(any(), anyString(), any());
    }

    @Test
    void upload_aiFailure_throws41004_afterStoringInS3() {
        MockMultipartFile file = new MockMultipartFile("file", "a.docx", null, DOCX_BYTES);
        when(aiClient.parseResume(any(), anyString(), any()))
                .thenThrow(new BizException(com.zhipinyuntu.common.error.CommonErrorCode.SERVICE_UNAVAILABLE));

        assertThatThrownBy(() -> service.uploadAndParse(file))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(41004));
        verify(s3StorageClient).put(anyString(), eq(DOCX_BYTES), anyString());
    }
}
