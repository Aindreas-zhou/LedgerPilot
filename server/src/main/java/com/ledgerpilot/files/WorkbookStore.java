package com.ledgerpilot.files;

import static com.ledgerpilot.files.WorkbookData.*;

import com.fasterxml.jackson.core.type.TypeReference;
import com.ledgerpilot.common.Json;
import com.ledgerpilot.common.Problem;
import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** Stored rows keep typed values for queries and display values for preview or export. */
@Repository
class WorkbookStore {
  record Summary(
      int number,
      String name,
      String kind,
      String state,
      int headerRow,
      int headerLines,
      List<Column> columns,
      Map<String, String> metadata,
      List<Issue> issues,
      int skipped,
      int count) {
    boolean tabular() {
      return Set.of("TABLE", "REFERENCE", "DICTIONARY").contains(kind) && usable();
    }

    boolean usable() {
      return state.equals("READY") || state.equals("PARTIAL");
    }
  }

  record Filter(int position, String value) {}

  private final JdbcTemplate db;

  WorkbookStore(JdbcTemplate db) {
    this.db = db;
  }

  private Summary summary(ResultSet r, int n) throws SQLException {
    return new Summary(
        r.getInt("sheet_no"),
        r.getString("name"),
        r.getString("kind"),
        r.getString("state"),
        r.getInt("header_row"),
        r.getInt("header_lines"),
        convert(r.getString("columns"), new TypeReference<List<Column>>() {}),
        convert(r.getString("metadata"), new TypeReference<Map<String, String>>() {}),
        convert(r.getString("issues"), new TypeReference<List<Issue>>() {}),
        r.getInt("skipped"),
        r.getInt("row_count"));
  }

  private static <T> T convert(String json, TypeReference<T> type) {
    return Json.MAPPER.convertValue(Json.parse(json), type);
  }

  List<Summary> summaries(UUID asset) {
    return db.query(
        "select * from workbook_sheet where asset_id=? order by sheet_no", this::summary, asset);
  }

  Summary summary(UUID asset, int sheet) {
    return db
        .query(
            "select * from workbook_sheet where asset_id=? and sheet_no=?",
            this::summary,
            asset,
            sheet)
        .stream()
        .findFirst()
        .orElseThrow(Problem::missing);
  }

  void replace(UUID asset, Sheet sheet) {
    db.update("delete from workbook_sheet where asset_id=? and sheet_no=?", asset, sheet.number());
    db.update(
        """
insert into workbook_sheet(asset_id,sheet_no,name,kind,state,header_row,header_lines,columns,
  metadata,issues,row_count,skipped) values (?,?,?,?,?,?,?,?::jsonb,?::jsonb,?::jsonb,?,?)
""",
        asset,
        sheet.number(),
        sheet.name(),
        sheet.kind(),
        sheet.state(),
        sheet.headerRow(),
        sheet.headerLines(),
        Json.write(sheet.columns()),
        Json.write(sheet.metadata()),
        Json.write(sheet.issues()),
        sheet.rows().size(),
        sheet.skipped());
    db.batchUpdate(
        """
        insert into workbook_row(asset_id,sheet_no,source_row,cells,display)
        values(?,?,?,?::jsonb,?::jsonb)
        """,
        sheet.rows(),
        300,
        (stmt, row) -> {
          stmt.setObject(1, asset);
          stmt.setInt(2, sheet.number());
          stmt.setInt(3, row.sourceRow());
          stmt.setString(4, Json.write(row.cells()));
          stmt.setString(5, Json.write(row.display()));
        });
  }

  List<Row> rows(UUID asset, int sheet, int offset, int limit, Filter filter) {
    var args = new ArrayList<Object>(List.of(asset, sheet));
    String where = filter(args, filter);
    args.add(offset);
    args.add(limit);
    return db.query(
        """
        select source_row,cells,display from workbook_row where asset_id=? and sheet_no=?
        """
            + where
            + " order by source_row offset ? limit ?",
        (r, n) ->
            new Row(
                r.getInt(1),
                convert(r.getString(2), new TypeReference<List<Object>>() {}),
                convert(r.getString(3), new TypeReference<List<String>>() {})),
        args.toArray());
  }

  Long count(UUID asset, int sheet, Filter filter) {
    var args = new ArrayList<Object>(List.of(asset, sheet));
    return db.queryForObject(
        "select count(*) from workbook_row where asset_id=? and sheet_no=?" + filter(args, filter),
        Long.class,
        args.toArray());
  }

  Map<String, Object> sum(UUID asset, int sheet, int index, Filter filter) {
    var args = new ArrayList<Object>(List.of(index, asset, sheet));
    return db.query(
            """
select coalesce(sum(case when jsonb_typeof(v)='number' then (v::text)::numeric end),0),
       count(*) filter (where jsonb_typeof(v)='number'),
       count(*) filter (where v is not null and jsonb_typeof(v) not in ('number','null'))
from (select cells->? as v from workbook_row where asset_id=? and sheet_no=?
"""
                + filter(args, filter)
                + ") q",
            (row, n) -> {
              if (row.getLong(2) == 0 || row.getLong(3) != 0)
                throw Problem.invalid("该列不是统一的数字列，或没有可汇总的记录");
              BigDecimal value = row.getBigDecimal(1);
              return Map.<String, Object>of(
                  "value", value.stripTrailingZeros().toPlainString(), "numbers", row.getLong(2));
            },
            args.toArray())
        .getFirst();
  }

  private String filter(List<Object> args, Filter filter) {
    if (filter == null) return "";
    args.add(filter.position());
    args.add(filter.value());
    return " and display->>?=?";
  }

  Optional<Profile> profile(String org, String name, String signature) {
    return db
        .query(
            """
            select header_row,header_lines,aliases from workbook_template
            where org=? and sheet_name=? and signature=?
            """,
            (r, n) ->
                new Profile(
                    r.getInt(1),
                    r.getInt(2),
                    convert(r.getString(3), new TypeReference<Map<String, String>>() {})),
            org,
            name,
            signature)
        .stream()
        .findFirst();
  }

  void saveProfile(String org, String name, String signature, Profile profile, String reviewer) {
    db.update(
        """
insert into workbook_template(id,org,sheet_name,signature,header_row,header_lines,aliases,changed_by)
values(gen_random_uuid(),?,?,?,?,?,?::jsonb,?)
on conflict(org,sheet_name,signature) do update set
  header_row=excluded.header_row,header_lines=excluded.header_lines,aliases=excluded.aliases,
  changed_by=excluded.changed_by,updated_at=now()
""",
        org,
        name,
        signature,
        profile.headerRow(),
        profile.headerLines(),
        Json.write(profile.aliases()),
        reviewer);
  }
}
