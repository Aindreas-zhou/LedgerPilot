package com.ledgerpilot.query;

import com.ledgerpilot.common.Json;
import com.ledgerpilot.common.Problem;
import java.time.LocalDate;
import java.util.*;

/** 5.6.2. Filter the already-authorized projection. Amounts have an exact integer-fen boundary. */
public record RowFilter(String account, String side, Long minFen, Long maxFen, LocalDate day) {
  public RowFilter {
    if (minFen != null && minFen < 0
        || maxFen != null && maxFen < 0
        || minFen != null && maxFen != null && minFen > maxFen)
      throw Problem.invalid("金额区间必须是由小到大的非负整数分");
    if (account != null && !Set.of("DEP", "DUE", "FEE", "LOAN", "INTEREST").contains(account)
        || side != null && !Set.of("D", "C").contains(side))
      throw Problem.invalid("科目或方向不符合模拟核算口径");
  }

  boolean accepts(Object value) {
    var row = Json.MAPPER.valueToTree(value);
    var bucket = row.path("bucket");
    if (account != null && !account.equals(bucket.path("account").asText())) return false;
    if (side != null && !side.equals(bucket.path("side").asText())) return false;
    if (day != null
        && !day.toString()
            .equals(row.has("day") ? row.path("day").asText() : bucket.path("day").asText()))
      return false;
    if (minFen == null && maxFen == null) return true;
    if (!row.has("fen") && !row.has("amount")) return false;
    long amount = row.has("fen") ? row.path("fen").asLong() : row.path("amount").asLong();
    return (minFen == null || minFen <= amount) && (maxFen == null || amount <= maxFen);
  }
}
