package com.ledgerpilot.ingestion;

import com.fasterxml.jackson.databind.node.*;
import com.ledgerpilot.common.Json;
import java.io.*;
import java.nio.file.*;
import java.sql.*;
import java.util.*;
import org.apache.commons.csv.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@org.springframework.context.annotation.Profile("worker")
@Component
final class PacketSource {
  private final String reader;
  private final Path inbox = Path.of(".runtime/inbox");
  private int failures;
  private long reopenAt;

  PacketSource(@Value("${LP_READER}") String reader) {
    this.reader = reader;
  }

  // §5.1.3 One read-only connection, bounded source reads, circuit open after three failures.
  interface Read<T> {
    T apply(Connection con) throws SQLException;
  }

  private <T> T read(Read<T> work) throws SQLException {
    if (System.currentTimeMillis() < reopenAt) throw new SQLException("停采保护");
    String url = "jdbc:postgresql://127.0.0.1:18743/sim_source?connectTimeout=5&socketTimeout=6";
    try (var con = DriverManager.getConnection(url, "lp_reader", reader)) {
      con.setReadOnly(true);
      con.setAutoCommit(false);
      var result = work.apply(con);
      con.commit();
      failures = 0;
      return result;
    } catch (SQLException ex) {
      if (++failures >= 3) reopenAt = System.currentTimeMillis() + 300_000;
      throw ex;
    }
  }

  List<CollectionQueue.Change> changes(long after) throws SQLException {
    return read(
        con -> {
          try (var stmt =
              con.prepareStatement(
                  "select seq,scope from sealed_change where seq>? order by seq limit 1000")) {
            stmt.setQueryTimeout(5);
            stmt.setLong(1, after);
            var page = new ArrayList<CollectionQueue.Change>();
            try (var rows = stmt.executeQuery()) {
              while (rows.next())
                page.add(
                    new CollectionQueue.Change(rows.getLong(1), rows.getObject(2, UUID.class)));
            }
            return page;
          }
        });
  }

  List<Packet> database(List<UUID> ids) throws SQLException {
    if (ids.isEmpty()) return List.of();
    return read(
        con -> {
          var items = new ArrayList<Packet>();
          try (var stmt =
              con.prepareStatement(
                  "select packet::text from sealed_packet where scope=any(?) order by"
                      + " scope,revision")) {
            stmt.setArray(1, con.createArrayOf("uuid", ids.toArray()));
            stmt.setFetchSize(1000);
            stmt.setQueryTimeout(5);
            try (var rs = stmt.executeQuery()) {
              while (rs.next()) items.add(Json.read(rs.getString(1), Packet.class));
            }
          }
          return items;
        });
  }

  String fileStamp(UUID id) {
    Path dir = inbox.resolve(id.toString());
    if (!Files.isDirectory(dir, LinkOption.NOFOLLOW_LINKS)) return "MISSING";
    // An inexpensive change detector only. The actual bytes are always validated on ingest.
    try (var paths = Files.walk(dir, 2)) {
      var values = new StringBuilder();
      for (var p : paths.filter(x -> x.toString().matches(".*[.](csv|json)")).sorted().toList()) {
        var attr =
            Files.readAttributes(
                p, java.nio.file.attribute.BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        values.append(p).append(attr.size()).append(attr.lastModifiedTime()).append(attr.fileKey());
      }
      return Json.hash(values.toString());
    } catch (IOException | UncheckedIOException ex) {
      return "UNREADABLE";
    }
  }

  Optional<Packet> file(UUID scope, String system, String org, int revision) throws IOException {
    Path folder = inbox.resolve(scope.toString()).resolve(String.valueOf(revision));
    if (Files.isSymbolicLink(folder) || Files.isSymbolicLink(folder.getParent()))
      throw new IOException("不允许链接目录");
    String prefix = system.equals("ACC") ? org : system + "-" + org;
    var meta = folder.resolve(prefix + ".json");
    if (!Files.isRegularFile(meta, LinkOption.NOFOLLOW_LINKS)) return Optional.empty();
    if (Files.size(meta) > 65536
        || !(Json.parse(Files.readString(meta)) instanceof ObjectNode envelope))
      throw new IOException("清单格式不合法");
    Path file = folder.resolve(prefix + ".csv");
    if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS) || Files.size(file) > 20_971_520)
      throw new IOException("文件过大或不存在");
    byte[] content = Files.readAllBytes(file);
    if (!Json.hash(content).equals(envelope.path("digest").asText()))
      throw new IOException("载体摘要或大小异常");
    var rows = envelope.putObject("rows");
    var objects =
        switch (system) {
          case "CORE" -> List.of("events");
          case "GL" -> List.of("lines", "actual");
          default -> List.of("receives", "entries", "expected");
        };
    for (var name : objects) rows.putArray(name);
    var format = CSVFormat.DEFAULT.builder().setHeader().setSkipHeaderRecord(true).get();
    try (var parser =
        format.parse(
            new InputStreamReader(
                new ByteArrayInputStream(content), java.nio.charset.StandardCharsets.UTF_8))) {
      if (!parser.getHeaderNames().equals(List.of("object", "key", "record")))
        throw new IOException("列描述不符");
      for (var r : parser) {
        var obj = Json.parse(r.get("record"));
        if ("operations".equals(r.get("object")) && !rows.has("operations"))
          rows.putArray("operations");
        if (!rows.has(r.get("object")) || !obj.path("id").asText().equals(r.get("key")))
          throw new IOException("对象或主键不符");
        ((ArrayNode) rows.get(r.get("object"))).add(obj);
      }
    }
    Packet p = Json.read(envelope.toString(), Packet.class);
    if (!scope.equals(p.scope())
        || !system.equals(p.system())
        || !org.equals(p.org())
        || revision != p.revision()) throw new IOException("清单归属不符");
    return Optional.of(p);
  }
}
