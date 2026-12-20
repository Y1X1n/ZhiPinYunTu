package com.zhipinyuntu.common.storage;

import io.minio.BucketExistsArgs;
import io.minio.GetObjectArgs;
import io.minio.GetObjectResponse;
import io.minio.GetPresignedObjectUrlArgs;
import io.minio.MakeBucketArgs;
import io.minio.MinioClient;
import io.minio.PutObjectArgs;
import io.minio.RemoveObjectArgs;
import io.minio.errors.ErrorResponseException;
import io.minio.http.Method;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.ByteArrayInputStream;
import java.util.concurrent.TimeUnit;

/**
 * S3 兼容对象存储客户端（基于 MinIO Java SDK，M1_CONTRACTS §1.2）。
 *
 * <ul>
 *   <li>构造时自动确保 {@code zpy.s3.bucket} 存在（不存在则创建）；</li>
 *   <li>{@link #put} 上传字节数组并指定 Content-Type；{@link #get} 读取全部字节；</li>
 *   <li>{@link #presignedGetUrl} 生成带时效的预签名下载 URL（默认 600 秒，最大 7 天）；</li>
 *   <li>{@link #delete} 删除对象；</li>
 *   <li>底层异常统一包装为 {@link StorageException}。</li>
 * </ul>
 *
 * <p>由 {@code S3AutoConfiguration} 自动装配：classpath 存在 {@code io.minio.MinioClient}
 * 且配置了 {@code zpy.s3.endpoint} 时生效（common 中 MinIO 依赖为 optional）。</p>
 *
 * @author zhipinyuntu
 */
public class S3StorageClient {

    private static final Logger log = LoggerFactory.getLogger(S3StorageClient.class);

    /** 预签名 URL 默认有效期（秒）。 */
    public static final int DEFAULT_PRESIGN_EXPIRY_SECONDS = 600;
    /** S3 预签名 URL 最大有效期（7 天，SDK 限制）。 */
    public static final int MAX_PRESIGN_EXPIRY_SECONDS = 7 * 24 * 3600;

    private final MinioClient client;
    private final String bucket;

    /**
     * 生产构造：根据 {@link S3Properties} 创建客户端并确保 bucket 存在。
     */
    public S3StorageClient(S3Properties properties) {
        this(MinioClient.builder()
                        .endpoint(properties.getEndpoint())
                        .credentials(properties.getAccessKey(), properties.getSecretKey())
                        .build(),
                properties.getBucket(), true);
    }

    /**
     * 测试用构造：注入已构建的 {@link MinioClient}（不自动检查 / 创建 bucket）。
     */
    S3StorageClient(MinioClient client, String bucket) {
        this(client, bucket, false);
    }

    /**
     * 测试用构造：注入已构建的 {@link MinioClient}，可指定是否自动确保 bucket 存在。
     */
    S3StorageClient(MinioClient client, String bucket, boolean ensureBucket) {
        this.client = client;
        this.bucket = bucket;
        if (ensureBucket) {
            ensureBucket();
        }
    }

    /**
     * 当前使用的存储桶名称。
     */
    public String bucket() {
        return bucket;
    }

    /**
     * 上传对象。
     *
     * @param key         对象 key（如 {@code company/cert/uuid.pdf}）
     * @param data        对象字节内容
     * @param contentType MIME 类型（为空时按 application/octet-stream）
     */
    public void put(String key, byte[] data, String contentType) {
        requireKey(key);
        if (data == null) {
            throw new IllegalArgumentException("data 不能为空");
        }
        String ct = (contentType == null || contentType.isBlank())
                ? "application/octet-stream" : contentType;
        try {
            client.putObject(PutObjectArgs.builder()
                    .bucket(bucket)
                    .object(key)
                    .stream(new ByteArrayInputStream(data), data.length, -1)
                    .contentType(ct)
                    .build());
        } catch (Exception ex) {
            throw new StorageException("上传对象失败: key=" + key, ex);
        }
    }

    /**
     * 读取对象全部字节；对象不存在或读取失败抛 {@link StorageException}。
     */
    public byte[] get(String key) {
        requireKey(key);
        try (GetObjectResponse response = client.getObject(GetObjectArgs.builder()
                .bucket(bucket)
                .object(key)
                .build())) {
            return response.readAllBytes();
        } catch (Exception ex) {
            throw new StorageException("读取对象失败: key=" + key, ex);
        }
    }

    /**
     * 生成预签名 GET URL（默认 600 秒）。
     */
    public String presignedGetUrl(String key) {
        return presignedGetUrl(key, DEFAULT_PRESIGN_EXPIRY_SECONDS);
    }

    /**
     * 生成预签名 GET URL。
     *
     * @param key           对象 key
     * @param expirySeconds 有效期（秒），≤0 取默认 600，最大 7 天
     */
    public String presignedGetUrl(String key, int expirySeconds) {
        requireKey(key);
        int expiry = expirySeconds <= 0
                ? DEFAULT_PRESIGN_EXPIRY_SECONDS
                : Math.min(expirySeconds, MAX_PRESIGN_EXPIRY_SECONDS);
        try {
            return client.getPresignedObjectUrl(GetPresignedObjectUrlArgs.builder()
                    .method(Method.GET)
                    .bucket(bucket)
                    .object(key)
                    .expiry(expiry, TimeUnit.SECONDS)
                    .build());
        } catch (Exception ex) {
            throw new StorageException("生成预签名 URL 失败: key=" + key, ex);
        }
    }

    /**
     * 删除对象（对象不存在时 S3 视为成功）。
     */
    public void delete(String key) {
        requireKey(key);
        try {
            client.removeObject(RemoveObjectArgs.builder()
                    .bucket(bucket)
                    .object(key)
                    .build());
        } catch (Exception ex) {
            throw new StorageException("删除对象失败: key=" + key, ex);
        }
    }

    private void ensureBucket() {
        try {
            boolean exists = client.bucketExists(BucketExistsArgs.builder().bucket(bucket).build());
            if (exists) {
                return;
            }
            try {
                client.makeBucket(MakeBucketArgs.builder().bucket(bucket).build());
                log.info("对象存储桶不存在，已自动创建: {}", bucket);
            } catch (ErrorResponseException ex) {
                String code = ex.errorResponse() == null ? null : ex.errorResponse().code();
                if ("BucketAlreadyOwnedByYou".equals(code) || "BucketAlreadyExists".equals(code)) {
                    // 并发创建：幂等视为成功
                    return;
                }
                throw ex;
            }
        } catch (Exception ex) {
            throw new StorageException("初始化对象存储桶失败: bucket=" + bucket, ex);
        }
    }

    private static void requireKey(String key) {
        if (key == null || key.isBlank()) {
            throw new IllegalArgumentException("对象 key 不能为空");
        }
    }
}
