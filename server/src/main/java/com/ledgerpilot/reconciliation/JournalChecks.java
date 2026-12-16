package com.ledgerpilot.reconciliation;

import static com.ledgerpilot.reconciliation.model.Ledger.*;

import java.util.*;

/** §5.4 L3. Compare gross totals by bucket and balance separately by journal. */
final class JournalChecks {
  private final Checks c;

  JournalChecks(Checks checks) {
    c = checks;
  }

  void run() {
    var input = new HashMap<Bucket, Long>();
    var output = new HashMap<Bucket, Long>();
    var balance = new TreeMap<String, Long>();
    var posted = new HashSet<String>();
    for (var e : c.batch.entries()) input.merge(e.bucket(), e.fen(), Math::addExact);
    for (var line : c.batch.lines()) {
      output.merge(line.bucket(), line.fen(), Math::addExact);
      String group = line.bucket().org() + "/" + line.journal();
      balance.merge(
          group, line.bucket().side() == Side.D ? line.fen() : -line.fen(), Math::addExact);
      if (posted.add(group)) checkPosting(line);
    }
    var keys = new HashSet<>(input.keySet());
    keys.addAll(output.keySet());
    for (var b : keys) compare(b, input.get(b), output.get(b));
    balance.forEach(
        (key, n) -> c.check("R07", "UNBALANCED", key, key.split("/")[0], null, 0L, n, key));
  }

  private void compare(Bucket k, Long expected, Long actual) {
    String id = k.key();
    c.check("R11", "GL_BUCKET_MISSING", id, k.org(), null, true, actual != null, id);
    c.check("R11", "GL_BUCKET_EXTRA", id, k.org(), null, true, expected != null, id);
    if (expected != null && actual != null)
      c.check("R11", "GL_AMOUNT", id, k.org(), null, expected, actual, id);
  }

  private void checkPosting(Line l) {
    c.check(
        "R13",
        "POST_FAILED",
        l.journal(),
        l.bucket().org(),
        null,
        false,
        l.status() == Posting.FAILED,
        l.id());
    if (l.status() != Posting.FAILED)
      c.mark(
          "R13",
          "POST_OVERDUE",
          l.journal(),
          l.bucket().org(),
          null,
          "POSTED",
          l.status(),
          l.status() == Posting.POSTED ? Verdict.PASS : c.pending(),
          l.id());
  }
}
