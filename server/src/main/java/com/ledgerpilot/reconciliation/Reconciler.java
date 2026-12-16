package com.ledgerpilot.reconciliation;

import static com.ledgerpilot.reconciliation.model.Ledger.*;

import java.util.*;
import java.util.stream.Collectors;

/** SIM-R1 §5.4. Never gate on equality of different systems' business totals. */
public final class Reconciler {
  public Report run(Batch snapshot) {
    Checks c = new Checks(snapshot);
    new EventChecks(c).run();
    new EntryChecks(c).run();
    new JournalChecks(c).run();
    new ReferenceChecks(c).run();
    return c.finish();
  }

  public Map<String, String> compare(
      Report before, Report after, boolean sameScope, boolean sameRules) {
    var result = new TreeMap<String, String>();
    var current = after.findings().stream().map(Finding::identity).collect(Collectors.toSet());
    for (var f : before.findings()) {
      String k = f.identity();
      String status;
      if (!sameScope) status = "INCOMPARABLE";
      else if (!sameRules) status = "RULE_CHANGED";
      else if (current.contains(k)) status = "PERSISTING";
      else if (after.passed().contains(k)) status = "CLEARED";
      else status = "INCOMPARABLE";
      result.put(k, status);
    }
    current.forEach(k -> result.putIfAbsent(k, sameScope && sameRules ? "NEW" : "INCOMPARABLE"));
    return result;
  }
}
