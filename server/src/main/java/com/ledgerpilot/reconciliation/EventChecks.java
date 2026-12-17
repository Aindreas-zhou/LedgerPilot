package com.ledgerpilot.reconciliation;

import static com.ledgerpilot.reconciliation.model.Ledger.*;
import static java.util.stream.Collectors.groupingBy;

import java.util.*;

/** L1 and §5.2.3. Physical deliveries, effective receives, and fee events have different grains. */
final class EventChecks {
  private final Checks c;
  private final Map<String, List<Event>> children;
  private final Map<String, List<Event>> reversals;

  EventChecks(Checks c) {
    this.c = c;
    children = c.events.values().stream().filter(Event::fee).collect(groupingBy(Event::parent));
    reversals =
        c.events.values().stream()
            .filter(e -> e.kind() == Kind.REVERSAL)
            .collect(groupingBy(Event::original));
  }

  void run() {
    var received = c.batch.receives().stream().collect(groupingBy(Receive::eventId));
    for (var e : c.events.values()) {
      if (!e.day().equals(c.batch.day())) continue;
      checkReceive(e, received.getOrDefault(e.id(), List.of()));
      if (!e.success()) continue;
      if (e.kind() == Kind.TRANSFER) checkCharge(e);
      if (e.kind() == Kind.REVERSAL) checkReversal(e);
      if (e.fee()) checkFeeParent(e);
    }
    for (var r : c.batch.receives()) {
      if (r.accepted() && !c.events.containsKey(r.eventId()))
        c.mark(
            "R01",
            "EXTRA_RECEIVE",
            r.id(),
            r.org(),
            null,
            "来源事件",
            r.eventId(),
            c.batch.historyCovered() ? Verdict.DIFFERENCE : Verdict.UNVERIFIABLE,
            r.id());
    }
  }

  private void checkReceive(Event e, List<Receive> group) {
    var valid = group.stream().filter(Receive::accepted).map(Receive::id).toArray(String[]::new);
    if (!e.success()) {
      if (e.state() == State.PROCESSING)
        c.mark("R04", "STATUS_MISMATCH", e.id(), e.from(), e, "终态", e.state(), c.pending(), e.id());
      else c.check("R04", "UNEXPECTED_BOOKING", e.id(), e.from(), e, 0, valid.length, valid);
      return;
    }
    boolean waiting = group.stream().anyMatch(r -> "PROCESSING".equals(r.status()));
    if (valid.length == 0 && waiting)
      c.mark(
          "R04",
          "STATUS_MISMATCH",
          e.id(),
          e.from(),
          e,
          "ACCEPTED",
          "PROCESSING",
          c.pending(),
          e.id());
    else
      c.check(
          "R01",
          c.batch.dual() ? "GL_RECEIPT_MISSING" : "MISSING_RECEIVE",
          e.id(),
          e.from(),
          e,
          1,
          Math.min(valid.length, 1),
          e.id());
    if (valid.length > 0)
      c.check("R02", "DUP_RECEIVE", e.id(), e.from(), e, 1, valid.length, valid);
  }

  private void checkFeeParent(Event e) {
    var p = c.events.get(e.parent());
    boolean correct =
        p != null
            && p.success()
            && p.principal()
            && p.reversed() == e.reversed()
            && e.from().equals(p.from());
    c.check("R10", "FEE_PARENT", e.id(), e.from(), e, true, correct, e.id());
  }

  private void checkCharge(Event e) {
    var fees =
        children.getOrDefault(e.id(), List.of()).stream()
            .filter(f -> f.kind() == Kind.CHARGE)
            .toList();
    if (fees.size() == 1 && fees.getFirst().state() == State.FAILED) return;
    if (fees.stream().anyMatch(f -> f.state() == State.PROCESSING)) {
      c.mark("R10", "FEE_PENDING", e.id(), e.from(), e, "终态", "处理中", c.pending(), e.id());
      return;
    }
    var ok = fees.stream().filter(Event::success).toList();
    c.check(
        "R10", "FEE_COUNT", e.id(), e.from(), e, e.feeExpected() == 0 ? 0 : 1, ok.size(), e.id());
    if (ok.size() == 1)
      c.check(
          "R10",
          "FEE_AMOUNT",
          e.id(),
          e.from(),
          e,
          e.feeExpected(),
          ok.getFirst().amount(),
          e.id());
  }

  private void checkReversal(Event e) {
    var origin = c.events.get(e.original());
    if (origin == null) {
      c.mark(
          "R10",
          "ORPHAN",
          e.id(),
          e.from(),
          e,
          "原交易",
          e.original(),
          c.batch.historyCovered() ? Verdict.DIFFERENCE : Verdict.UNVERIFIABLE,
          e.id());
      return;
    }
    var successful = reversals.get(e.original()).stream().filter(Event::success).toList();
    if (e.equals(successful.stream().filter(r -> r.day().equals(e.day())).findFirst().orElse(null)))
      c.check(
          "R10",
          "REVERSAL_DUP",
          origin.id(),
          origin.from(),
          origin,
          1,
          successful.size(),
          e.id(),
          origin.id());
    boolean matches =
        origin.kind() == Kind.TRANSFER
            && origin.success()
            && !origin.day().isAfter(e.day())
            && e.from().equals(origin.from())
            && e.to().equals(origin.to())
            && Objects.equals(e.pair(), origin.pair());
    c.check("R10", "ORIGINAL", e.id(), e.from(), e, true, matches, e.id(), origin.id());
    c.check(
        "R10",
        "REVERSAL_AMOUNT",
        e.id(),
        e.from(),
        e,
        origin.amount(),
        e.amount(),
        e.id(),
        origin.id());
    var fees =
        children.getOrDefault(origin.id(), List.of()).stream().filter(Event::success).toList();
    var refunds = children.getOrDefault(e.id(), List.of()).stream().filter(Event::success).toList();
    if (refunds.size() < fees.size()) {
      c.mark(
          "R10",
          "REFUND_MISSING",
          e.id(),
          e.from(),
          e,
          fees.size(),
          refunds.size(),
          c.pending(),
          e.id());
      return;
    }
    c.check("R10", "REFUND_MISSING", e.id(), e.from(), e, fees.size(), refunds.size(), e.id());
    for (var fee : fees) {
      var amounts =
          refunds.stream().filter(r -> fee.id().equals(r.original())).map(Event::amount).toList();
      c.check(
          "R10", "REFUND_AMOUNT", fee.id(), e.from(), e, List.of(fee.amount()), amounts, fee.id());
    }
  }
}
