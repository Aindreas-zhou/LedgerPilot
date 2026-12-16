package com.ledgerpilot.common;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import org.springframework.core.MethodParameter;
import org.springframework.http.*;
import org.springframework.http.converter.*;
import org.springframework.http.server.*;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.servlet.mvc.method.annotation.ResponseBodyAdvice;

@RestControllerAdvice
public class Responses implements ResponseBodyAdvice<Object> {
  public boolean supports(MethodParameter method, Class<? extends HttpMessageConverter<?>> c) {
    return !method.getContainingClass().equals(Errors.class)
        && !ByteArrayHttpMessageConverter.class.isAssignableFrom(c)
        && !StringHttpMessageConverter.class.isAssignableFrom(c);
  }

  public Object beforeBodyWrite(
      Object body,
      MethodParameter m,
      MediaType type,
      Class<? extends HttpMessageConverter<?>> c,
      ServerHttpRequest request,
      ServerHttpResponse response) {
    if (body == null || !request.getURI().getPath().startsWith("/api/v1/")) return body;
    var req = ((ServletServerHttpRequest) request).getServletRequest();
    return Map.of(
        "data",
        body,
        "meta",
        Map.of(
            "asOf",
            Instant.now(),
            "traceId",
            String.valueOf(req.getAttribute("trace")),
            "requestId",
            UUID.randomUUID(),
            "scopeLabel",
            String.valueOf(req.getAttribute("actor"))));
  }
}
