package com.ledgerpilot.reconciliation;

import static com.ledgerpilot.reconciliation.model.Ledger.*;
import static com.ledgerpilot.reconciliation.model.Ledger.Side.*;

import java.util.ArrayList;
import java.util.List;

/** Independent accounting contract SIM-R1 (§5.2.2), never derived from actual entries. */
public final class Rules {
  private Rules() {}

  public record Leg(String role, Bucket bucket, String pair, long amount) {}

  public static List<Leg> expected(Event e) {
    var legs = new ArrayList<Leg>();
    if (!e.success()) return legs;
    if (e.loan()) {
      add(legs, e, "L1", e.from(), e.kind() == Kind.DISBURSE ? "LOAN" : "DEP", null, D);
      add(
          legs,
          e,
          "L2",
          e.from(),
          switch (e.kind()) {
            case DISBURSE -> "DEP";
            case REPAY -> "LOAN";
            default -> "INTEREST";
          },
          null,
          C);
    } else if (e.fee()) {
      add(legs, e, "F1", e.from(), "DEP", null, D);
      add(legs, e, "F2", e.from(), "FEE", null, C);
    } else if (e.from().equals(e.to())) {
      add(legs, e, "T1", e.from(), "DEP", null, D);
      add(legs, e, "T2", e.to(), "DEP", null, C);
    } else {
      add(legs, e, "X1", e.from(), "DEP", null, D);
      add(legs, e, "X2", e.from(), "DUE", e.to(), C);
      add(legs, e, "X3", e.to(), "DUE", e.from(), D);
      add(legs, e, "X4", e.to(), "DEP", null, C);
    }
    return List.copyOf(legs);
  }

  private static void add(
      List<Leg> out, Event e, String role, String org, String account, String peer, Side side) {
    out.add(
        new Leg(
            role,
            new Bucket(org, account, peer, e.reversed() ? side.opposite() : side, e.day()),
            e.pair(),
            e.amount()));
  }
}
