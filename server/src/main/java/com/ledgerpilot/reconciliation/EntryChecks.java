package com.ledgerpilot.reconciliation;

import static com.ledgerpilot.reconciliation.model.Ledger.*;
import static java.util.stream.Collectors.groupingBy;

import java.util.*;

/** L2: use roles rather than amount/account for alignment, retaining independent errors. */
final class EntryChecks {
  private final Checks c;

  EntryChecks(Checks checks) {
    c = checks;
  }

  void run() {
    var groups = c.batch.entries().stream().collect(groupingBy(Entry::receiveId));
    for (var r : c.batch.receives()) {
      Event e = c.events.get(r.eventId());
      var actual = groups.getOrDefault(r.id(), List.of());
      if (!r.accepted() || e == null || !e.success()) {
        if (!actual.isEmpty())
          c.check("R04", "UNEXPECTED_ENTRY", r.id(), r.org(), e, 0, actual.size(), r.id());
        continue;
      }
      checkGroup(r, e, actual);
    }
    for (var leg : c.batch.entries())
      if (!c.accepts.containsKey(leg.receiveId()))
        c.check(
            "R01",
            "ORPHAN_LEG",
            leg.id(),
            leg.bucket().org(),
            null,
            "有效接收",
            leg.receiveId(),
            leg.id());
  }

  private void checkGroup(Receive r, Event e, List<Entry> actual) {
    var byRole = actual.stream().collect(groupingBy(Entry::role));
    for (var leg : Rules.expected(e)) {
      var matched = byRole.remove(leg.role());
      int n = matched == null ? 0 : matched.size();
      String key = e.id() + "/" + leg.role();
      c.check("R03", "MISSING_LEG", key, leg.bucket().org(), e, 1, Math.min(n, 1), r.id());
      c.check("R03", "EXTRA_LEG", key, leg.bucket().org(), e, 1, Math.max(n, 1), r.id());
      if (n == 1) compare(e, key, leg, matched.getFirst());
    }
    for (var x : byRole.values())
      c.check(
          "R03", "EXTRA_LEG", e.id() + "/" + x.getFirst().role(), r.org(), e, 0, x.size(), r.id());
    var balances = new HashMap<String, Long>();
    for (var entry : actual)
      balances.merge(
          entry.bucket().org(),
          entry.bucket().side() == Side.D ? entry.fen() : -entry.fen(),
          Math::addExact);
    balances.forEach(
        (org, balance) ->
            c.check("R07", "UNBALANCED", e.id() + "/" + org, org, e, 0L, balance, r.id()));
    if (!e.from().equals(e.to())) checkPair(e, actual);
  }

  private void compare(Event e, String key, Rules.Leg want, Entry actual) {
    Bucket l = want.bucket(), r = actual.bucket();
    c.check("R03", "AMOUNT", key, l.org(), e, want.amount(), actual.fen(), actual.id());
    c.check("R05", "ACCOUNT", key, l.org(), e, l.account(), r.account(), actual.id());
    c.check("R06", "DIRECTION", key, l.org(), e, l.side(), r.side(), actual.id());
    c.check("R08", "ORG", key, l.org(), e, l.org(), r.org(), actual.id());
    c.check("R14", "DATE_MISMATCH", key, l.org(), e, l.day(), r.day(), actual.id());
  }

  private void checkPair(Event e, List<Entry> entries) {
    var legs = entries.stream().filter(x -> x.bucket().account().equals("DUE")).toList();
    boolean valid =
        legs.size() == 2
            && legs.stream()
                .allMatch(
                    x ->
                        Objects.equals(x.pair(), e.pair())
                            && Rules.expected(e).stream()
                                .anyMatch(
                                    leg ->
                                        leg.role().equals(x.role())
                                            && leg.bucket().equals(x.bucket()))
                            && x.fen() == e.amount()
                            && Objects.equals(
                                x.bucket().peer(),
                                x.bucket().org().equals(e.from()) ? e.to() : e.from()))
            && legs.getFirst().bucket().side() != legs.getLast().bucket().side()
            && !legs.getFirst().bucket().org().equals(legs.getLast().bucket().org());
    c.check(
        "R09",
        "INTERBRANCH",
        e.id(),
        e.from(),
        e,
        true,
        valid,
        legs.stream().map(Entry::id).toArray(String[]::new));
  }
}
