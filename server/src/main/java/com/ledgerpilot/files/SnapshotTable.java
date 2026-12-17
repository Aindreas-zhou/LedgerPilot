package com.ledgerpilot.files;

import com.fasterxml.jackson.databind.JsonNode;
import com.ledgerpilot.common.Json;
import com.ledgerpilot.common.Problem;
import com.ledgerpilot.query.BusinessApi;
import java.util.*;
import org.springframework.stereotype.Service;

/**
 * 5.10. Compare only a user-selected projection of a permitted snapshot, never an upload to the
 * ledger.
 */
@Service
final class SnapshotTable {
  private final BusinessApi api;

  SnapshotTable(BusinessApi api) {
    this.api = api;
  }

  Reader.Table project(UUID snapshot, String object, List<String> columns) {
    if (snapshot == null
        || object == null
        || !Set.of("CORE", "LOAN", "ACC", "GL", "RECEIVE").contains(object))
      throw Problem.invalid("请选择已发布快照与对象");
    var raw = api.exportRows(new BusinessApi.Query(snapshot, null, object, null, null));
    JsonNode rows = Json.MAPPER.valueToTree(raw);
    if (rows.size() > 10000) throw Problem.invalid("快照明细数量超限，请缩小范围");
    List<List<String>> values = new ArrayList<>();
    for (var row : rows) {
      var record = new ArrayList<String>();
      for (var key : columns) {
        JsonNode v = row.has(key) ? row.path(key) : row.path("bucket").path(key);
        if (v.isMissingNode() || v.isContainerNode()) throw Problem.invalid("快照没有可比标量列 " + key);
        record.add(v.asText(""));
      }
      values.add(record);
    }
    return new Reader.Table(columns, values);
  }
}
