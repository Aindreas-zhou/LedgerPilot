package com.ledgerpilot.files;

import com.ledgerpilot.common.Problem;
import java.util.*;

/** §5.10 Duplicate keys are groups, not a Cartesian join. */
final class Compare {
  record Result(String key, String outcome, List<List<String>> left, List<List<String>> right) {}

  static List<Result> compare(Reader.Table left, Reader.Table right, String key) {
    if (!left.columns().equals(right.columns())) throw Problem.invalid("请统一两侧表头、顺序和金额单位");
    var a = index(left, key);
    var b = index(right, key);
    var all = new LinkedHashSet<>(a.keySet());
    all.addAll(b.keySet());
    var result = new ArrayList<Result>();
    for (String k : all) {
      var l = a.getOrDefault(k, List.of());
      var r = b.getOrDefault(k, List.of());
      String outcome;
      if (l.size() > 1 || r.size() > 1) outcome = "DUPLICATE";
      else if (l.isEmpty()) outcome = "ONLY_RIGHT";
      else if (r.isEmpty()) outcome = "ONLY_LEFT";
      else if (!l.equals(r)) outcome = "DIFFERENT";
      else continue;
      result.add(new Result(k, outcome, l, r));
    }
    return result;
  }

  private static Map<String, List<List<String>>> index(Reader.Table t, String key) {
    int pos = t.columns().indexOf(key);
    if (pos < 0) throw Problem.invalid("不存在该匹配键");
    var map = new LinkedHashMap<String, List<List<String>>>();
    for (var row : t.rows()) {
      if (row.get(pos).isBlank()) throw Problem.invalid("主键值为空，请先检查");
      map.computeIfAbsent(row.get(pos), x -> new ArrayList<>()).add(row);
    }
    return map;
  }
}
