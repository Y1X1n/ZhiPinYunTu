package com.zhipinyuntu.talent.controller.coach;

import com.zhipinyuntu.common.result.Result;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.multipart.MaxUploadSizeExceededException;

/**
 * COACH Controller 文件超限兜底：容器 multipart 上限触发时仍按业务码 60005 返回（HTTP 200 Result）。
 */
@RestControllerAdvice(assignableTypes = CoachController.class)
public class CoachMultipartExceptionHandler {

    @ExceptionHandler(MaxUploadSizeExceededException.class)
    public Result<Void> handleMaxUploadSize(MaxUploadSizeExceededException ex) {
        return Result.fail(60005, "文件大小超出限制（录音最大 5MB，简历附件最大 10MB）");
    }
}
