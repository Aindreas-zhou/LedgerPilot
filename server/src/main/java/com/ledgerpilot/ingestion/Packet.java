package com.ledgerpilot.ingestion;

import com.fasterxml.jackson.databind.JsonNode;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/** §5.1 Delivery envelope. Never infer an empty delivery from an absent file. */
public record Packet(
    UUID scope,
    String system,
    String org,
    int revision,
    int depends,
    String scenario,
    LocalDate day,
    int count,
    boolean complete,
    String digest,
    JsonNode rows,
    @com.fasterxml.jackson.annotation.JsonInclude(
            com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
        Conditions conditions) {
  public record Conditions(
      boolean independentProof,
      boolean historyCovered,
      boolean pastDeadline,
      boolean fresh,
      @com.fasterxml.jackson.annotation.JsonInclude(
              com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
          String verification) {}

  Conditions observation() {
    return conditions == null ? new Conditions(true, true, true, true, null) : conditions;
  }

  String key() {
    return system + "/" + org;
  }

  public boolean dual() {
    return scenario != null && scenario.startsWith("DUAL_");
  }

  boolean valid() {
    if (!complete || rows == null || !rows.isObject() || count < 0 || revision < 1) return false;
    if (dual() && rows.has("operations")) return false;
    var required =
        dual()
            ? switch (system) {
              case "CORE", "LOAN" ->
                  List.of("events", "entries", "expected", "sends", "logs", "close");
              case "GL" -> List.of("receives", "acks", "logs", "close", "lines", "actual");
              default -> List.<String>of();
            }
            : switch (system) {
              case "CORE" -> List.of("events");
              case "ACC" -> List.of("receives", "entries", "expected");
              case "GL" -> List.of("lines", "actual");
              default -> List.<String>of();
            };
    if (required.size() + (rows.has("operations") ? 1 : 0) != rows.size()
        || required.isEmpty()
        || !required.stream().allMatch(rows::has)) return false;
    int n = 0;
    for (var array : rows) {
      var keys = new java.util.HashSet<String>();
      if (!array.isArray()) return false;
      for (var item : array)
        if (!item.hasNonNull("id") || !keys.add(item.get("id").asText())) return false;
      n += array.size();
    }
    return count == n;
  }
}
