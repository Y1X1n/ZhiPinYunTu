package com.zhipinyuntu.company.service;

import com.zhipinyuntu.common.error.BizException;
import com.zhipinyuntu.common.storage.S3StorageClient;
import com.zhipinyuntu.common.storage.StorageException;
import com.zhipinyuntu.company.dto.FileUploadResponse;
import com.zhipinyuntu.company.dto.LogoUploadResponse;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.mock.web.MockMultipartFile;

import java.nio.charset.StandardCharsets;
import java.util.Base64;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * CompanyFileService 单测：类型/大小校验（60001/60005/60004）、S3 key 规则 company/cert/{uuid}.{ext}、
 * 扩展名 + 魔数双重校验；M8：Logo 上传（company/logo/{uuid}.{ext} 与公开 URL）与公开读取前缀限制。
 */
@ExtendWith(MockitoExtension.class)
class CompanyFileServiceTest {

    /** 1x1 像素合法 PNG。 */
    private static final byte[] PNG_BYTES = Base64.getDecoder().decode(
            "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mP8z8BQDwAEhQGAhKmMIQAAAABJRU5ErkJggg==");
    private static final byte[] PDF_BYTES = "%PDF-1.4\n%test\n%%EOF\n".getBytes(StandardCharsets.UTF_8);
    private static final byte[] JPEG_BYTES = new byte[]{(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xE0, 0x00, 0x10};
    /** 极简 WebP 头：RIFF....WEBP + VP8 块标识。 */
    private static final byte[] WEBP_BYTES = new byte[]{
            'R', 'I', 'F', 'F', 0x10, 0x00, 0x00, 0x00, 'W', 'E', 'B', 'P', 'V', 'P', '8', ' '};

    @Mock
    private S3StorageClient s3StorageClient;

    private CompanyFileService service;

    @BeforeEach
    void setUp() {
        service = new CompanyFileService(s3StorageClient);
    }

    @Test
    void upload_validPng_storesUnderCompanyCertPrefix() {
        MockMultipartFile file = new MockMultipartFile("file", "营业执照.png", "image/png", PNG_BYTES);

        FileUploadResponse response = service.uploadQualFile(file);

        ArgumentCaptor<String> keyCaptor = ArgumentCaptor.forClass(String.class);
        verify(s3StorageClient).put(keyCaptor.capture(), eq(PNG_BYTES), eq("image/png"));
        String key = keyCaptor.getValue();
        assertThat(key).startsWith("company/cert/").endsWith(".png");
        assertThat(key.substring("company/cert/".length(), key.length() - ".png".length()))
                .matches("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}");
        assertThat(response.fileKey()).isEqualTo(key);
        assertThat(response.fileName()).isEqualTo("营业执照.png");
    }

    @Test
    void upload_validPdf_storesWithPdfContentType() {
        MockMultipartFile file = new MockMultipartFile("file", "CERT.PDF", "application/pdf", PDF_BYTES);

        FileUploadResponse response = service.uploadQualFile(file);

        assertThat(response.fileKey()).startsWith("company/cert/").endsWith(".pdf");
        assertThat(response.fileName()).isEqualTo("CERT.PDF");
        verify(s3StorageClient).put(eq(response.fileKey()), eq(PDF_BYTES), eq("application/pdf"));
    }

    @Test
    void upload_validJpeg_storesWithJpegContentType() {
        byte[] jpeg = new byte[]{(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xE0, 0x00, 0x10};
        MockMultipartFile file = new MockMultipartFile("file", "license.jpg", "image/jpeg", jpeg);

        FileUploadResponse response = service.uploadQualFile(file);

        assertThat(response.fileKey()).startsWith("company/cert/").endsWith(".jpg");
        verify(s3StorageClient).put(eq(response.fileKey()), eq(jpeg), eq("image/jpeg"));
    }

    @Test
    void upload_missingFile_throws10001() {
        assertThatThrownBy(() -> service.uploadQualFile(null))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(10001));
    }

    @Test
    void upload_emptyFile_throws10002() {
        MockMultipartFile file = new MockMultipartFile("file", "a.pdf", "application/pdf", new byte[0]);
        assertThatThrownBy(() -> service.uploadQualFile(file))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(10002));
    }

