package com.ledgerpilot.security;

import com.ledgerpilot.common.*;
import jakarta.servlet.*;
import jakarta.servlet.http.*;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.*;
import org.springframework.context.annotation.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.AnonymousAuthenticationFilter;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.filter.OncePerRequestFilter;

@org.springframework.context.annotation.Profile("!worker")
@Configuration
@RestController
@RequestMapping("/api/v1/session")
public class Auth {
  private final JdbcTemplate db;
  private final Properties secrets = new Properties();
  private final RequestReplay replay;

  public Auth(JdbcTemplate db, RequestReplay replay) throws IOException {
    this.replay = replay;
    this.db = db;
    try (var stream = Files.newInputStream(Path.of(".secrets/users"))) {
      secrets.load(stream);
    }
  }

  record Credentials(String user, String password) {}

  @PostMapping
  public Map<String, Object> login(@RequestBody Credentials input, HttpServletRequest request) {
    String u = input.user();
    if (u == null
        || input.password() == null
        || !secrets.containsKey(u)
        || !equal(input.password(), secrets.getProperty(u)))
      throw new Problem(401, "LOGIN_FAILED", "登录失败");
    db.update("insert into actor(code) values(?) on conflict do nothing", u);
    var epochs = db.queryForList("select epoch from actor where code=? and active", Long.class, u);
    if (epochs.isEmpty()) throw Problem.denied();
    if (request.getSession(false) != null) request.getSession().invalidate();
    var s = request.getSession(true);
    s.setAttribute("actor", u);
    s.setAttribute("epoch", epochs.getFirst());
    s.setAttribute("csrf", UUID.randomUUID().toString());
    request.setAttribute("actor", u);
    return session(request);
  }

  @GetMapping
  public Map<String, Object> session(HttpServletRequest req) {
    var s = req.getSession(false);
    return Map.of(
        "user",
        s.getAttribute("actor"),
        "csrf",
        s.getAttribute("csrf"),
        "org",
        Access.org((String) s.getAttribute("actor")));
  }

  @DeleteMapping
  public void logout(HttpServletRequest req) {
    req.getSession().invalidate();
  }

  private static boolean equal(String a, String b) {
    return a != null
        && b != null
        && MessageDigest.isEqual(
            a.getBytes(StandardCharsets.UTF_8), b.getBytes(StandardCharsets.UTF_8));
  }

  @Bean
  SecurityFilterChain security(HttpSecurity http) throws Exception {
    // §5.11 SIM-only, same-site HttpOnly sessions + explicit per-session token.
    return http.csrf(c -> c.disable())
        .formLogin(c -> c.disable())
        .httpBasic(c -> c.disable())
        .addFilterBefore(new Guard(), AnonymousAuthenticationFilter.class)
        .authorizeHttpRequests(r -> r.anyRequest().permitAll())
        .build();
  }

  private class Guard extends OncePerRequestFilter {
    protected void doFilterInternal(HttpServletRequest r, HttpServletResponse out, FilterChain next)
        throws IOException, ServletException {
      String path = r.getRequestURI(), verb = r.getMethod();
      if (!path.startsWith("/api/")) {
        next.doFilter(r, out);
        return;
      }
      String trace = UUID.randomUUID().toString();
      r.setAttribute("trace", trace);
      out.setHeader("X-Trace-Id", trace);
      try {
        if (!(path.equals("/api/v1/session") && verb.equals("POST"))) {
          var s = r.getSession(false);
          if (s == null || s.getAttribute("actor") == null) {
            deny(out, 401, trace);
            return;
          }
          var user = (String) s.getAttribute("actor");
          long epoch = (Long) s.getAttribute("epoch");
          r.setAttribute("actor", user);
          r.setAttribute("epoch", epoch);
          if (!Boolean.TRUE.equals(
              db.queryForObject(
                  "select exists(select 1 from actor where code=? and active and epoch=?)",
                  Boolean.class,
                  user,
                  epoch))) {
            s.invalidate();
            deny(out, 401, trace);
            return;
          }
          if (!verb.equals("GET")
              && !equal(r.getHeader("X-CSRF-Token"), (String) s.getAttribute("csrf"))) {
            deny(out, 403, trace);
            return;
          }
        }
        replay.handle(r, out, next);
      } finally {
        db.update(
            "insert into audit_event(actor,action,target,decision,trace) values(?,?,?,?,?)",
            Objects.toString(r.getAttribute("actor"), "anonymous"),
            verb,
            path,
            String.valueOf(out.getStatus()),
            trace);
      }
    }

    private void deny(HttpServletResponse res, int status, String trace) throws IOException {
      res.setStatus(status);
      res.setContentType("application/problem+json");
      res.getWriter()
          .write(
              Json.write(
                  Map.of(
                      "status",
                      status,
                      "traceId",
                      trace,
                      "code",
                      status == 401 ? "SESSION_EXPIRED" : "ACTION_DENIED")));
    }
  }
}
