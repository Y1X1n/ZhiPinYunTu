package com.zhipinyuntu.resume.error;

import com.zhipinyuntu.common.error.ErrorCode;

/**
 * 简历服务错误码（与 docs/error-codes.md 对齐，M1_CONTRACTS §5；M5_CONTRACTS §2 透传职位码）。
 *
 * @author zhipinyuntu
 */
public enum ResumeErrorCode implements ErrorCode {

    /**
     * 职位不存在（M5_CONTRACTS §2：推荐候选人调 job-service 内部接口失败 / 职位不存在，
     * 透传 docs/error-codes.md 既有码 40010，不新增错误码）。
     */
    JOB_NOT_FOUND(40010, "职位不存在"),
    /** 职位已下线或已过期（M5_CONTRACTS §2：仅 PUBLISHED 职位可推荐，透传既有码 40002）。 */
    JOB_OFFLINE(40002, "职位已下线或已过期"),
    /** 简历不存在。 */
    RESUME_NOT_FOUND(41001, "简历不存在"),
    /** 简历诊断失败（AI 服务不可用 / 返回异常）。 */
    AI_DIAGNOSE_FAILED(41003, "简历诊断失败，请稍后重试"),
    /** 简历解析失败（AI 服务不可用 / 非简历 / 旧版 doc 等）。 */
    RESUME_PARSE_FAILED(41004, "简历解析失败，请检查文件内容"),
    /** 文件上传失败（对象存储异常）。 */
    FILE_UPLOAD_FAILED(60004, "文件上传失败"),
    /** 文件大小超出限制（> 10MB）。 */
    FILE_TOO_LARGE(60005, "文件大小超出限制");

    private final int code;
    private final String message;

    ResumeErrorCode(int code, String message) {
        this.code = code;
        this.message = message;
    }

    @Override
    public int code() {
        return code;
    }

    @Override
    public String message() {
        return message;
    }
}
