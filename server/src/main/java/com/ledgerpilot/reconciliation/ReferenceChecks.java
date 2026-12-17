package com.ledgerpilot.reconciliation;

import static com.ledgerpilot.reconciliation.model.Ledger.*;
import static java.util.stream.Collectors.groupingBy;

import java.util.*;

/**
 * §5.4 L4: the expected reference is the signed output of the source ledger, never rebuilt from GL.
 */
final class ReferenceChecks {
  private final Checks c;

  ReferenceChecks(Checks checks) {
    c = checks;
  }

  void run() {
    var expected = Checks.index(c.batch.expected(), Allocation::key);
    var refs = c.batch.actual().stream().collect(groupingBy(Allocation::key));
    var lines = Checks.index(c.batch.lines(), Line::token);
    var sourceSum = new HashMap<String, Long>();
    var targetSum = new HashMap<String, Long>();
    if (!c.batch.independentProof())
      c.mark("R12", "NO_ANCHOR", "REFERENCE", "ALL", null, "独立清单", "未提供", Verdict.UNVERIFIABLE);
    else for (var a : expected.values()) compare(a, refs.getOrDefault(a.key(), List.of()));
    for (var a : c.batch.actual()) {
      sourceSum.merge(a.entryId(), a.fen(), Math::addExact);
      targetSum.merge(a.target(), a.fen(), Math::addExact);
      boolean unexpected = c.batch.independentProof() && !expected.containsKey(a.key());
      if (unexpected || !lines.containsKey(a.target()) || !c.entries.containsKey(a.entryId()))
        c.check("R12", "REF_EXTRA", a.id(), "ALL", null, "有效来源及目标", a.key(), a.id());
    }
    for (var e : c.entries.values())
      c.check(
          "R12",
          "REF_AMOUNT",
          "source/" + stable(e),
          e.bucket().org(),
          c.event(e),
          e.fen(),
          sourceSum.getOrDefault(e.id(), 0L),
          e.id());
    for (var line : lines.values())
      c.check(
          "R12",
          "REF_AMOUNT",
          "line/" + line.token(),
          line.bucket().org(),
          null,
          line.fen(),
          targetSum.getOrDefault(line.token(), 0L),
          line.id());
  }

  private String stable(Entry e) {
    Event event = c.event(e);
    return event == null ? e.id() : event.id() + "/" + e.role();
  }

  private void compare(Allocation expected, List<Allocation> actual) {
    var e = c.entries.get(expected.entryId());
    if (e == null) {
      c.mark(
          "R12",
          "ANCHOR_ORPHAN",
          expected.key(),
          "ALL",
          null,
          "来源分录",
          expected.entryId(),
          Verdict.UNVERIFIABLE);
      return;
    }
    String id = stable(e) + "/" + expected.number() + "/" + expected.target(),
        org = e.bucket().org();
    var event = c.event(e);
    c.check("R12", "REF_MISSING", id, org, event, 1, Math.min(actual.size(), 1), expected.id());
    if (!actual.isEmpty())
      c.check(
          "R12",
          "REF_DUP",
          id,
          org,
          event,
          1,
          actual.size(),
          actual.stream().map(Allocation::id).toArray(String[]::new));
    if (actual.size() != 1) return;
    var a = actual.getFirst();
    c.check(
        "R12", "REF_TARGET", id, org, event, expected.target(), a.target(), expected.id(), a.id());
    c.check("R12", "REF_AMOUNT", id, org, event, expected.fen(), a.fen(), expected.id(), a.id());
  }
}
