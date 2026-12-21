package com.zhipinyuntu.company.dto;

/**
 * 企业 Logo 上传结果：{@code {logoUrl}}。
 *
 * <p>{@code logoUrl} 为相对公开访问路径 {@code /api/company/files/public/company/logo/{uuid}.{ext}}，
 * 前端可直接用于 {@code <img src>} 或写入企业主页 {@code logoUrl}（M8_CONTRACTS §2）。</p>
 */
public record LogoUploadResponse(String logoUrl) {
}
