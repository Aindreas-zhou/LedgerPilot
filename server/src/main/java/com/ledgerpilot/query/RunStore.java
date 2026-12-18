package com.ledgerpilot.query;

import static com.ledgerpilot.reconciliation.model.Ledger.*;

import com.fasterxml.jackson.core.type.TypeReference;
import com.ledgerpilot.common.*;
import java.time.LocalDate;
import java.util.*;
import org.springframework.jdbc.core.*;
import org.springframework.stereotype.Repository;

@Repository
public class RunStore {
  private final JdbcTemplate db;

  public RunStore(JdbcTemplate db) {
    this.db = db;
  }

  private static final String QUERY =
      """
      select r.id,r.scope_id,r.revision,r.snapshot,r.report,r.comparison,
      case when s.current_revision>r.revision then 'HISTORICAL' else s.state end as state,
      r.published_at from recon_run r join scope s on s.id=r.scope_id
      """;
  private final RowMapper<Published> mapper =
      (rs, n) ->
          new Published(
              rs.getObject(1, UUID.class),
              rs.getObject(2, UUID.class),
              rs.getInt(3),
              Json.read(rs.getString(4), Batch.class),
              Json.read(rs.getString(5), Report.class),
              Json.MAPPER.convertValue(
                  Json.parse(rs.getString(6)), new TypeReference<Map<String, String>>() {}),
              rs.getString(7),
              rs.getTimestamp(8).toInstant());

  public Published get(UUID id) {
    return db.query(QUERY + " where r.id=?", mapper, id).stream()
        .findFirst()
        .orElseThrow(Problem::missing);
  }

  // A new question uses the latest completed dataset. A waiting batch has no published result.
  public Optional<Published> latest(LocalDate day) {
    String filter = day == null ? "" : " and s.day=?";
    String sql =
        QUERY
            + " where r.revision=s.current_revision"
            + filter
            + " order by s.day desc,r.published_at desc,r.id limit 1";
    return (day == null ? db.query(sql, mapper) : db.query(sql, mapper, day)).stream().findFirst();
  }

  // §5.9 Match the observed revision exactly. A waiting correction cannot borrow a prior run.
  public List<Published> observed(Map<UUID, Integer> versions) {
    if (versions.isEmpty()) return List.of();
    return db.query(
        QUERY
            + """
            join jsonb_each_text(?::jsonb) v on r.scope_id=v.key::uuid and r.revision=v.value::int
            order by r.scope_id
            """,
        mapper,
        Json.write(versions));
  }

  public List<Published> recent(int limit) {
    return db.query(
        QUERY + " order by r.published_at desc,r.id limit ?", mapper, Math.min(100, limit));
  }
}
