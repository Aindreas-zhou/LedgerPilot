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
        "select id,day,scenario,state,current_revision as revision,reason, (select max(d.revision)"
            + " from delivery d where d.scope_id=scope.id) as delivered from scope order by"
            + " updated_at desc");
  }

  @PostMapping
  public JsonNode generate(@RequestBody Input input) {
    access.require("SIM");
    if (input.scenario() == null || input.bizDay() == null) throw Problem.invalid("需要场景和业务日");
    return send("/simulate", input);
  }

  @PostMapping(value = "/workbook", consumes = "multipart/form-data")
  public JsonNode upload(
      @RequestParam("file") org.springframework.web.multipart.MultipartFile file,
      @RequestParam(required = false) UUID parentRef,
      @RequestParam(defaultValue = "0") int version)
      throws java.io.IOException {
    access.require("SIM");
    if (file.isEmpty()
        || file.getSize() > 2097152
        || !Objects.toString(file.getOriginalFilename(), "")
            .toLowerCase(Locale.ROOT)
            .endsWith(".xlsx")) throw Problem.invalid("请上传不超过 2 MiB 的三系统演练 XLSX 工作簿");
    if ((parentRef == null && version != 0) || (parentRef != null && version < 1))
      throw Problem.invalid("更正交付须选择原演练和版本");
    var data = SimulationWorkbook.parse(file.getBytes());
    if (parentRef != null
        && !Boolean.TRUE.equals(
            db.queryForObject(
                """
select exists(select from scope where id=? and day=? and left(scenario,10)='DUAL_XLSX_'
   and (select max(revision) from delivery where scope_id=scope.id)=?)
""",
                Boolean.class,
                parentRef,
                data.bizDay(),
                version))) throw Problem.conflict("请核对原演练业务日与最新交付版本");
    var request = new LinkedHashMap<String, Object>();
    request.put("scenario", data.scenario());
    request.put("bizDay", data.bizDay());
    request.put("packets", data.packets());
    request.put("parentRef", parentRef);
    request.put("version", version);
    if (!access.current(access.user(), access.epoch())) throw Problem.denied();
    return send("/workbook", request);
  }

  private JsonNode send(String route, Object input) {
    var req =
        HttpRequest.newBuilder(URI.create("http://127.0.0.1:18744" + route))
            .header("X-Internal", token)
            .header("Content-Type", "application/json")
            .timeout(Duration.ofSeconds(10))
            .POST(HttpRequest.BodyPublishers.ofString(Json.write(input)))
            .build();
    try {
      var res = http.send(req, HttpResponse.BodyHandlers.ofString());
      if (res.statusCode() == 409) throw Problem.conflict("原批次版本已更新或数据与上一版相同，请刷新后核对");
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
