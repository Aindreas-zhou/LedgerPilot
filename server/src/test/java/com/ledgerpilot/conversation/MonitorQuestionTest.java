package com.ledgerpilot.conversation;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.ledgerpilot.common.Json;
import com.ledgerpilot.common.Problem;
import com.ledgerpilot.monitor.MonitorOverview;
import com.ledgerpilot.monitor.MonitorOverview.*;
import com.ledgerpilot.security.Access;
import java.time.LocalDate;
import java.util.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;

class MonitorQuestionTest {
  private static final LocalDate DAY = LocalDate.of(2026, 12, 17);

  @Test
  void routeMonitoringAndReconciliationSeparately() {
    var diff = List.of(BusinessIntent.DIFFERENCES);
    var mon = List.of(BusinessIntent.MONITOR);
    for (String q : List.of("今天业务系统有异常吗", "今天有异常吗？", "贷款系统运行怎么样", "日间有告警吗")) {
      assertEquals(mon, MonitorQuestion.route(q, "DIFFERENCES", diff));
      assertEquals(mon, BusinessIntent.offlinePlan(q, true));
    }
    assertEquals(mon, MonitorQuestion.route("日终呢？", "MONITOR", diff));
    assertEquals(diff, MonitorQuestion.route("今天业务系统对账有差异吗", "MONITOR", diff));
    assertFalse(MonitorQuestion.direct("如果业务系统有异常，按制度应该怎么处理？"));
    assertFalse(MonitorQuestion.direct("当前快照有哪些异常"));
    assertEquals(
        List.of("GL"), MonitorQuestion.filter("贷款合同 LC000041 另查总账异常", "ALL", null).systems());
  }

  @Test
  void reconciliationDoesNotNarrowMonitoringHours() {
    var all = MonitorQuestion.filter("贷款系统有哪些运行异常？核对同版日终账务差异", "ALL", null);
    assertEquals("", all.phase());
    assertEquals(List.of("LOAN"), all.systems());
    assertEquals("DAY", MonitorQuestion.filter("日间告警与日终对账", "ALL", null).phase());
    assertEquals("END", MonitorQuestion.filter("日终告警与日终对账", "ALL", null).phase());
  }

  @Test
  void followUpKeepsDayBranchAndChangesPhase() {
    var first = MonitorQuestion.filter("2026-12-17 深圳日间总账运行怎么样", "ALL", null);
    var next = MonitorQuestion.filter("日终呢", "ALL", Json.parse(Json.write(first)));
    assertEquals(new Filter(DAY, "SZ", List.of("GL"), "END", ""), next);
    assertEquals("GZ", MonitorQuestion.filter("广州呢", "ALL", Json.parse(Json.write(next))).org());
    assertEquals("2026-12-17", next.day().toString());
    assertTrue(
        MonitorQuestion.format(first, new Result(null, 0, 0, 0, 0, List.of()), false)
            .contains("无法判断"));
  }

  @Test
  void branchCannotQueryAnotherOrg() {
    var auth = mock(Access.class);
    when(auth.monitorOrg()).thenReturn("SZ");
    var db = mock(NamedParameterJdbcTemplate.class);
    var monitor = new MonitorOverview(db, auth);
    assertThrows(
        Problem.class, () -> monitor.read(MonitorQuestion.filter("看广州", "SZ", null), false));
    verifyNoInteractions(db);
  }

