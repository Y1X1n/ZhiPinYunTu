package com.zhipinyuntu.company.dto;

/**
 * 审核详情中的资质文件预签名访问地址（有效期 600s）。
 */
public record QualFileUrl(String fileKey, String fileName, String url) {
}
