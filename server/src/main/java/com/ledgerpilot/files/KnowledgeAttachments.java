package com.ledgerpilot.files;

import com.ledgerpilot.common.Problem;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** §5.8. Stage extracted originals until the document version is saved. */
@Service
public class KnowledgeAttachments {
  public record Download(String name, byte[] content) {}

  private final AssetStore assets;
  private final JdbcTemplate db;

  KnowledgeAttachments(AssetStore assets, JdbcTemplate db) {
    this.assets = assets;
    this.db = db;
  }

  UUID stage(String owner, String name, byte[] bytes) {
    var ref = assets.put(bytes);
    UUID upload = UUID.randomUUID();
    try {
      db.update(
          """
insert into knowledge_attachment(id,owner,name,bytes,object_key,digest) values(?,?,?,?,?,?)
""",
          upload,
          owner,
          name,
          bytes.length,
          ref.objectKey(),
          ref.digest());
      return upload;
    } catch (RuntimeException failure) {
      assets.queue(ref.objectKey());
      throw failure;
    }
  }

  public void bind(UUID id, String owner, UUID version) {
    if (db.update(
            """
            update knowledge_attachment set version_id=?
            where id=? and owner=? and version_id is null and expires_at>now()
            """,
            version,
            id,
            owner)
        != 1) throw Problem.invalid("上传的原件已过期或不可用，请重新提取");
  }

  public Download download(UUID version) {
    return db
        .query(
            """
            select name,object_key,digest from knowledge_attachment where version_id=?
            """,
            (row, n) ->
                new Download(
                    row.getString(1),
                    assets.read(new AssetStore.Reference(row.getString(2), row.getString(3)))),
            version)
        .stream()
        .findFirst()
        .orElseThrow(Problem::missing);
  }

  @Scheduled(fixedDelay = 60000)
  @Transactional
  public void expireStaged() {
    db.update(
        """
        with expired as (
          delete from knowledge_attachment where version_id is null and expires_at<=now()
          returning object_key
        )
        insert into file_erasure(object_key) select object_key from expired on conflict do nothing
        """);
  }
}
