package com.mojie.agent.repository.jdbc;

import com.mojie.agent.model.*;
import com.mojie.agent.repository.ReplyJobRepository;
import com.mojie.common.repository.jdbc.JdbcAccess;
import java.util.*;
import javax.sql.DataSource;

public final class JdbcReplyJobRepository implements ReplyJobRepository {
  private final JdbcAccess db;
  private final ReplyJobTiming timing;

  public JdbcReplyJobRepository(DataSource source) {
    this(source, ReplyJobTiming.DEFAULT);
  }

  public JdbcReplyJobRepository(DataSource source, ReplyJobTiming timing) {
    this.db = new JdbcAccess(source);
    this.timing = timing;
  }

  @Override
  public boolean lockProject(String projectId) {
    return db.first("SELECT id FROM tb_project WHERE id = ?::uuid FOR UPDATE", projectId) != null;
  }

  @Override
  public String activeSlot(String projectId) {
    Map<String, Object> p =
        db.first("SELECT active_reply_job_id FROM tb_project WHERE id = ?::uuid", projectId);
    return p == null || p.get("activeReplyJobId") == null
        ? null
        : p.get("activeReplyJobId").toString();
  }

  @Override
  public int occupySlot(String projectId, String replyJobId) {
    return db.update(
        "UPDATE tb_project SET active_reply_job_id = ?::uuid, updated_at = now() WHERE id = ?::uuid"
            + " AND active_reply_job_id IS NULL",
        replyJobId,
        projectId);
  }

  @Override
  public int releaseSlot(String projectId, String replyJobId) {
    return db.update(
        "UPDATE tb_project SET active_reply_job_id = NULL, updated_at = now() WHERE id = ?::uuid"
            + " AND active_reply_job_id = ?::uuid",
        projectId,
        replyJobId);
  }

  @Override
  public ReplyJobRecord lockReplyJob(String projectId, String replyJobId) {
    if (projectId != null)
      db.first(
          "SELECT c.id FROM tb_conversation c JOIN tb_conversation_reply_job r ON"
              + " r.conversation_id=c.id WHERE r.id=?::uuid FOR UPDATE OF c",
          replyJobId);
    Map<String, Object> r =
        db.first(
            "SELECT status, cancel_requested, job_deadline_at<=clock_timestamp() AS"
                + " deadline_reached, model_call_count, tool_call_count, tool_text_codepoints FROM"
                + " tb_conversation_reply_job WHERE id = ?::uuid AND (?::uuid IS NULL OR project_id"
                + " = ?::uuid) FOR UPDATE",
            replyJobId,
            projectId,
            projectId);
    return r == null
        ? null
        : new ReplyJobRecord(
            (String) r.get("status"),
            (Boolean) r.get("cancelRequested"),
            (Boolean) r.get("deadlineReached"),
            ((Number) r.get("modelCallCount")).intValue(),
            ((Number) r.get("toolCallCount")).intValue(),
            ((Number) r.get("toolTextCodepoints")).intValue());
  }

  @Override
  public int insertSnapshot(String hash, String kind, String content) {
    return db.update(
        "INSERT INTO tb_agent_prompt_snapshot(hash, kind, content) VALUES (?, ?, ?) ON CONFLICT"
            + " (hash) DO NOTHING",
        hash,
        kind,
        content);
  }

