package com.zhipinyuntu.company.dto;

/**
 * 资质文件上传结果：{@code {fileKey, fileName}}。
 */
public record FileUploadResponse(String fileKey, String fileName) {
}
