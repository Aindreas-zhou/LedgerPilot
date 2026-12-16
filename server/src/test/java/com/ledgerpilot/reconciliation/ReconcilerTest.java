package com.ledgerpilot.reconciliation;

import static com.ledgerpilot.reconciliation.model.Ledger.*;
import static org.junit.jupiter.api.Assertions.*;

import java.util.*;
import org.junit.jupiter.api.Test;

class ReconcilerTest {
  private final Reconciler engine = new Reconciler();
  private final Finding issue =
      new Finding(
          "R02", "DUP_RECEIVE", "A", "SZ", "A", "1", "2", Verdict.DIFFERENCE, List.of("RA", "RA2"));
  private final Report flawed = new Report(List.of(issue), Set.of(), 10000, 1);
  private final Report cleared = new Report(List.of(), Set.of(issue.identity()), 0, 0);

  @Test
  void recordDisappearingIsNotPositiveProof() {
    var unknown = new Report(List.of(), Set.of(), 0, 0);
    assertEquals("INCOMPARABLE", engine.compare(flawed, unknown, true, true).get(issue.identity()));
    assertEquals("CLEARED", engine.compare(flawed, cleared, true, true).get(issue.identity()));
  }

  @Test
  void versionAndScopeArePreconditionsForComparison() {
    assertEquals(
        "RULE_CHANGED", engine.compare(flawed, cleared, true, false).get(issue.identity()));
    assertEquals(
        "INCOMPARABLE", engine.compare(flawed, cleared, false, true).get(issue.identity()));
    assertEquals("PERSISTING", engine.compare(flawed, flawed, true, true).get(issue.identity()));
  }
}