    @Test
    void upload_disallowedExtension_throws60001() {
        MockMultipartFile file = new MockMultipartFile("file", "virus.exe", "application/octet-stream",
                new byte[]{1, 2, 3});

        assertThatThrownBy(() -> service.uploadQualFile(file))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(60001));
    }

    @Test
    void upload_noExtension_throws60001() {
        MockMultipartFile file = new MockMultipartFile("file", "noext", "application/pdf", PDF_BYTES);
        assertThatThrownBy(() -> service.uploadQualFile(file))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(60001));
    }

    @Test
    void upload_fakeExtensionContent_throws60001() {
        MockMultipartFile file = new MockMultipartFile("file", "fake.pdf", "application/pdf",
                "not a real pdf".getBytes(StandardCharsets.UTF_8));

        assertThatThrownBy(() -> service.uploadQualFile(file))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(60001));
    }

    @Test
    void upload_oversizeFile_throws60005() {
        byte[] big = new byte[(int) CompanyFileService.MAX_FILE_SIZE_BYTES + 1];
        big[0] = '%';
        big[1] = 'P';
        big[2] = 'D';
        big[3] = 'F';
        big[4] = '-';
        MockMultipartFile file = new MockMultipartFile("file", "big.pdf", "application/pdf", big);

        assertThatThrownBy(() -> service.uploadQualFile(file))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(60005));
    }

    @Test
    void upload_storageFailure_throws60004() {
        MockMultipartFile file = new MockMultipartFile("file", "a.png", "image/png", PNG_BYTES);
        doThrow(new StorageException("s3 down")).when(s3StorageClient).put(anyString(), any(), anyString());

        assertThatThrownBy(() -> service.uploadQualFile(file))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(60004));
    }

    // ---- M8_CONTRACTS §2：POST /api/company/files/logo ----

    @Test
    void uploadLogo_validPng_storesUnderCompanyLogoPrefixAndReturnsPublicUrl() {
        MockMultipartFile file = new MockMultipartFile("file", "logo.png", "image/png", PNG_BYTES);

        LogoUploadResponse response = service.uploadLogo(file);

        ArgumentCaptor<String> keyCaptor = ArgumentCaptor.forClass(String.class);
        verify(s3StorageClient).put(keyCaptor.capture(), eq(PNG_BYTES), eq("image/png"));
        String key = keyCaptor.getValue();
        assertThat(key).startsWith("company/logo/").endsWith(".png");
        assertThat(key.substring("company/logo/".length(), key.length() - ".png".length()))
                .matches("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}");
        assertThat(response.logoUrl()).isEqualTo("/api/company/files/public/" + key);
        assertThat(response.logoUrl()).startsWith("/api/company/files/public/company/logo/");
    }

    @Test
    void uploadLogo_validJpegAndJpg_storeWithImageJpegContentType() {
        MockMultipartFile jpeg = new MockMultipartFile("file", "LOGO.JPEG", "image/jpeg", JPEG_BYTES);

        LogoUploadResponse response = service.uploadLogo(jpeg);

        assertThat(response.logoUrl()).startsWith("/api/company/files/public/company/logo/").endsWith(".jpeg");
        verify(s3StorageClient).put(eq(response.logoUrl().substring("/api/company/files/public/".length())),
                eq(JPEG_BYTES), eq("image/jpeg"));
    }

    @Test
    void uploadLogo_validWebp_storesWithWebpContentType() {
        MockMultipartFile webp = new MockMultipartFile("file", "logo.webp", "image/webp", WEBP_BYTES);

        LogoUploadResponse response = service.uploadLogo(webp);

        assertThat(response.logoUrl()).startsWith("/api/company/files/public/company/logo/").endsWith(".webp");
        verify(s3StorageClient).put(eq(response.logoUrl().substring("/api/company/files/public/".length())),
                eq(WEBP_BYTES), eq("image/webp"));
    }

    @Test
    void uploadLogo_disallowedTypes_throw60001() {
        MockMultipartFile pdf = new MockMultipartFile("file", "a.pdf", "application/pdf", PDF_BYTES);
        MockMultipartFile gif = new MockMultipartFile("file", "a.gif", "image/gif", new byte[]{'G', 'I', 'F', '8'});
        MockMultipartFile noExt = new MockMultipartFile("file", "logo", "image/png", PNG_BYTES);

        for (MockMultipartFile file : new MockMultipartFile[]{pdf, gif, noExt}) {
            assertThatThrownBy(() -> service.uploadLogo(file))
                    .as("file %s", file.getOriginalFilename())
                    .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(60001));
        }
        verifyNoInteractions(s3StorageClient);
    }

    @Test
    void uploadLogo_fakeExtContent_throws60001() {
        MockMultipartFile file = new MockMultipartFile("file", "fake.png", "image/png",
                "not a real png".getBytes(StandardCharsets.UTF_8));

        assertThatThrownBy(() -> service.uploadLogo(file))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(60001));
        verifyNoInteractions(s3StorageClient);
    }

    @Test
    void uploadLogo_oversizeFile_throws60005() {
        byte[] big = new byte[(int) CompanyFileService.MAX_LOGO_SIZE_BYTES + 1];
        System.arraycopy(PNG_BYTES, 0, big, 0, PNG_BYTES.length);
        MockMultipartFile file = new MockMultipartFile("file", "big.png", "image/png", big);

        assertThatThrownBy(() -> service.uploadLogo(file))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(60005));
        verifyNoInteractions(s3StorageClient);
    }

    @Test
    void uploadLogo_emptyFile_throws10002() {
        MockMultipartFile file = new MockMultipartFile("file", "a.png", "image/png", new byte[0]);

        assertThatThrownBy(() -> service.uploadLogo(file))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(10002));
        verifyNoInteractions(s3StorageClient);
    }

    @Test
    void uploadLogo_missingFile_throws10001() {
        assertThatThrownBy(() -> service.uploadLogo(null))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(10001));
    }

    @Test
    void uploadLogo_storageFailure_throws60004() {
        MockMultipartFile file = new MockMultipartFile("file", "logo.png", "image/png", PNG_BYTES);
        doThrow(new StorageException("s3 down")).when(s3StorageClient).put(anyString(), any(), anyString());

        assertThatThrownBy(() -> service.uploadLogo(file))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(60004));
    }

    // ---- M8_CONTRACTS §2：GET /api/company/files/public/{*key} ----

    @Test
    void getPublicFile_validLogoKeys_returnBytesAndContentTypeByExtension() {
        when(s3StorageClient.get("company/logo/a.png")).thenReturn(PNG_BYTES);
        when(s3StorageClient.get("company/logo/b.jpg")).thenReturn(JPEG_BYTES);
        when(s3StorageClient.get("company/logo/c.jpeg")).thenReturn(JPEG_BYTES);
        when(s3StorageClient.get("company/logo/d.webp")).thenReturn(WEBP_BYTES);

        CompanyFileService.PublicFile png = service.getPublicFile("/company/logo/a.png");
        CompanyFileService.PublicFile jpg = service.getPublicFile("/company/logo/b.jpg");
        CompanyFileService.PublicFile jpeg = service.getPublicFile("company/logo/c.jpeg");
        CompanyFileService.PublicFile webp = service.getPublicFile("/company/logo/d.webp");

        assertThat(png.data()).isEqualTo(PNG_BYTES);
        assertThat(png.contentType()).isEqualTo("image/png");
        assertThat(jpg.contentType()).isEqualTo("image/jpeg");
        assertThat(jpeg.contentType()).isEqualTo("image/jpeg");
        assertThat(webp.data()).isEqualTo(WEBP_BYTES);
        assertThat(webp.contentType()).isEqualTo("image/webp");
    }

    @Test
    void getPublicFile_prefixNotAllowed_throws10002FileNotFound() {
        String[] disallowed = {
                "/company/cert/a.pdf",
                "company/cert/a.pdf",
                "/user/avatar/1/a.png",
                "/company/logo/../cert/a.pdf",
                "/company/logo/",
                "/company/logo/a.txt",
                "/company/logo/noext",
                "company/logo\\a.png",
                ""
        };
        for (String key : disallowed) {
            assertThatThrownBy(() -> service.getPublicFile(key))
                    .as("key %s", key)
                    .isInstanceOfSatisfying(BizException.class, ex -> {
                        assertThat(ex.getCode()).isEqualTo(10002);
                        assertThat(ex.getMessage()).isEqualTo("文件不存在");
                    });
        }
        verifyNoInteractions(s3StorageClient);
    }

    @Test
    void getPublicFile_missingObject_throws10002FileNotFound() {
        when(s3StorageClient.get("company/logo/missing.png"))
                .thenThrow(new StorageException("对象不存在"));

        assertThatThrownBy(() -> service.getPublicFile("/company/logo/missing.png"))
                .isInstanceOfSatisfying(BizException.class, ex -> {
                    assertThat(ex.getCode()).isEqualTo(10002);
                    assertThat(ex.getMessage()).isEqualTo("文件不存在");
                });
    }
}
