package com.zhipinyuntu.common.error;

import com.zhipinyuntu.common.result.Result;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.validation.BindException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingRequestHeaderException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.HandlerMethodValidationException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

/**
 * 全局异常处理器（DEV_STANDARDS §4.2）：统一把异常映射为
 * {@code {"code","message","data","traceId"}}，堆栈只进日志、不进响应。
 *
 * <ul>
 *   <li>业务异常 {@link BizException}：HTTP 200，响应体 {@code code} 为已登记业务错误码；</li>
 *   <li>参数校验类异常：HTTP 400，{@code code} 为 10001（必填缺失）/ 10002（格式错误）；</li>
 *   <li>未知异常：HTTP 500，{@code code} 固定 60999（系统繁忙），堆栈记 error 日志。</li>
 * </ul>
 *
 * <p>本类由 {@code ZpyCommonAutoConfiguration} 以 Bean 方式装配（仅 Servlet Web 应用生效），
 * 业务服务无需在自身包内重复扫描。</p>
 *
 * @author zhipinyuntu
 */
@RestControllerAdvice
public class GlobalExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);

    @ExceptionHandler(BizException.class)
    public Result<Void> handleBizException(BizException ex) {
        log.warn("业务异常 code={} message={}", ex.getCode(), ex.getMessage());
        return Result.fail(ex.getCode(), ex.getMessage());
    }

    /**
     * {@code @Valid} 请求体校验失败（MethodArgumentNotValidException 为 BindException 子类，Spring 优先匹配本方法）。
     */
    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<Result<Void>> handleMethodArgumentNotValid(MethodArgumentNotValidException ex) {
        String detail = ex.getBindingResult().getFieldErrors().stream()
                .findFirst()
                .map(error -> error.getField() + ": " + error.getDefaultMessage())
                .orElse(CommonErrorCode.PARAM_INVALID.message());
        log.warn("参数校验失败: {}", detail);
        return badRequest(CommonErrorCode.PARAM_INVALID, detail);
    }

    @ExceptionHandler(BindException.class)
    public ResponseEntity<Result<Void>> handleBindException(BindException ex) {
        String detail = ex.getFieldErrors().stream()
                .findFirst()
                .map(error -> error.getField() + ": " + error.getDefaultMessage())
                .orElse(CommonErrorCode.PARAM_INVALID.message());
        log.warn("参数绑定失败: {}", detail);
        return badRequest(CommonErrorCode.PARAM_INVALID, detail);
    }

    @ExceptionHandler(HandlerMethodValidationException.class)
    public ResponseEntity<Result<Void>> handleHandlerMethodValidation(HandlerMethodValidationException ex) {
        log.warn("方法参数校验失败: {}", ex.getMessage());
        return badRequest(CommonErrorCode.PARAM_INVALID, CommonErrorCode.PARAM_INVALID.message());
    }

    @ExceptionHandler(MissingServletRequestParameterException.class)
    public ResponseEntity<Result<Void>> handleMissingParameter(MissingServletRequestParameterException ex) {
        String detail = "缺少必填参数: " + ex.getParameterName();
        log.warn(detail);
        return badRequest(CommonErrorCode.PARAM_MISSING, detail);
    }

    @ExceptionHandler(MissingRequestHeaderException.class)
    public ResponseEntity<Result<Void>> handleMissingHeader(MissingRequestHeaderException ex) {
        String detail = "缺少请求头: " + ex.getHeaderName();
        log.warn(detail);
        return badRequest(CommonErrorCode.PARAM_MISSING, detail);
    }

    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    public ResponseEntity<Result<Void>> handleTypeMismatch(MethodArgumentTypeMismatchException ex) {
        String detail = "参数格式错误: " + ex.getName();
        log.warn(detail);
        return badRequest(CommonErrorCode.PARAM_INVALID, detail);
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<Result<Void>> handleMessageNotReadable(HttpMessageNotReadableException ex) {
        log.warn("请求体解析失败: {}", ex.getMessage());
        return badRequest(CommonErrorCode.PARAM_INVALID, CommonErrorCode.PARAM_INVALID.message());
    }

    /**
     * 未知异常兜底：记录完整堆栈，响应仅返回 60999 与通用提示。
     */
    @ExceptionHandler(Exception.class)
    public ResponseEntity<Result<Void>> handleUnexpected(Exception ex) {
        log.error("未处理异常", ex);
        return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                .body(Result.fail(CommonErrorCode.INTERNAL_ERROR));
    }

    private ResponseEntity<Result<Void>> badRequest(ErrorCode errorCode, String message) {
        return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .body(Result.fail(errorCode.code(), message));
    }
}
