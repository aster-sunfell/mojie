package com.mojie.conversation.repository.jdbc;

import com.mojie.common.repository.jdbc.JdbcAccess;
import javax.sql.DataSource;

public final class JdbcTitleJobRepository {
  private final JdbcAccess db;

  public JdbcTitleJobRepository(DataSource source) {
    db = new JdbcAccess(source);
  }

  public record Claim(String id, String userId, int attemptCount) {}
  public record Input(String titleSource, String content, String modelId, String providerId, long providerRevision) {}

  // The increasing attempt number fences a worker returning after its lease expired.
  public Claim claim() {
    return db.firstRecord(Claim.class, """
        WITH candidate AS (
          SELECT j.id,p.owner_id FROM tb_conversation_title_job j
          JOIN tb_conversation c ON c.id=j.conversation_id JOIN tb_project p ON p.id=c.project_id
          WHERE c.deleted_at IS NULL AND ((j.status='QUEUED' AND j.queued_at<=now())
             OR (j.status='RUNNING' AND j.started_at < now()-interval '2 minutes'))
          ORDER BY j.queued_at,j.id LIMIT 1 FOR UPDATE OF j SKIP LOCKED
        )
        UPDATE tb_conversation_title_job j SET status='RUNNING',started_at=now(),attempt_count=attempt_count+1
        FROM candidate WHERE j.id=candidate.id RETURNING j.id,candidate.owner_id AS user_id,j.attempt_count
        """);
  }

  public Input input(String id) {
    return db.firstRecord(Input.class, """
        SELECT c.title_source,m.content,j.model_id,j.config_snapshot->>'providerId' AS provider_id,
               (j.config_snapshot->>'providerRevision')::bigint AS provider_revision
        FROM tb_conversation_title_job j JOIN tb_conversation c ON c.id=j.conversation_id
        JOIN tb_conversation_message m ON m.id=j.source_message_id WHERE j.id=?::uuid AND c.deleted_at IS NULL
        """, id);
  }

  // Called inside a transaction. Always lock the attempt before applying its output.
  public void finish(Claim job, String title, String errorCode, String detail) {
    var row = db.first("""
        SELECT conversation_id FROM tb_conversation_title_job
        WHERE id=?::uuid AND status='RUNNING' AND attempt_count=? FOR UPDATE
        """, job.id(), job.attemptCount());
    if (row == null) return;
    String status = "SKIPPED";
    if (title != null) {
      int changed = db.update("""
          UPDATE tb_conversation SET title=?,title_source='AI',version=version+1,updated_at=now()
          WHERE id=?::uuid AND title_source='TEMPORARY' AND deleted_at IS NULL
          """, title, row.get("conversationId"));
      if (changed == 1) status = "SUCCEEDED";
    } else if (errorCode != null) {
      status = job.attemptCount() < 3 ? "QUEUED" : "FAILED";
    }
    db.update("""
        UPDATE tb_conversation_title_job SET status=?,error_code=?,error_detail=?,
          finished_at=CASE WHEN ?='QUEUED' THEN NULL ELSE now() END,
          queued_at=CASE WHEN ?='QUEUED' THEN now()+interval '15 seconds' ELSE queued_at END
        WHERE id=?::uuid
        """, status, errorCode, detail, status, status, job.id());
  }
}
