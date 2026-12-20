package com.zhipinyuntu.common.storage;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 对象存储（S3 兼容，本地 RustFS）配置，前缀 {@code zpy.s3}（M1_CONTRACTS §0 / §1）。
 *
 * <p>默认值：endpoint {@code http://127.0.0.1:9000}、accessKey/secretKey {@code minioadmin}、
 * bucket {@code zpy}（首次使用时自动创建）。生产环境必须通过环境变量覆盖凭据。</p>
 *
 * @author zhipinyuntu
 */
@ConfigurationProperties(prefix = "zpy.s3")
public class S3Properties {

    public static final String DEFAULT_ENDPOINT = "http://127.0.0.1:9000";
    public static final String DEFAULT_ACCESS_KEY = "minioadmin";
    public static final String DEFAULT_SECRET_KEY = "minioadmin";
    public static final String DEFAULT_BUCKET = "zpy";

    /** S3 端点（如 http://127.0.0.1:9000）。 */
    private String endpoint = DEFAULT_ENDPOINT;

    /** Access Key。 */
    private String accessKey = DEFAULT_ACCESS_KEY;

    /** Secret Key。 */
    private String secretKey = DEFAULT_SECRET_KEY;

    /** 存储桶名称（首次使用自动创建）。 */
    private String bucket = DEFAULT_BUCKET;

    public String getEndpoint() {
        return endpoint;
    }

    public void setEndpoint(String endpoint) {
        this.endpoint = endpoint;
    }

    public String getAccessKey() {
        return accessKey;
    }

    public void setAccessKey(String accessKey) {
        this.accessKey = accessKey;
    }

    public String getSecretKey() {
        return secretKey;
    }

    public void setSecretKey(String secretKey) {
        this.secretKey = secretKey;
    }

    public String getBucket() {
        return bucket;
    }

    public void setBucket(String bucket) {
        this.bucket = bucket;
    }
}