  @Override
  public ReplyClaim claim(UUID workerId) {
    // Called in a short transaction. No process owns a job until this lock is acquired.
    var row =
        db.first(
            """
SELECT j.id,j.project_id,j.owner_id AS user_id,
       j.config_snapshot->>'providerId' AS provider_id,
       coalesce((j.config_snapshot->>'providerRevision')::bigint,0) AS provider_revision,
       coalesce(a.attempt_no,0)+1 AS attempt_no,
       (SELECT coalesce(max(call_index),0) FROM tb_agent_model_call WHERE reply_job_id=j.id) AS call_offset
FROM tb_conversation_reply_job j LEFT JOIN tb_conversation_reply_attempt a ON a.id=j.current_attempt_id
WHERE j.status IN ('QUEUED','RETRY_WAIT') AND NOT j.cancel_requested
  AND j.next_attempt_at<=clock_timestamp() AND j.job_deadline_at>clock_timestamp()
ORDER BY j.next_attempt_at,j.queued_at,j.id LIMIT 1 FOR UPDATE OF j SKIP LOCKED
""");
    if (row == null) return null;
    String replyJobId = row.get("id").toString();
    UUID attempt = UUID.randomUUID();
    db.update(
        """
INSERT INTO tb_conversation_reply_attempt(id,job_id,attempt_no,worker_id,status,lease_expires_at)
VALUES (?,?::uuid,?,?,'RUNNING',clock_timestamp()+? * interval '1 millisecond')
""",
        attempt,
        replyJobId,
        row.get("attemptNo"),
        workerId,
        timing.leaseDuration().toMillis());
    db.update(
        """
UPDATE tb_conversation_reply_job SET status='RUNNING',started_at=coalesce(started_at,clock_timestamp()),
  current_attempt_id=?,model_call_count=0,tool_call_count=0,tool_text_codepoints=0,updated_at=now()
WHERE id=?::uuid
""",
        attempt,
        replyJobId);
    return new ReplyClaim(
        replyJobId,
        row.get("projectId").toString(),
        UUID.fromString(row.get("userId").toString()),
        attempt,
        ((Number) row.get("callOffset")).intValue(),
        row.get("providerId") == null ? null : UUID.fromString(row.get("providerId").toString()),
        ((Number) row.get("providerRevision")).longValue());
  }

  @Override
  public void fence(ReplyClaim claim) {
    // Match the project -> job lock order used by cancellation and publication.
    lockProject(claim.projectId());
    db.first("SELECT id FROM tb_conversation_reply_job WHERE id=?::uuid FOR UPDATE", claim.replyJobId());
    if (db.first(
            """
SELECT 1 FROM tb_conversation_reply_job j JOIN tb_conversation_reply_attempt a ON a.id=j.current_attempt_id
WHERE j.id=?::uuid AND j.status='RUNNING' AND a.id=? AND a.lease_expires_at>clock_timestamp()
""",
            claim.replyJobId(),
            claim.attemptId())
        == null)
      throw new java.util.concurrent.CancellationException("Reply attempt no longer owns the job");
  }

  @Override
  public boolean renew(ReplyClaim claim) {
    return db.update(
            """
UPDATE tb_conversation_reply_attempt a SET lease_expires_at=clock_timestamp()+? * interval '1 millisecond'
FROM tb_conversation_reply_job j WHERE j.id=?::uuid AND a.id=? AND j.current_attempt_id=a.id
  AND a.status='RUNNING' AND j.status='RUNNING' AND NOT j.cancel_requested
  AND j.job_deadline_at>clock_timestamp() AND a.lease_expires_at>clock_timestamp()
""",
            timing.leaseDuration().toMillis(),
            claim.replyJobId(),
            claim.attemptId())
        == 1;
  }

  @Override
  public void finishAttempt(String replyJobId, String status, String error) {
    db.update(
        """
UPDATE tb_conversation_reply_attempt a SET status=?,error_code=?,finished_at=clock_timestamp()
FROM tb_conversation_reply_job j WHERE j.id=?::uuid AND j.current_attempt_id=a.id AND a.status='RUNNING'
""",
        status,
        error,
        replyJobId);
  }

  @Override
  public boolean retryLater(String replyJobId, String code, long retryAfter) {
    // A tool step or assistant activity is already observable, even without a streamed delta.
    int changed =
        db.update(
            """
UPDATE tb_conversation_reply_job j SET status='RETRY_WAIT',updated_at=now(),
  next_attempt_at=retry.due_at
FROM tb_conversation_reply_attempt a
CROSS JOIN LATERAL (
  SELECT clock_timestamp()+greatest(make_interval(secs=>?), ? * interval '1 millisecond' * a.attempt_no) AS due_at
) retry
WHERE j.id=?::uuid AND a.id=j.current_attempt_id
  AND j.status='RUNNING' AND NOT j.cancel_requested AND a.attempt_no<3
  AND j.job_deadline_at>retry.due_at
  AND NOT EXISTS (SELECT FROM tb_agent_output WHERE reply_job_id=j.id AND text<>'')
  AND NOT EXISTS (SELECT FROM tb_agent_step WHERE reply_job_id=j.id)
  AND NOT EXISTS (SELECT FROM tb_agent_message m JOIN tb_agent_model_call c ON c.id=m.model_call_id
    WHERE m.reply_job_id=j.id AND m.role='ASSISTANT' AND c.phase='TASK')
""",
            retryAfter,
            timing.retryDelay().toMillis(),
            replyJobId);
    if (changed == 0) return false;
    finishAttempt(replyJobId, code.equals("LEASE_EXPIRED") ? "INTERRUPTED" : "FAILED", code);
    return true;
  }

