package com.zhipinyuntu.common.error;

/**
 * 统一错误码协议（DEV_STANDARDS §4.2）。
 *
 * <p>错误码为 5 位整型，按段分配：0 成功 · 10xxx 通用/参数 · 20xxx 认证/鉴权 ·
 * 30xxx 企业/入驻/审核 · 40xxx 职位/投递/面试/Offer/状态机 · 50xxx AI/外部模型/语音 ·
 * 60xxx 文件/存储/限流/系统。新增错误码必须先登记到 {@code docs/error-codes.md}。</p>
 *
 * <p>业务模块可定义自己的枚举实现本接口，并配合 {@link BizException} 使用。</p>
 *
 * @author zhipinyuntu
 */
public interface ErrorCode {

    /**
     * 错误码（整型）。
     */
    int code();

    /**
     * 默认提示文案（面向用户，中文）。
     */
    String message();
}
