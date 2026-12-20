package com.zhipinyuntu.common.storage;

import io.minio.BucketExistsArgs;
import io.minio.GetObjectArgs;
import io.minio.GetObjectResponse;
import io.minio.GetPresignedObjectUrlArgs;
import io.minio.MakeBucketArgs;
import io.minio.MinioClient;
import io.minio.PutObjectArgs;
import io.minio.RemoveObjectArgs;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * S3StorageClient 单测（Mock MinioClient）：bucket 自动创建、put/get/presignedGetUrl/delete、异常包装。
 */
class S3StorageClientTest {

    private MinioClient minioClient;
    private S3StorageClient storageClient;

    @BeforeEach
    void setUp() {
        minioClient = mock(MinioClient.class);
        storageClient = new S3StorageClient(minioClient, "zpy");
    }

    @Test
    void constructor_createsBucketWhenMissing() throws Exception {
        when(minioClient.bucketExists(any(BucketExistsArgs.class))).thenReturn(false);

        S3StorageClient client = new S3StorageClient(minioClient, "zpy", true);

        assertThat(client.bucket()).isEqualTo("zpy");
        verify(minioClient).makeBucket(any(MakeBucketArgs.class));
    }

    @Test
    void constructor_skipsCreateWhenBucketExists() throws Exception {
        when(minioClient.bucketExists(any(BucketExistsArgs.class))).thenReturn(true);

        new S3StorageClient(minioClient, "zpy", true);

        verify(minioClient, never()).makeBucket(any(MakeBucketArgs.class));
    }

    @Test
    void constructor_wrapsInitFailureAsStorageException() throws Exception {
        when(minioClient.bucketExists(any(BucketExistsArgs.class))).thenThrow(new RuntimeException("connect refused"));

        assertThatThrownBy(() -> new S3StorageClient(minioClient, "zpy", true))
                .isInstanceOf(StorageException.class)
                .hasMessageContaining("zpy");
    }

    @Test
    void put_uploadsObjectWithContentType() throws Exception {
        when(minioClient.putObject(any(PutObjectArgs.class))).thenReturn(null);
        byte[] data = "hello".getBytes(StandardCharsets.UTF_8);

        storageClient.put("company/cert/a.pdf", data, "application/pdf");

        ArgumentCaptor<PutObjectArgs> captor = ArgumentCaptor.forClass(PutObjectArgs.class);
        verify(minioClient).putObject(captor.capture());
        assertThat(captor.getValue().bucket()).isEqualTo("zpy");
        assertThat(captor.getValue().object()).isEqualTo("company/cert/a.pdf");
        assertThat(captor.getValue().contentType()).isEqualTo("application/pdf");
        assertThat(captor.getValue().objectSize()).isEqualTo(5L);
    }

    @Test
    void put_wrapsFailureAsStorageException() throws Exception {
        when(minioClient.putObject(any(PutObjectArgs.class))).thenThrow(new RuntimeException("boom"));
        byte[] data = "hello".getBytes(StandardCharsets.UTF_8);

        assertThatThrownBy(() -> storageClient.put("k", data, "text/plain"))
                .isInstanceOf(StorageException.class)
                .hasMessageContaining("k");
    }

    @Test
    void get_readsAllBytes() throws Exception {
        GetObjectResponse response = mock(GetObjectResponse.class);
        when(response.readAllBytes()).thenReturn("content".getBytes(StandardCharsets.UTF_8));
        when(minioClient.getObject(any(GetObjectArgs.class))).thenReturn(response);

        byte[] bytes = storageClient.get("company/cert/a.pdf");

        assertThat(new String(bytes, StandardCharsets.UTF_8)).isEqualTo("content");
        verify(response).close();
    }

    @Test
    void get_wrapsFailureAsStorageException() throws Exception {
        when(minioClient.getObject(any(GetObjectArgs.class))).thenThrow(new RuntimeException("no such key"));

        assertThatThrownBy(() -> storageClient.get("missing"))
                .isInstanceOf(StorageException.class);
    }

    @Test
    void presignedGetUrl_returnsUrlFromSdk() throws Exception {
        when(minioClient.getPresignedObjectUrl(any(GetPresignedObjectUrlArgs.class)))
                .thenReturn("http://127.0.0.1:9000/zpy/company/cert/a.pdf?X-Amz-Signature=abc");

        String url = storageClient.presignedGetUrl("company/cert/a.pdf");

        assertThat(url).contains("X-Amz-Signature");
    }

    @Test
    void presignedGetUrl_wrapsFailureAsStorageException() throws Exception {
        when(minioClient.getPresignedObjectUrl(any(GetPresignedObjectUrlArgs.class)))
                .thenThrow(new RuntimeException("failed"));

        assertThatThrownBy(() -> storageClient.presignedGetUrl("k", 600))
                .isInstanceOf(StorageException.class);
    }

    @Test
    void delete_removesObject() throws Exception {
        storageClient.delete("company/cert/a.pdf");
        verify(minioClient).removeObject(any(RemoveObjectArgs.class));
    }

    @Test
    void blankKey_rejected() {
        assertThatThrownBy(() -> storageClient.put(" ", new byte[0], "text/plain"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> storageClient.get(null))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
