package com.ledgerpilot.simulation;

import com.fasterxml.jackson.databind.JsonNode;
import com.ledgerpilot.common.*;
import com.ledgerpilot.security.Access;
import java.net.URI;
import java.net.http.*;
import java.time.*;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.*;

@org.springframework.context.annotation.Profile("!worker")
@RestController
@RequestMapping("/api/v1/simulations")
public class Simulations {
  private final Access access;
  private final String token;
  private final JdbcTemplate db;
  private final HttpClient http =
      HttpClient.newBuilder()
          .version(HttpClient.Version.HTTP_1_1)
          .connectTimeout(Duration.ofSeconds(2))
          .build();

  Simulations(Access access, @Value("${LP_SIM_TOKEN}") String token, JdbcTemplate db) {
    this.access = access;
    this.token = token;
    this.db = db;
  }

  record Input(String scenario, LocalDate bizDay, UUID parentRef) {}

  @GetMapping
  public Object scopes() {
    access.require("SIM", "EXAM");
    return db.queryForList(
        "select id,day,scenario,state,current_revision as revision,reason from scope order by"
            + " updated_at desc");
  }

  @PostMapping
  public JsonNode generate(@RequestBody Input input) {
    access.require("SIM");
    if (input.scenario() == null || input.bizDay() == null) throw Problem.invalid("需要场景和业务日");
    var req =
        HttpRequest.newBuilder(URI.create("http://127.0.0.1:18744/simulate"))
            .header("X-Internal", token)
            .header("Content-Type", "application/json")
            .timeout(Duration.ofSeconds(10))
            .POST(HttpRequest.BodyPublishers.ofString(Json.write(input)))
            .build();
    try {
      var res = http.send(req, HttpResponse.BodyHandlers.ofString());
      if (res.statusCode() == 409) throw Problem.conflict("前版引用错误或已交付");
      if (res.statusCode() == 422) throw Problem.invalid("请检查场景与父版本");
      if (res.statusCode() != 200) throw new java.io.IOException();
      return Json.parse(res.body());
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw Problem.conflict("生成已中断");
    } catch (java.io.IOException e) {
      throw new Problem(503, "DEPENDENCY_UNAVAILABLE", "演练端暂不可用");
    }
  }
}
