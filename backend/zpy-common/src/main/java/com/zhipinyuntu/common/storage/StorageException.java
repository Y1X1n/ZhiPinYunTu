package com.zhipinyuntu.common.storage;

/**
 * 对象存储操作异常（{@link S3StorageClient} 抛出）。
 *
 * <p>业务服务可按需捕获并转换为各自错误码（如 60004 FILE_UPLOAD_FAILED）。</p>
 *
 * @author zhipinyuntu
 */
public class StorageException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    public StorageException(String message, Throwable cause) {
        super(message, cause);
    }

    public StorageException(String message) {
        super(message);
    }
}
