package com.ledgerpilot.security;

import com.ledgerpilot.common.Problem;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

@Component
public class Access {
  private final org.springframework.beans.factory.ObjectProvider<HttpServletRequest> request;
  private final JdbcTemplate db;

  public Access(
      org.springframework.beans.factory.ObjectProvider<HttpServletRequest> request,
      JdbcTemplate db) {
    this.request = request;
    this.db = db;
  }

  public String user() {
    return String.valueOf(request.getObject().getAttribute("actor"));
  }

  public long epoch() {
    return (Long) request.getObject().getAttribute("epoch");
  }

  public static String org(String user) {
    return switch (user) {
      case "U-SZ" -> "SZ";
      case "U-GZ" -> "GZ";
      case "U-HQ-INV", "U-HQ-SUM" -> "ALL";
      default -> "NONE";
    };
  }

  public void require(String... allowed) {
    for (var id : allowed) if (user().equals("U-" + id)) return;
    throw Problem.denied();
  }

  public boolean canReadData() {
    return !org(user()).equals("NONE");
  }

  public boolean canReadDetail() {
    return canReadData() && !user().equals("U-HQ-SUM");
  }

  public boolean canMonitor() {
    return canReadDetail() || user().equals("U-OPS") || user().equals("U-SOURCE");
  }

  public String monitorOrg() {
    if (!canMonitor()) throw Problem.denied();
    return canReadDetail() ? org(user()) : "ALL";
  }

  public void data() {
    if (!canReadData()) throw Problem.denied();
  }

  public void detail() {
    if (!canReadDetail()) throw Problem.denied();
  }

  public void orgScope(String requested) {
    data();
    if (requested == null || (!org(user()).equals("ALL") && !org(user()).equals(requested)))
      throw Problem.denied();
  }

  public boolean current(String user, long epoch) {
    return Boolean.TRUE.equals(
        db.queryForObject(
            "select exists(select 1 from actor where code=? and active and epoch=?)",
            Boolean.class,
            user,
            epoch));
  }
}
