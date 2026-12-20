package com.zhipinyuntu.resume.domain;

/**
 * 简历附件引用（S3 对象 key + 原始文件名；M1_CONTRACTS §5）。
 *
 * @author zhipinyuntu
 */
public class Attachment {

    private String fileKey;
    private String fileName;

    public Attachment() {
    }

    public Attachment(String fileKey, String fileName) {
        this.fileKey = fileKey;
        this.fileName = fileName;
    }

    public String getFileKey() {
        return fileKey;
    }

    public void setFileKey(String fileKey) {
        this.fileKey = fileKey;
    }

    public String getFileName() {
        return fileName;
    }

    public void setFileName(String fileName) {
        this.fileName = fileName;
    }
}
