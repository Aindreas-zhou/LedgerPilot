package com.ledgerpilot.monitor;

import com.ledgerpilot.common.Problem;
import com.ledgerpilot.security.Access;
import java.time.LocalDate;
import java.util.*;
import org.springframework.jdbc.core.namedparam.*;
import org.springframework.stereotype.Service;

/**
 * §5.9. Read the same latest observed revisions as MonitorApi, including unpublished deliveries.
 */
@Service
public class MonitorOverview {
  public record Filter(
      LocalDate day, String org, List<String> systems, String phase, String scope) {}

  public record Finding(
      String scope,
      int revision,
      String phase,
      String org,
      String system,
      String name,
      String key,
      String cause) {}

  public record Result(
      LocalDate day,
      int scopes,
      int frames,
      int days,
      int ends,
      List<Finding> findings,
      Map<UUID, Integer> versions) {
    public Result(
        LocalDate day, int scopes, int frames, int days, int ends, List<Finding> findings) {
      this(day, scopes, frames, days, ends, findings, Map.of());
    }
  }

  // One snapshot for coverage, exact counts and the bounded list. Pick the revision BEFORE
  // filtering: a corrected END-only delivery must not resurrect an earlier DAY incident.
  private static final String OBSERVATIONS =
      """
      with latest as (
        select s.id, s.day, max(f.revision) revision
        from scope s join monitor_frame f on f.scope_id=s.id
        where s.day=coalesce(cast(:day as date),
           (select max(d.day) from scope d where exists
             (select 1 from monitor_frame m where m.scope_id=d.id and (:org='ALL' or m.org=:org))))
        and (:scope='' or left(s.id::text,8)=:scope)
        group by s.id,s.day
      ), visible as (
        select f.* from latest l join monitor_frame f on f.scope_id=l.id and f.revision=l.revision
        where (:org='ALL' or f.org=:org) and f.system_code in (:systems)
          and (:phase='' or f.phase=:phase)
      ), hits as (
        select i.* from visible f join monitor_incident i
          using(scope_id,revision,org,phase,system_code)
      )
      """;

  private static final String QUERY =
      OBSERVATIONS
          + """
, totals as (
  select (select max(day) from latest) as day, (select count(*) from latest) as scopes,
    (select count(*) from visible) as frames,
    (select jsonb_object_agg(scope_id::text,revision)
     from (select distinct scope_id,revision from visible) authorized) as versions,
    count(*) filter (where phase='DAY') as days, count(*) filter (where phase='END') as ends
  from hits
)
select t.*,left(i.scope_id::text,8) as scope,i.revision,i.phase,i.org,i.system_code,
  i.evidence #>> '{fault,name}' as name,
  case when :details then i.evidence #>> '{fault,key}' end as business_key,
  case when :causes and i.state='COMPLETED' then i.analysis->>'cause' end as cause
from totals t left join hits i on true
order by i.phase,i.org,i.system_code,i.scope_id,i.finding_key limit 12
""";

  public record SystemStatus(
      String system, int frames, int daytime, int closing, String scope, String phase) {}

  public record Today(LocalDate day, String org, int scopes, List<SystemStatus> systems) {}

  // The welcome card needs all counts (not just the first 12 findings) and a
  // landing point for the latest affected exercise, never the underlying evidence.
  private static final String SUMMARY =
      OBSERVATIONS
          + """
          , coverage as (
            select system_code,count(*) frames from visible group by system_code
          ), alerts as (
            select distinct on (h.system_code) h.system_code,h.scope_id,h.phase,
              count(*) filter(where h.phase='DAY') over(partition by h.system_code) daytime,
              count(*) filter(where h.phase='END') over(partition by h.system_code) closing
            from hits h join scope s on s.id=h.scope_id
            order by h.system_code,s.updated_at desc,h.scope_id,h.phase
          )
          select c.system_code,c.frames,a.daytime,a.closing,a.scope_id,a.phase,
            (select count(*) from latest) scopes
          from coverage c left join alerts a using(system_code) order by c.system_code
          """;

  public Today summary(LocalDate day) {
    String org = access.monitorOrg();
    var params =
        new MapSqlParameterSource()
            .addValue("org", org)
            .addValue("day", day)
            .addValue("phase", "")
            .addValue("scope", "")
            .addValue("systems", List.of("CORE", "LOAN", "GL"));
    return db.query(
        SUMMARY,
        params,
        rs -> {
          int scopes = 0;
          var rows = new ArrayList<SystemStatus>();
          while (rs.next()) {
            scopes = rs.getInt("scopes");
            rows.add(
                new SystemStatus(
                    rs.getString("system_code"),
                    rs.getInt("frames"),
                    rs.getInt("daytime"),
                    rs.getInt("closing"),
                    rs.getString("scope_id"),
                    rs.getString("phase")));
          }
          return new Today(day, org, scopes, List.copyOf(rows));
        });
  }

  private final NamedParameterJdbcTemplate db;
  private final Access access;

  public MonitorOverview(NamedParameterJdbcTemplate db, Access access) {
    this.db = db;
    this.access = access;
  }

  public Result read(Filter filter, boolean causes) {
    String allowed = access.monitorOrg();
    if (!allowed.equals("ALL") && !allowed.equals(filter.org())) throw Problem.denied();
    boolean details = !access.user().equals("U-SOURCE");
    var params =
        new MapSqlParameterSource()
            .addValue("day", filter.day())
            .addValue("org", filter.org())
            .addValue("systems", filter.systems())
            .addValue("phase", filter.phase())
            .addValue("scope", filter.scope())
            .addValue("details", details)
            .addValue("causes", details && causes);
    return db.query(
        QUERY,
        params,
        rs -> {
          if (!rs.next()) throw new IllegalStateException("缺少监测统计行");
          var day = rs.getObject("day", LocalDate.class);
          int scopes = rs.getInt("scopes"),
              frames = rs.getInt("frames"),
              days = rs.getInt("days"),
              ends = rs.getInt("ends");
          var versions = new LinkedHashMap<UUID, Integer>();
          var raw = rs.getString("versions");
          if (raw != null)
            com.ledgerpilot.common.Json.parse(raw)
                .fields()
                .forEachRemaining(
                    e -> versions.put(UUID.fromString(e.getKey()), e.getValue().asInt()));
          var rows = new ArrayList<Finding>();
          do {
            if (rs.getString("scope") != null)
              rows.add(
                  new Finding(
                      rs.getString("scope"),
                      rs.getInt("revision"),
                      rs.getString("phase"),
                      rs.getString("org"),
                      rs.getString("system_code"),
                      rs.getString("name"),
                      rs.getString("business_key"),
                      rs.getString("cause")));
          } while (rs.next());
          return new Result(
              day, scopes, frames, days, ends, List.copyOf(rows), Map.copyOf(versions));
        });
  }
}
