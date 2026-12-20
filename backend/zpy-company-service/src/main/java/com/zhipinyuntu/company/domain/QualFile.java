package com.zhipinyuntu.company.domain;

/**
 * 企业资质文件引用（{@code companies.qual_files} JSONB 数组元素）。
 *
 * @param fileKey  S3 对象 key（如 {@code company/cert/uuid.pdf}）
 * @param fileName 原始文件名（如 {@code 营业执照.pdf}）
 * @author zhipinyuntu
 */
public record QualFile(String fileKey, String fileName) {
}
