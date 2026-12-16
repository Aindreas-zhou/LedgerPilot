package com.ledgerpilot.query;

import static com.ledgerpilot.query.Published.visible;
import static com.ledgerpilot.reconciliation.model.Ledger.*;

import com.ledgerpilot.common.Problem;
import java.util.*;
import org.springframework.stereotype.Service;

/** §5.6 Drill-down follows actual links only. The caller cannot override its data scope. */
@Service
public class TraceService {
  public Map<String, Object> trace(Published run, String org, String kind, String id) {
    Batch b = run.batch();
    Set<String> selected = new LinkedHashSet<>();
    if (kind.equals("event")) selected.add(id);
    else if (!kind.equals("line")) throw Problem.invalid("仅支持交易或凭证行");
    var lines = b.lines().stream().filter(l -> visible(org, l.bucket().org())).toList();
    if (kind.equals("line") && lines.stream().noneMatch(l -> l.token().equals(id)))
      throw Problem.missing();
    var refs =
        b.actual().stream().filter(r -> kind.equals("event") || r.target().equals(id)).toList();
    var ids = new HashSet<String>();
    if (kind.equals("line")) refs.forEach(r -> ids.add(r.entryId()));
    Set<String> receiveIds = new HashSet<>();
    if (kind.equals("event")) {
      b.receives().stream()
          .filter(r -> selected.contains(r.eventId()))
          .forEach(r -> receiveIds.add(r.id()));
    }
    var entries =
        b.entries().stream()
            .filter(x -> visible(org, x.bucket().org()))
            .filter(e -> ids.contains(e.id()) || receiveIds.contains(e.receiveId()))
            .toList();
    entries.forEach(
        e -> {
          ids.add(e.id());
          receiveIds.add(e.receiveId());
        });
    var receives = b.receives().stream().filter(r -> receiveIds.contains(r.id())).toList();
    receives.forEach(r -> selected.add(r.eventId()));
    var events =
        b.events().stream()
            .filter(e -> selected.contains(e.id()))
            .filter(e -> visible(org, e.from()) || visible(org, e.to()))
            .map(e -> eventView(e, org))
            .toList();
    if (kind.equals("event") && events.isEmpty()) throw Problem.missing();
    var visibleEntries =
        entries.stream().map(Entry::id).collect(java.util.stream.Collectors.toSet());
    var visibleTokens =
        lines.stream().map(Line::token).collect(java.util.stream.Collectors.toSet());
    var linked =
        refs.stream()
            .filter(a -> visibleEntries.contains(a.entryId()) && visibleTokens.contains(a.target()))
            .toList();
    var tokens = linked.stream().map(Allocation::target).toList();
    return Map.of(
        "events",
        events,
        "receives",
        receives.stream().filter(r -> visible(org, r.org())).toList(),
        "entries",
        entries,
        "references",
        linked,
        "lines",
        lines.stream().filter(l -> tokens.contains(l.token())).toList(),
        "proof",
        b.independentProof() ? "独立清单可核验" : "归属未验证");
  }

  static Map<String, Object> eventView(Event e, String org) {
    return Map.of(
        "id",
        e.id(),
        "day",
        e.day(),
        "from",
        e.from(),
        "to",
        e.to(),
        "amount",
        Long.toString(e.amount()),
        "kind",
        e.kind(),
        "state",
        e.state());
  }
}
