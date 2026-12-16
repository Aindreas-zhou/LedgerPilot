package com.ledgerpilot.common;

import jakarta.servlet.http.HttpServletRequest;
import java.util.*;
import org.slf4j.LoggerFactory;
import org.springframework.core.convert.ConversionFailedException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.*;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.validation.BindException;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.ServletRequestBindingException;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.web.servlet.resource.NoResourceFoundException;

@RestControllerAdvice
public class Errors {
  @ExceptionHandler(Exception.class)
  ResponseEntity<Object> handle(Exception e, HttpServletRequest req) {
    Problem p =
        switch (e) {
          case Problem x -> x;
          case NoResourceFoundException x -> Problem.missing();
          case HttpRequestMethodNotSupportedException x ->
              new Problem(405, "METHOD_NOT_ALLOWED", "不支持此操作");
          case MaxUploadSizeExceededException x -> new Problem(413, "FILE_LIMIT", "文件超出20 MiB");
          case DuplicateKeyException x -> Problem.conflict("重复提交");
          default ->
              invalid(e)
                  ? new Problem(400, "INVALID_FIELD", "参数为空或格式不正确")
                  : new Problem(500, "INTERNAL_ERROR", "处理异常，请凭跟踪号联系管理员");
        };
    String trace = Objects.toString(req.getAttribute("trace"), UUID.randomUUID().toString());
    if (p.status >= 500)
      LoggerFactory.getLogger(Errors.class)
          .error(
              "trace={} error={} at={}", trace, e.getClass().getSimpleName(), e.getStackTrace()[0]);
    return ResponseEntity.status(p.status)
        .contentType(MediaType.APPLICATION_PROBLEM_JSON)
        .body(
            Map.of(
                "status",
                p.status,
                "code",
                p.code,
                "title",
                p.code,
                "detail",
                p.getMessage(),
                "instance",
                req.getRequestURI(),
                "traceId",
                trace,
                "retryable",
                p.status == 503));
  }

  private boolean invalid(Exception e) {
    return e instanceof IllegalArgumentException
        || e instanceof BindException
        || e instanceof HttpMessageNotReadableException
        || e instanceof MethodArgumentTypeMismatchException
        || e instanceof ConversionFailedException
        || e instanceof ServletRequestBindingException;
  }
}
