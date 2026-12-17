package com.ledgerpilot.ingestion;

import static com.ledgerpilot.reconciliation.model.Ledger.*;

import java.util.*;

/**
 * §5.3 A scope covers every institution. Only compare carrier controls here, never business counts.
 */
final class Gate {
  static final List<String> ORGS = List.of("SZ", "GZ");

  record Decision(String state, List<String> gaps) {}

  static Decision assess(Map<String, Packet> items) {
    var missing = new ArrayList<String>();
    var damaged = new ArrayList<String>();
    var pending = new ArrayList<String>();
    boolean dual = items.values().stream().anyMatch(Packet::dual);
    for (var org : ORGS)
      for (var source : dual ? List.of("CORE", "LOAN", "GL") : List.of("CORE", "ACC", "GL")) {
        var key = source + "/" + org;
        var p = items.get(key);
        if (p == null || !p.complete()) missing.add(key);
        else if (!p.valid()) damaged.add(key);
      }
    if (!damaged.isEmpty()) return new Decision("BLOCKED_INPUT", damaged);
    if (!missing.isEmpty()) return new Decision("WAITING_DATA", missing);
    var anchor = items.get("CORE/SZ");
    if (items.values().stream().anyMatch(p -> !p.scope().equals(anchor.scope())))
      return new Decision("BLOCKED_INPUT", List.of("SCOPE"));
    if (dual) {
      if (items.size() != 6
          || items.values().stream()
              .anyMatch(
                  p ->
                      !p.dual()
                          || !p.day().equals(anchor.day())
                          || p.revision() != anchor.revision()
                          || p.depends() != anchor.revision()))
        return new Decision("WAITING_DEPENDENCY", List.of("VERSION"));
      return new Decision("READY", List.of());
    }
    for (var org : ORGS) {
      Packet core = items.get("CORE/" + org),
          acc = items.get("ACC/" + org),
          gl = items.get("GL/" + org);
      if (core.revision() != anchor.revision() || acc.depends() != core.revision())
        pending.add("CORE/" + org);
      if (gl.depends() != acc.revision() || acc.revision() != items.get("ACC/SZ").revision())
        pending.add("GL/" + org);
    }
    if (items.values().stream().anyMatch(p -> !p.day().equals(anchor.day()))) pending.add("DAY");
    if (!pending.isEmpty()) return new Decision("WAITING_DEPENDENCY", pending);
    return new Decision("READY", List.of());
  }

  static Batch assemble(Map<String, Packet> values) {
    var core = values.get("CORE/SZ");
    if (core.dual()) {
      var events = combined(values, "events", Event.class);
      var entries = combined(values, "entries", Entry.class);
      var expected = combined(values, "expected", Allocation.class);
      return new Batch(
          core.day(),
          events,
          collect(values, "GL", "receives", Receive.class),
          entries,
          collect(values, "GL", "lines", Line.class),
          expected,
          collect(values, "GL", "actual", Allocation.class),
          true,
          true,
          true,
          true);
    }
    var observed = core.observation();
    return new Batch(
        core.day(),
        collect(values, "CORE", "events", Event.class),
        collect(values, "ACC", "receives", Receive.class),
        collect(values, "ACC", "entries", Entry.class),
        collect(values, "GL", "lines", Line.class),
        collect(values, "ACC", "expected", Allocation.class),
        collect(values, "GL", "actual", Allocation.class),
        observed.independentProof(),
        observed.historyCovered(),
        observed.pastDeadline(),
        observed.fresh());
  }

  private static <T> List<T> combined(Map<String, Packet> values, String field, Class<T> type) {
    var result = collect(values, "CORE", field, type);
    result.addAll(collect(values, "LOAN", field, type));
    return result;
  }

  private static <T> List<T> collect(
      Map<String, Packet> items, String system, String field, Class<T> type) {
    var all = new ArrayList<T>();
    for (var org : ORGS) {
      var array = items.get(system + "/" + org).rows().path(field);
      if (!array.isArray()) throw new IllegalArgumentException("缺少对象 " + field);
      array.forEach(item -> all.add(com.ledgerpilot.common.Json.read(item.toString(), type)));
    }
    return all;
  }
}
