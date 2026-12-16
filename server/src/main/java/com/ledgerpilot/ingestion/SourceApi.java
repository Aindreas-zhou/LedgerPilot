package com.ledgerpilot.ingestion;

import com.ledgerpilot.common.Problem;
import com.ledgerpilot.security.Access;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/sources")
class SourceApi {
  private final JdbcTemplate db;
  private final Access access;

  SourceApi(JdbcTemplate db, Access access) {
    this.db = db;
    this.access = access;
  }

  record Request(String reason) {}

  @PostMapping("/SIM/{action:pause|enable}")
  Object change(@PathVariable String action, @RequestBody Request request) {
    access.require("OPS");
    if (request.reason() == null || request.reason().isBlank() || request.reason().length() > 200)
      throw Problem.invalid("请填写 1 至 200 字的采集变更原因");
    boolean enabled = "enable".equals(action);
    db.update(
        "update collection_control set enabled=?,reason=?,changed_by=?,changed_at=now() where"
            + " source='SIM'",
        enabled,
        request.reason().strip(),
        access.user());
    return Map.of("enabled", enabled);
  }

  @GetMapping("/SIM/metadata")
  Object describe() {
    access.require("DATA", "REVIEW");
    return List.of(
        Map.of(
            "name",
            "sealed_change",
            "description",
            "已封批交付变更清单",
            "key",
            "seq",
            "fields",
            "seq bigint 交付序号，scope uuid 演练域"),
        Map.of(
            "name",
            "sealed_packet",
            "description",
            "独立来源库封批快照，只读",
            "key",
            "scope,revision,system_code,org",
            "fields",
            "scope uuid 演练域，revision integer 交付版本，system_code text 来源，org text 机构，packet jsonb"
                + " 封批清单及业务行"),
        Map.of(
            "name",
            "CSV",
            "description",
            "UTF-8 文件及同名清单，SHA-256 校验",
            "key",
            "object,key",
            "fields",
            "object 对象，key 物理标识，record 业务行 JSON"));
  }
}
