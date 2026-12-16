package com.ledgerpilot.query;

import com.ledgerpilot.reconciliation.model.Ledger.Finding;
import com.ledgerpilot.reconciliation.model.Ledger.Verdict;
import java.util.*;

/** 5.4. Keep independent layer conclusions. A lack of evidence is never a PASS. */
final class LayerSummary {
  private LayerSummary() {}

  static int layer(String rule, String key, String org) {
    return switch (rule) {
      case "R01", "R02", "R04", "R14" -> 1;
      case "R11", "R13" -> 3;
      case "R12" -> 4;
      case "R07" -> key.startsWith(org + "/") ? 3 : 2;
      default -> 2;
    };
  }

  static String verdict(List<Finding> issues) {
    for (var outcome : List.of(Verdict.DIFFERENCE, Verdict.UNVERIFIABLE, Verdict.PENDING))
      if (issues.stream().anyMatch(x -> x.verdict() == outcome)) return outcome.name();
    return "PASS";
  }

  static List<Map<String, Object>> of(Published run, String org, List<Finding> visible) {
    int[] seen = new int[5];
    for (String identity : run.report().passed()) {
      String[] parts = identity.split("\\|", 4);
      if (parts.length == 4 && Published.visible(org, parts[2]))
        seen[layer(parts[0], parts[3], parts[2])]++;
    }
    var rows = new ArrayList<Map<String, Object>>();
    for (int i = 1; i <= 4; i++) {
      final int layerNumber = i;
      var issues =
          visible.stream().filter(f -> layer(f.rule(), f.key(), f.org()) == layerNumber).toList();
      long diff = issues.stream().filter(f -> f.verdict() == Verdict.DIFFERENCE).count();
      String state = issues.isEmpty() && seen[i] == 0 ? "NOT_APPLICABLE" : verdict(issues);
      if (i == 4 && !run.batch().independentProof() && diff == 0) state = "UNVERIFIABLE";
      rows.add(
          Map.of(
              "layer",
              "L" + i,
              "status",
              state,
              "passed",
              seen[i],
              "difference",
              diff,
              "unresolved",
              issues.size() - diff));
    }
    return rows;
  }
}
