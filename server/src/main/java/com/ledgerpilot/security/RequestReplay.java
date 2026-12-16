package com.ledgerpilot.security;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.ledgerpilot.common.Json;
import jakarta.servlet.*;
import jakarta.servlet.http.*;
import java.io.*;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.web.util.ContentCachingResponseWrapper;

/**
 * §5.13.1. Reserve before dispatch, replay resource references only, never replay private content.
 */
@Component
final class RequestReplay {
  private final JdbcTemplate db;

  RequestReplay(JdbcTemplate db) {
    this.db = db;
  }

  private static final Set<String> CREATE =
      Set.of(
          "/api/v1/simulations",
          "/api/v1/investigations",
          "/api/v1/investigation-intents",
          "/api/v1/memories",
          "/api/v1/knowledge/versions",
          "/api/v1/experiences",
          "/api/v1/schedules",
          "/api/v1/reports",
          "/api/v1/exports",
          "/api/v1/configs",
          "/api/v1/admin/changes",
          "/api/v1/conversations");

  void handle(HttpServletRequest req, HttpServletResponse res, FilterChain chain)
      throws IOException, ServletException {
    String route = req.getRequestURI(), key = req.getHeader("Idempotency-Key");
    if (!"POST".equals(req.getMethod())
        || key == null
        || !(CREATE.contains(route)
            || route.matches("/api/v1/conversations/[0-9a-fA-F-]{36}/messages"))) {
      chain.doFilter(req, res);
      return;
    }
    if (!key.matches("[a-zA-Z0-9_.:-]{1,128}")) {
      reject(res, 400, "INVALID_FIELD");
      return;
    }
    String subject = req.getAttribute("actor") + ":" + req.getAttribute("epoch");
    byte[] bytes = req.getInputStream().readNBytes(262145);
    if (bytes.length > 262144) {
      reject(res, 413, "FILE_LIMIT");
      return;
    }
    String digest = Json.hash(bytes);
    int created =
        db.update(
            """
insert into request_dedup values(?,?,?,?,'{}',now())
on conflict(actor,route,key) do update set digest=excluded.digest,result='{}',created_at=now()
where request_dedup.created_at < now()-interval '24 hours'
""",
            subject,
            route,
            key,
            digest);
    if (created == 0) {
      replay(req, res, subject, route, key, digest);
      return;
    }
    var wrapper = new ContentCachingResponseWrapper(res);
    try {
      chain.doFilter(wrap(req, bytes), wrapper);
      if (wrapper.getStatus() >= 200 && wrapper.getStatus() < 300) {
        var data = Json.MAPPER.readTree(wrapper.getContentAsByteArray()).path("data");
        ObjectNode refs = Json.MAPPER.createObjectNode();
        for (var field :
            List.of("id", "jobId", "intentId", "taskId", "state", "status", "revision", "rev"))
          if (data.has(field)) refs.set(field, data.get(field));
        db.update(
            "update request_dedup set result=?::jsonb where actor=? and route=? and key=?",
            Json.write(Map.of("data", refs, "status", wrapper.getStatus())),
            subject,
            route,
            key);
      } else if (wrapper.getStatus() < 500) {
        db.update(
            "delete from request_dedup where actor=? and route=? and key=?", subject, route, key);
      }
    } finally {
      wrapper.copyBodyToResponse();
    }
  }

  private void replay(
      HttpServletRequest req,
      HttpServletResponse res,
      String user,
      String route,
      String key,
      String digest)
      throws IOException {
    var rows =
        db.queryForList(
            "select digest,result::text from request_dedup where actor=? and route=? and key=?",
            user,
            route,
            key);
    if (rows.isEmpty()) {
      reject(res, 409, "RETRY_REQUEST");
      return;
    }
    var row = rows.getFirst();
    if (!digest.equals(row.get("digest"))) {
      reject(res, 409, "KEY_CONFLICT");
      return;
    }
    JsonNode obj = Json.parse(row.get("result").toString());
    if (!obj.has("status")) {
      reject(res, 409, "IN_PROGRESS");
      return;
    }
    res.setStatus(obj.get("status").asInt());
    res.setContentType("application/json;charset=UTF-8");
    res.getWriter()
        .write(
            Json.write(
                Map.of(
                    "data",
                    obj.path("data"),
                    "meta",
                    Map.of("replayed", true, "traceId", req.getAttribute("trace")))));
  }

  private static void reject(HttpServletResponse res, int status, String code) throws IOException {
    res.setStatus(status);
    res.setContentType("application/problem+json");
    res.getWriter().write(Json.write(Map.of("code", code, "status", status)));
  }

  private static HttpServletRequest wrap(HttpServletRequest req, byte[] payload) {
    var stream = new ByteArrayInputStream(payload);
    return new HttpServletRequestWrapper(req) {
      @Override
      public ServletInputStream getInputStream() {
        return new ServletInputStream() {
          public int read() {
            return stream.read();
          }

          public int read(byte[] b, int off, int n) {
            return stream.read(b, off, n);
          }

          public boolean isReady() {
            return true;
          }

          public boolean isFinished() {
            return stream.available() == 0;
          }

          public void setReadListener(ReadListener listener) {
            throw new UnsupportedOperationException();
          }
        };
      }
    };
  }
}