  @Override
  public int cancelQueued(String replyJobId) {
    return updateTerminal(replyJobId, "CANCELLED", null, null, null);
  }

  @Override
  public int requestCancel(String replyJobId) {
    return db.update(
        "UPDATE tb_conversation_reply_job SET cancel_requested = true, updated_at = now() WHERE id"
            + " = ?::uuid",
        replyJobId);
  }

  @Override
  public List<ActiveReplyJob> overdue() {
    return db.records(
        ActiveReplyJob.class,
        """
SELECT j.project_id,j.id AS reply_job_id FROM tb_conversation_reply_job j
LEFT JOIN tb_conversation_reply_attempt a ON a.id=j.current_attempt_id
WHERE j.status IN ('QUEUED','RUNNING','RETRY_WAIT') AND
 (j.job_deadline_at<=clock_timestamp() OR (j.status='RUNNING' AND a.lease_expires_at<=clock_timestamp()))
ORDER BY j.job_deadline_at,j.id LIMIT 100
""");
  }

  @Override
  public boolean needsRecovery(String replyJobId) {
    // Serialize with the heartbeat before making an expiry decision.
    db.first(
        """
SELECT a.id FROM tb_conversation_reply_attempt a JOIN tb_conversation_reply_job j ON a.id=j.current_attempt_id
WHERE j.id=?::uuid FOR UPDATE OF a
""",
        replyJobId);
    return db.first(
            """
SELECT j.id FROM tb_conversation_reply_job j LEFT JOIN tb_conversation_reply_attempt a ON a.id=j.current_attempt_id
WHERE j.id=?::uuid AND j.status IN ('RUNNING','QUEUED','RETRY_WAIT') AND
  (j.job_deadline_at<=clock_timestamp() OR (j.status='RUNNING' AND a.lease_expires_at<=clock_timestamp()))
""",
            replyJobId)
        != null;
  }

  @Override
  public int updateTerminal(
      String replyJobId, String status, String analysis, String code, String detail) {
    int updated =
        db.update(
            "UPDATE tb_conversation_reply_job SET status = ?, cancel_requested = cancel_requested"
                + " OR (? = 'CANCELLED'), error_code = ?, error_detail = ?, finished_at = now(),"
                + " updated_at = now() WHERE id = ?::uuid AND status IN ('RETRY_WAIT', 'QUEUED',"
                + " 'RUNNING')",
            status,
            status,
            code,
            detail,
            replyJobId);
    if (updated == 0) return 0;
    db.update(
        """
        UPDATE tb_conversation_message m SET status=?,reply_job_id=r.id FROM tb_conversation_reply_job r
         WHERE r.id=?::uuid AND m.id=r.trigger_message_id
        """,
        status,
        replyJobId);
    var turn =
        db.first(
            """
            UPDATE tb_conversation SET active_reply_job_id=NULL,version=version+1,updated_at=now(),
                   last_seq=last_seq+? WHERE active_reply_job_id=?::uuid RETURNING id,last_seq
            """,
            analysis == null ? 0 : 1,
            replyJobId);
    if (turn == null) throw new IllegalStateException("Reply job does not own conversation");
    if (analysis != null)
      db.update(
          """
          INSERT INTO tb_conversation_message(conversation_id,seq,role,content,reply_job_id,status)
          VALUES (?::uuid,?,'ASSISTANT',?,?::uuid,'SUCCEEDED')
          """,
          turn.get("id"),
          turn.get("lastSeq"),
          analysis,
          replyJobId);
    return updated;
  }

  @Override
  public TerminalResult existingTerminal(String replyJobId, String status) {
    Map<String, Object> r =
        db.first(
            "SELECT r.error_code, p.id AS proposal_id FROM tb_conversation_reply_job r LEFT JOIN"
                + " LATERAL (SELECT id FROM tb_edit_proposal WHERE reply_job_id=r.id ORDER BY"
                + " proposal_index LIMIT 1) p ON true WHERE r.id = ?::uuid",
            replyJobId);
    return new TerminalResult(
        status,
        r.get("proposalId") == null ? null : r.get("proposalId").toString(),
        (String) r.get("errorCode"));
  }
}
