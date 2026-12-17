package com.ledgerpilot.query;

import static com.ledgerpilot.reconciliation.model.Ledger.*;

import com.ledgerpilot.security.Access;
import java.time.*;
import java.util.*;
import java.util.stream.Collectors;

/** §5.11 Redact at the boundary: never serialize a raw snapshot to a browser or LLM. */
public record Published(
    UUID id,
    UUID scopeId,
    int revision,
    Batch batch,
    Report report,
    Map<String, String> changes,
    String state,
    Instant publishedAt) {
  public static boolean visible(String org, String row) {
    return "ALL".equals(org) || org.equals(row);
  }

  public List<Finding> issues(String org) {
    return report.findings().stream().filter(f -> visible(org, f.org())).toList();
  }

  public Map<String, Object> summary(String user) {
    String org = Access.org(user);
    var issues = issues(org);
    var roots =
        issues.stream()
            .filter(i -> i.verdict() == Verdict.DIFFERENCE)
            .map(Finding::root)
            .filter(Objects::nonNull)
            .collect(Collectors.toSet());
    long fen =
        batch.events().stream()
            .filter(e -> roots.contains(e.id()))
            .mapToLong(Event::amount)
            .reduce(0, Math::addExact);
    var result = new LinkedHashMap<String, Object>();
    result.put("id", id);
    result.put("scopeId", scopeId);
    result.put("revision", revision);
    result.put("day", batch.day());
    result.put("publishedAt", publishedAt);
    result.put("state", state);
    result.put("dual", batch.dual());
    if (batch.dual())
      for (String kind : List.of("DISBURSE", "REPAY", "INTEREST"))
        result.put(kind, Long.toString(metric(kind, org)));
    result.put("count", issues.size());
    result.put("affectedCount", roots.size());
    result.put("affectedFen", roots.isEmpty() && !issues.isEmpty() ? null : Long.toString(fen));
    result.put("principal", Long.toString(metric("OUT_PRINCIPAL", org)));
    result.put("incoming", Long.toString(metric("IN_PRINCIPAL", org)));
    result.put("fee", Long.toString(metric("FEE_NET", org)));
    String outcome = LayerSummary.verdict(issues);
    if (!batch.independentProof() && !outcome.equals("DIFFERENCE")) outcome = "UNVERIFIABLE";
    result.put("verdict", outcome);
    result.put("layers", LayerSummary.of(this, org, issues));
    if ("U-HQ-INV".equals(user)) result.put("comparison", changes);
    return result;
  }

  public long metric(String metric, String org) {
    long total = 0;
    for (var e : batch.events()) {
      if (!e.day().equals(batch.day()) || !e.success()) continue;
      if (!visible(org, "IN_PRINCIPAL".equals(metric) ? e.to() : e.from())) continue;
      long amount =
          switch (metric) {
            case "OUT_PRINCIPAL", "IN_PRINCIPAL" -> e.kind() == Kind.TRANSFER ? e.amount() : 0L;
            case "NET_PRINCIPAL" -> !e.principal() ? 0 : e.reversed() ? -e.amount() : e.amount();
            case "FEE_GROSS" -> e.kind() == Kind.CHARGE ? e.amount() : 0L;
            case "FEE_RETURN" -> e.kind() == Kind.REFUND ? e.amount() : 0L;
            case "DISBURSE", "REPAY", "INTEREST" -> e.kind().name().equals(metric) ? e.amount() : 0;
            case "FEE_NET" -> !e.fee() ? 0 : e.reversed() ? -e.amount() : e.amount();
            default -> throw com.ledgerpilot.common.Problem.invalid("未发布的指标");
          };
      total = Math.addExact(total, amount);
    }
    return total;
  }
}
