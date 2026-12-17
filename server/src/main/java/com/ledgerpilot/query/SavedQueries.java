package com.ledgerpilot.query;

import com.ledgerpilot.common.Documents;
import com.ledgerpilot.common.Problem;
import com.ledgerpilot.security.Access;
import java.util.*;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/queries/favorites")
class SavedQueries {
  private final Documents docs;
  private final Access access;

  SavedQueries(Documents docs, Access access) {
    this.docs = docs;
    this.access = access;
  }

  record Definition(String title, String objectCode, String org, String key, RowFilter filter) {}

  @GetMapping
  Object list() {
    access.detail();
    return docs.list("QUERY", access.user()).stream()
        .filter(i -> i.body().path("epoch").asLong() == access.epoch())
        .toList();
  }

  @PostMapping
  Object save(@RequestBody Definition input) {
    access.detail();
    access.orgScope(input.org());
    if (input.objectCode() == null
        || !Set.of("CORE", "LOAN", "ACC", "GL", "RECEIVE").contains(input.objectCode())
        || !Set.of("SZ", "GZ", "ALL").contains(input.org())
        || input.key() != null && input.key().length() > 128) throw Problem.invalid("查询对象或范围不合法");
    return docs.create(
        "QUERY",
        access.user(),
        "SELF",
        "ACTIVE",
        input.title(),
        Map.of("plan", input, "epoch", access.epoch()),
        0);
  }

  @DeleteMapping("/{id}")
  void delete(@PathVariable UUID id) {
    access.detail();
    docs.delete(docs.own("QUERY", id, access.user()), access.user());
  }
}
