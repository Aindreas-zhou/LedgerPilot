package com.ledgerpilot.reconciliation;

import static com.ledgerpilot.reconciliation.model.Ledger.*;

import java.util.*;
import java.util.function.Function;
import java.util.stream.Collectors;

/** §5.5 Positive assertions survive publication. A missing issue alone cannot prove recovery. */
final class Checks {
  final Batch batch;
  final Map<String, Event> events;
  final Map<String, Receive> accepts;
  final Map<String, Entry> entries;
  final List<Finding> findings = new ArrayList<>();
  final Set<String> passed = new TreeSet<>();

  Checks(Batch batch) {
    this.batch = batch;
    events = index(batch.events(), Event::id);
    accepts = index(batch.receives(), Receive::id);
    entries = index(batch.entries(), Entry::id);
    index(batch.lines(), Line::id);
    index(batch.lines(), Line::token);
    index(batch.expected(), Allocation::id);
    index(batch.actual(), Allocation::id);
  }

  static <T> Map<String, T> index(List<T> list, Function<T, String> key) {
    Map<String, T> result = new LinkedHashMap<>();
    for (var v : list)
      if (result.putIfAbsent(key.apply(v), v) != null)
        throw new IllegalArgumentException("物理记录标识重复: " + key.apply(v));
    return result;
  }

  Event event(Entry entry) {
    var r = accepts.get(entry.receiveId());
    return r == null ? null : events.get(r.eventId());
  }

  String root(Event e) {
    if (e == null) return null;
    if (e.kind() == Kind.TRANSFER || e.loan()) return e.id();
    if (e.kind() == Kind.REVERSAL) return e.original();
    var parent = events.get(e.parent());
    return parent != null && parent.kind() == Kind.REVERSAL ? parent.original() : e.parent();
  }

  void check(
      String rule,
      String code,
      String key,
      String org,
      Event e,
      Object want,
      Object got,
      String... ids) {
    mark(
        rule,
        code,
        key,
        org,
        e,
        want,
        got,
        Objects.equals(want, got) ? Verdict.PASS : Verdict.DIFFERENCE,
        ids);
  }

  void mark(
      String rule,
      String code,
      String key,
      String org,
      Event e,
      Object want,
      Object got,
      Verdict verdict,
      String... ids) {
    var f =
        new Finding(
            rule,
            code,
            key,
            org,
            root(e),
            String.valueOf(want),
            String.valueOf(got),
            verdict,
            List.of(ids));
    if (verdict == Verdict.PASS) passed.add(f.identity());
    else findings.add(f);
  }

  Verdict pending() {
    if (!batch.pastDeadline()) return Verdict.PENDING;
    return batch.fresh() ? Verdict.DIFFERENCE : Verdict.UNVERIFIABLE;
  }

  Report finish() {
    var roots =
        findings.stream()
            .filter(f -> f.verdict() == Verdict.DIFFERENCE)
            .map(Finding::root)
            .filter(Objects::nonNull)
            .filter(events::containsKey)
            .collect(Collectors.toSet());
    long total = 0;
    for (var id : roots) total = Math.addExact(total, events.get(id).amount());
    // Multiple physical failures can describe the same logical assertion.
    Map<String, Finding> collapsed = new TreeMap<>();
    for (Finding f : findings) {
      passed.remove(f.identity());
      collapsed.merge(
          f.identity(),
          f,
          (a, b) -> {
            var merged = new TreeSet<>(a.evidence());
            merged.addAll(b.evidence());
            return new Finding(
                a.rule(),
                a.code(),
                a.key(),
                a.org(),
                a.root(),
                a.expected(),
                a.actual().equals(b.actual()) ? a.actual() : a.actual() + " / " + b.actual(),
                a.verdict(),
                List.copyOf(merged));
          });
    }
    findings.clear();
    findings.addAll(collapsed.values());
    return new Report(findings, passed, total, roots.size());
  }
}