  // Only ephemeral tables on a single connection. No simulation or conversation is created.
  @Test
  @EnabledIfEnvironmentVariable(named = "LP_DB", matches = ".+")
  void latestObservedVersionEvenWithoutPublishedRun() {
    var ds =
        new SingleConnectionDataSource(
            "jdbc:postgresql://127.0.0.1:18742/ledgerpilot",
            "lp_app",
            System.getenv("LP_DB"),
            true);
    try {
      var sql = new JdbcTemplate(ds);
      sql.execute("set search_path=pg_temp,pg_catalog");
      sql.execute(
          "create temporary table scope(id uuid primary key,day date,current_revision int,state"
              + " text,updated_at timestamp default now())");
      sql.execute(
          "create temporary table monitor_frame(scope_id uuid,revision int,org text,phase"
              + " text,system_code text)");
      sql.execute(
          "create temporary table monitor_incident(scope_id uuid,revision int,org text,phase"
              + " text,system_code text,finding_key text,evidence jsonb,state text,analysis"
              + " jsonb)");
      sql.execute(
          "insert into scope(id,day) select md5(n::text)::uuid,d::date from (values"
              + " (1,'2026-12-17'),(2,'2026-12-17'),(3,'2026-12-15')) t(n,d)");
      sql.execute(
          "insert into monitor_frame select md5(n::text)::uuid,rev,org,phase,sys from (values"
              + " (1,1,'SZ','DAY','GL'),(1,2,'SZ','END','GL'),(2,1,'GZ','DAY','CORE'),(3,1,'SZ','DAY','GL'))"
              + " t(n,rev,org,phase,sys)");
      sql.execute(
          "insert into monitor_incident select *,"
              + " 'K',jsonb_build_object('fault',jsonb_build_object('name','告警','key','GZ-T1')),'COMPLETED',jsonb_build_object('cause','原因')"
              + " from monitor_frame where revision=1");
      var auth = mock(Access.class);
      when(auth.monitorOrg()).thenReturn("ALL");
      when(auth.user()).thenReturn("U-HQ-INV");
      var tool = new MonitorOverview(new NamedParameterJdbcTemplate(ds), auth);
      var result = tool.read(MonitorQuestion.filter("业务系统", "ALL", null), true);
      assertEquals(DAY, result.day());
      var sz = sql.queryForObject("select md5('1')::uuid", UUID.class);
      var gz = sql.queryForObject("select md5('2')::uuid", UUID.class);
      assertEquals(Map.of(sz, 2, gz, 1), result.versions());
      sql.execute(
          "create temporary table recon_run(id uuid,scope_id uuid,revision int,snapshot"
              + " jsonb,report jsonb,comparison jsonb,published_at timestamptz)");
      sql.execute("insert into recon_run(scope_id,revision) values(md5('1')::uuid,1)");
      assertTrue(new com.ledgerpilot.query.RunStore(sql).observed(result.versions()).isEmpty());
      var summary = tool.summary(DAY);
      assertEquals(2, summary.scopes());
      assertEquals(1, summary.systems().stream().mapToInt(SystemStatus::daytime).sum());
      assertEquals(
          gz.toString(),
          summary.systems().stream()
              .filter(r -> r.daytime() > 0)
              .findFirst()
              .orElseThrow()
              .scope());
      assertTrue(tool.summary(DAY.minusDays(1)).systems().isEmpty());
      when(auth.monitorOrg()).thenReturn("SZ");
      assertEquals(
          Map.of(sz, 2), tool.read(MonitorQuestion.filter("深圳", "SZ", null), true).versions());
      var branch = tool.summary(DAY);
      assertEquals(1, branch.systems().size());
      assertEquals(0, branch.systems().getFirst().daytime());
      when(auth.monitorOrg()).thenReturn("ALL");
      assertEquals(2, result.scopes());
      assertEquals(1, result.days());
      assertEquals(0, result.ends());
      assertEquals("原因", result.findings().getFirst().cause());
      assertEquals(
          0, tool.read(MonitorQuestion.filter("2026-12-16 监测", "ALL", null), false).frames());
      assertEquals(0, tool.read(MonitorQuestion.filter("深圳日间", "ALL", null), false).frames());
      assertEquals(0, tool.read(MonitorQuestion.filter("深圳", "ALL", null), true).days());
      when(auth.user()).thenReturn("U-SOURCE");
      var reduced =
          tool.read(MonitorQuestion.filter("2026-12-17 广州", "ALL", null), true)
              .findings()
              .getFirst();
      assertNull(reduced.key());
      assertNull(reduced.cause());
    } finally {
      ds.destroy();
    }
  }
}
