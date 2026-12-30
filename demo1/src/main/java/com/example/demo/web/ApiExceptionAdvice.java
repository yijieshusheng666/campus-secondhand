package com.example.demo.web;

import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.task.TaskRejectedException;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.async.AsyncRequestTimeoutException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.multipart.MaxUploadSizeExceededException;

/** Client-facing errors must not contain SQL, paths, stack traces or credentials. */
@RestControllerAdvice(basePackages = "com.example.demo.controller")
public class ApiExceptionAdvice {
    private static final Logger log = LoggerFactory.getLogger(ApiExceptionAdvice.class);

    @ExceptionHandler({HttpMessageNotReadableException.class, MethodArgumentNotValidException.class,
            MissingServletRequestParameterException.class, MethodArgumentTypeMismatchException.class})
    public ResponseEntity<Map<String, Object>> invalidRequest(Exception ignored) {
        return failure(HttpStatus.BAD_REQUEST, "请求参数格式无效");
    }

    @ExceptionHandler(MaxUploadSizeExceededException.class)
    public ResponseEntity<Map<String, Object>> uploadTooLarge(MaxUploadSizeExceededException ignored) {
        return failure(HttpStatus.PAYLOAD_TOO_LARGE, "上传文件过大");
    }

    @ExceptionHandler(DuplicateKeyException.class)
    public ResponseEntity<Map<String, Object>> duplicate(DuplicateKeyException ignored) {
        return failure(HttpStatus.CONFLICT, "数据状态已变化，请刷新后重试");
    }

    @ExceptionHandler(DataAccessException.class)
    public ResponseEntity<Map<String, Object>> databaseError(DataAccessException error) {
        // Log the exception type only: JDBC details can include personal data or credentials.
        log.warn("Database request failed: {}", error.getClass().getSimpleName());
        return failure(HttpStatus.SERVICE_UNAVAILABLE, "服务暂时不可用，请稍后重试");
    }

    @ExceptionHandler({TaskRejectedException.class, AsyncRequestTimeoutException.class})
    public ResponseEntity<Map<String, Object>> busy(Exception ignored) {
        return failure(HttpStatus.SERVICE_UNAVAILABLE, "服务繁忙，请稍后重试");
    }

    private ResponseEntity<Map<String, Object>> failure(HttpStatus status, String message) {
        // Errors are JSON even when a streaming request advertises only text/event-stream.
        return ResponseEntity.status(status).contentType(MediaType.APPLICATION_JSON).body(ApiResponses.fail(message));
    }
}
