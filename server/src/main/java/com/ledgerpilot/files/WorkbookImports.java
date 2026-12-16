package com.ledgerpilot.files;

import static com.ledgerpilot.files.WorkbookData.*;

import com.ledgerpilot.common.Documents;
import com.ledgerpilot.common.Problem;
import com.ledgerpilot.security.Access;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** §5.10. Resolve owner-scoped workbook operations and keep the uploaded bytes intact. */
@Service
public class WorkbookImports {
  public record Query(
      UUID assetId,
      Integer sheet,
      String operation,
      String field,
      String filterField,
      String equalsValue) {}

  private final Documents docs;
  private final Access access;
  private final AssetStore assets;
  private final WorkbookStore store;
  private final JdbcTemplate db;

  WorkbookImports(
      Documents docs, Access access, AssetStore assets, WorkbookStore store, JdbcTemplate db) {
    this.docs = docs;
    this.access = access;
    this.assets = assets;
    this.store = store;
    this.db = db;
  }

  static boolean isWorkbook(String name) {
    return name.toLowerCase(Locale.ROOT).endsWith(".xlsx");
  }

  List<Sheet> inspect(byte[] bytes) {
    return WorkbookParser.parse(
        bytes,
        (name, signature) ->
            store.profile(Access.org(access.user()), name, signature).orElse(null));
  }

  @Transactional
  public Map<String, Object> upload(String name, byte[] bytes, List<Sheet> parsed) {
    var ref = assets.put(bytes);
    // Object storage is outside the DB transaction. Register compensating cleanup if the DB rolls
    // back.
    org.springframework.transaction.support.TransactionSynchronizationManager
        .registerSynchronization(
            new org.springframework.transaction.support.TransactionSynchronization() {
              @Override
              public void afterCompletion(int status) {
                if (status != STATUS_COMMITTED) assets.queueAfterRollback(ref.objectKey());
              }
            });
    var item =
        docs.create(
            "FILE",
            access.user(),
            "SELF",
            "PARSED",
            name,
            Map.of("objectKey", ref.objectKey(), "digest", ref.digest(), "workbook", true),
            1);
    parsed.forEach(sheet -> store.replace(item.id(), sheet));
    return preview(item, null, 0, 10);
  }

  Map<String, Object> preview(Documents.Item item, Integer sheet, int offset, int limit) {
    var sheets = store.summaries(item.id());
    Integer defaultSheet =
        sheets.stream()
            .filter(WorkbookStore.Summary::tabular)
            .findFirst()
            .or(() -> sheets.stream().filter(WorkbookStore.Summary::usable).findFirst())
            .map(WorkbookStore.Summary::number)
            .orElse(null);
    if (sheet == null) sheet = defaultSheet;
    var result = new LinkedHashMap<String, Object>();
    result.put("id", item.id());
    result.put("title", item.title());
    result.put("sheets", sheets);
    result.put("sheet", sheet);
    if (sheet == null) {
      result.put("columns", List.of());
      result.put("count", 0);
      result.put("sample", List.of());
      result.put("sourceRows", List.of());
      return result;
    }
    var selected = store.summary(item.id(), sheet);
    var rows = store.rows(item.id(), sheet, offset, limit, null);
    result.put("columns", selected.columns().stream().map(Column::name).toList());
    result.put("count", selected.count());
    result.put("sample", rows.stream().map(Row::display).toList());
    result.put("sourceRows", rows.stream().map(Row::sourceRow).toList());
    return result;
  }

  Reader.Table table(Documents.Item item, Integer sheet) {
    int index =
        sheet == null
            ? store.summaries(item.id()).stream()
                .filter(WorkbookStore.Summary::tabular)
                .findFirst()
                .map(WorkbookStore.Summary::number)
                .orElseThrow(() -> Problem.invalid("该文件没有可用于比对的业务表"))
            : sheet;
    var s = store.summary(item.id(), index);
    if (!s.tabular()) throw Problem.invalid("请选择已识别的业务表");
    return new Reader.Table(
        s.columns().stream().map(Column::name).toList(),
        store.rows(item.id(), index, 0, s.count(), null).stream().map(Row::display).toList());
  }

  public Map<String, Object> query(Query q) {
    access.detail();
    if (q.assetId == null || q.sheet == null || q.operation == null)
      throw Problem.invalid("请选择文件和工作表");
    var item = docs.own("FILE", q.assetId, access.user());
    var sheet = store.summary(item.id(), q.sheet);
    if (!sheet.tabular()) throw Problem.invalid("该工作表尚未形成可查询的业务表");
    if ((q.filterField == null) != (q.equalsValue == null)) throw Problem.invalid("筛选需要同时指定字段和匹配值");
    WorkbookStore.Filter filter =
        q.filterField == null
            ? null
            : new WorkbookStore.Filter(position(sheet, q.filterField), q.equalsValue);
    var result = new LinkedHashMap<String, Object>();
    result.put("title", item.title());
    result.put("sheetName", sheet.name());
    result.put("operation", q.operation);
    result.put("count", store.count(item.id(), q.sheet, filter));
    result.put("partial", "PARTIAL".equals(sheet.state()));
    switch (q.operation) {
      case "COUNT" -> {}
      case "LIST" ->
          result.put(
              "rows",
              store.rows(item.id(), q.sheet, 0, 5, filter).stream()
                  .map(r -> Map.of("sourceRow", r.sourceRow(), "values", r.display()))
                  .toList());
      case "SUM" -> result.putAll(store.sum(item.id(), q.sheet, position(sheet, q.field), filter));
      default -> throw Problem.invalid("只支持计数、汇总和查看明细");
    }
    if (!access.current(access.user(), access.epoch())) throw Problem.denied();
    return result;
  }

  static int position(WorkbookStore.Summary sheet, String key) {
    for (int pos = 0; pos < sheet.columns().size(); pos++) {
      var c = sheet.columns().get(pos);
      if (key != null
          && (c.name().equalsIgnoreCase(key) || c.key().equals(WorkbookHeaders.canonical(key))))
        return pos;
    }
    throw Problem.invalid("指定字段不在该工作表的表头中");
  }

  @Transactional
  public void deleteRows(UUID id) {
    db.update("delete from workbook_sheet where asset_id=?", id);
  }

  byte[] original(Documents.Item item) {
    return assets.read(
        new AssetStore.Reference(
            item.body().path("objectKey").asText(), item.body().path("digest").asText()));
  }
}
