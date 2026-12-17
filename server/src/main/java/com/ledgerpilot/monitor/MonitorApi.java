package com.ledgerpilot.monitor;

import com.ledgerpilot.common.*;
import com.ledgerpilot.security.Access;
import java.time.LocalDate;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/monitor/business")
public class MonitorApi {
  private final Access auth;
  private final MonitorStore store;
  private final JdbcTemplate db;

  private final MonitorOverview overview;

  public MonitorApi(Access auth, MonitorStore store, JdbcTemplate db, MonitorOverview overview) {
    this.overview = overview;
    this.auth = auth;
    this.store = store;
    this.db = db;
  }

  @GetMapping("/today")
  public MonitorOverview.Today today() {
    return overview.summary(LocalDate.now(java.time.ZoneId.of("Asia/Shanghai")));
  }

  @GetMapping
  public Object list(@RequestParam(required = false) LocalDate day) {
    var org = auth.monitorOrg();
    return db.queryForList(
        """
select s.id,s.day,s.state,max(f.revision) as version,s.current_revision as published,s.updated_at,
  (select count(*) from monitor_incident i where i.scope_id=s.id and (i.org=? or ?='ALL')
   and i.revision=(select max(f2.revision) from monitor_frame f2 where f2.scope_id=s.id)) as alerts
from scope s join monitor_frame f on f.scope_id=s.id where (?::date is null or s.day=?)
group by s.id order by s.updated_at desc,s.id limit 100
""",
        org,
        org,
        day,
        day);
  }

  @GetMapping("/{id}/{rev}")
  public Object details(@PathVariable UUID id, @PathVariable int rev) {
    var org = auth.monitorOrg();
    var frames = store.frames(id, rev, org);
    if (frames.isEmpty()) throw Problem.missing();
    var out = new LinkedHashMap<String, Object>();
    out.put("frames", frames);
    if (!auth.user().equals("U-SOURCE")) out.put("incidents", store.issues(id, rev, org));
    else
      out.put(
          "incidents",
          store.issues(id, rev, org).stream()
              .map(
                  m -> {
                    var e = (com.fasterxml.jackson.databind.JsonNode) m.get("evidence");
                    return Map.of(
                        "id",
                        m.get("id"),
                        "state",
                        "RESTRICTED",
                        "evidence",
                        Map.of(
                            "org",
                            e.path("org"),
                            "system",
                            e.path("system"),
                            "phase",
                            e.path("phase"),
                            "fault",
                            Map.of("name", e.path("fault").path("name"))));
                  })
              .toList());
    if (auth.canReadDetail())
      out.put(
          "run",
          db
              .queryForList(
                  "select id from recon_run where scope_id=? and revision=?", UUID.class, id, rev)
              .stream()
              .findFirst()
              .orElse(null));
    return out;
  }

  record Ask(String question) {}

  @PostMapping("/{id}/{rev}/{incident}/ask")
  public Object ask(
      @PathVariable UUID id,
      @PathVariable int rev,
      @PathVariable UUID incident,
      @RequestBody Ask request) {
    auth.detail();
    var actor = auth.user();
    var epoch = auth.epoch();
    var item =
        store.issues(id, rev, auth.monitorOrg()).stream()
            .filter(m -> incident.equals(m.get("id")))
            .findFirst()
            .orElseThrow(Problem::missing);
    var answer = store.follow(item, request.question());
    if (!auth.current(actor, epoch)) throw Problem.denied();
    return answer;
  }
}
