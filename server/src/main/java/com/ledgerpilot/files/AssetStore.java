package com.ledgerpilot.files;

import com.ledgerpilot.common.Json;
import com.ledgerpilot.common.Problem;
import io.minio.*;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.TimeUnit;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 5.10. Internal random object keys and server-side checksum validation. No public object URLs. */
@Service
public class AssetStore {
  record Reference(String objectKey, String digest) {}

  private static final String BUCKET = "ledgerpilot-personal";
  private final MinioClient store;
  private final JdbcTemplate db;
  private volatile boolean exists;

  AssetStore(JdbcTemplate db) throws IOException {
    this.db = db;
    var http =
        new okhttp3.OkHttpClient.Builder()
            .proxy(java.net.Proxy.NO_PROXY)
            .followRedirects(false)
            .connectTimeout(3, TimeUnit.SECONDS)
            .callTimeout(10, TimeUnit.SECONDS)
            .build();
    store =
        MinioClient.builder()
            .endpoint("http://127.0.0.1:18746")
            .region("us-east-1")
            .credentials("ledgerpilot", Files.readString(Path.of(".secrets/blob-key")).strip())
            .httpClient(http)
            .build();
  }

  private synchronized void ensureBucket() throws Exception {
    if (exists) return;
    if (!store.bucketExists(BucketExistsArgs.builder().bucket(BUCKET).build()))
      store.makeBucket(MakeBucketArgs.builder().bucket(BUCKET).build());
    exists = true;
  }

  Reference put(byte[] bytes) {
    String key = "inbox/" + UUID.randomUUID();
    try {
      ensureBucket();
      store.putObject(
          PutObjectArgs.builder().bucket(BUCKET).object(key).stream(
                  new ByteArrayInputStream(bytes), bytes.length, -1)
              .contentType("application/octet-stream")
              .build());
      return new Reference(key, Json.hash(bytes));
    } catch (Exception ex) {
      queue(key);
      throw unavailable(ex);
    }
  }

  byte[] read(Reference ref) {
    try (var stream =
        store.getObject(GetObjectArgs.builder().bucket(BUCKET).object(ref.objectKey()).build())) {
      byte[] bytes = stream.readNBytes(20 * 1024 * 1024 + 1);
      if (!Json.hash(bytes).equals(ref.digest()))
        throw new Problem(409, "CONTENT_MISMATCH", "原件摘要不一致，请重新上传");
      return bytes;
    } catch (Problem p) {
      throw p;
    } catch (Exception ex) {
      throw unavailable(ex);
    }
  }

  private Problem unavailable(Exception e) {
    org.slf4j.LoggerFactory.getLogger(getClass())
        .warn("asset service error: {}", e.getClass().getSimpleName());
    return new Problem(503, "DEPENDENCY_UNAVAILABLE", "文件存储暂不可用，请稍后再试");
  }

  void queue(String key) {
    db.update("insert into file_erasure(object_key) values(?) on conflict do nothing", key);
  }

  @Transactional(propagation = org.springframework.transaction.annotation.Propagation.REQUIRES_NEW)
  public void queueAfterRollback(String key) {
    queue(key);
  }

  @Scheduled(fixedDelay = 60000)
  @Transactional
  public void expire() {
    db.update(
        """
with expired as (select id,body->>'objectKey' as k from resource
   where kind='FILE' and expires_at<=now() and state<>'DELETED' for update),
removed as (update resource r set body='{}',title='已过期',state='DELETED',rev=rev+1
   from expired e where e.id=r.id returning e.k)
insert into file_erasure(object_key) select k from removed where k is not null on conflict do nothing
""");
    db.update(
        """
        delete from workbook_sheet w using resource r where r.id=w.asset_id and r.kind='FILE'
          and (r.state='DELETED' or r.expires_at<=now())
        """);
  }

  @Scheduled(fixedDelay = 15000)
  public void erase() {
    var keys =
        db.queryForList(
            "select object_key from file_erasure order by queued_at limit 20", String.class);
    for (var key : keys) {
      try {
        store.removeObject(RemoveObjectArgs.builder().bucket(BUCKET).object(key).build());
        db.update("delete from file_erasure where object_key=?", key);
      } catch (Exception e) {
        org.slf4j.LoggerFactory.getLogger(getClass())
            .warn("file removal deferred: {}", e.getClass().getSimpleName());
        return;
      }
    }
  }
}
