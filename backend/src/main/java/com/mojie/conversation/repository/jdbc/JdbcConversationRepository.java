package com.mojie.conversation.repository.jdbc;

import com.mojie.common.repository.jdbc.JdbcAccess;
import com.mojie.conversation.model.*;
import com.mojie.conversation.repository.ConversationRepository;
import java.util.*;
import javax.sql.DataSource;

public final class JdbcConversationRepository implements ConversationRepository {
  private static final String SELECT_WITH_PROPOSALS = """
      SELECT c.id,c.project_id,c.title,c.title_source,j.status AS title_job_status,c.last_seq,c.version,
             c.active_reply_job_id,c.created_at,c.updated_at,
             counts.pending_proposal_count,counts.conflicted_proposal_count
        FROM tb_conversation c LEFT JOIN tb_conversation_title_job j ON j.conversation_id=c.id
        LEFT JOIN LATERAL (
          SELECT count(*) FILTER (WHERE p.status IN ('PENDING','PARTIALLY_APPLIED')) AS pending_proposal_count,
                 count(*) FILTER (WHERE p.status='CONFLICTED') AS conflicted_proposal_count
            FROM tb_conversation_reply_job r JOIN tb_edit_proposal p ON p.reply_job_id=r.id
           WHERE r.conversation_id=c.id AND r.status='SUCCEEDED'
             AND p.status IN ('PENDING','PARTIALLY_APPLIED','CONFLICTED')
        ) counts ON true
      """;
  private final JdbcAccess db;

  public JdbcConversationRepository(DataSource source) {
    db = new JdbcAccess(source);
  }

  public Conversation get(String id, boolean lock) {
    return db.firstRecord(
        Conversation.class,
        SELECT_WITH_PROPOSALS + " WHERE c.id=?::uuid AND c.deleted_at IS NULL" + (lock ? " FOR UPDATE OF c" : ""),
        id);
  }

  public Conversation insert(String project, String model, String config) {
    String id = db.first("""
        INSERT INTO tb_conversation(project_id,model_id,model_config)
        VALUES (?::uuid,?,?::jsonb) RETURNING id
        """, project, model, config).get("id").toString();
    db.update("""
        INSERT INTO tb_conversation_title_job(conversation_id,model_id,config_snapshot)
        VALUES (?::uuid,?,?::jsonb)
        """, id, model, config);
    return get(id, false);
  }

  public List<Conversation> page(String project, String time, String id, int size, String keyword, boolean recent) {
    String order = recent ? "c.updated_at" : "c.created_at";
    return db.records(
        Conversation.class,
        SELECT_WITH_PROPOSALS + " WHERE c.project_id=?::uuid AND c.deleted_at IS NULL AND strpos(lower(c.title), lower(?)) > 0 AND (?::timestamptz IS NULL OR"
            + " (" + order + ",c.id)<(?::timestamptz,?::uuid)) ORDER BY " + order + " DESC,c.id DESC LIMIT ?",
        project,
        keyword,
        time,
        time,
        id,
        size);
  }

  public int patch(String id, long version, String title) {
    return db.update(
        "UPDATE tb_conversation SET"
            + " title=?,title_source='MANUAL',version=version+1,updated_at=now() WHERE"
            + " id=?::uuid AND version=?",
        title,
        id,
        version);
  }

  public List<String> pendingProposals(String conversation) {
    return db.query("""
        SELECT p.id FROM tb_edit_proposal p
        JOIN tb_conversation_reply_job j ON j.id=p.reply_job_id
        WHERE j.conversation_id=?::uuid AND j.status='SUCCEEDED'
          AND p.status IN ('PENDING','PARTIALLY_APPLIED','CONFLICTED')
        ORDER BY p.id
        """, conversation).stream().map(row -> row.get("id").toString()).toList();
  }

  public void softDelete(String id) {
    db.update("UPDATE tb_conversation SET deleted_at=now(),version=version+1 WHERE id=?::uuid", id);
  }

  private static final String DISPLAY_MESSAGE =
      "SELECT m.*,j.client_request_id FROM tb_conversation_message m LEFT JOIN tb_conversation_reply_job j"
          + " ON m.role='USER' AND j.id=m.reply_job_id WHERE m.conversation_id=?::uuid";

  public List<DisplayMessage> messages(String id, long after, int size) {
    return db.records(
        DisplayMessage.class,
        DISPLAY_MESSAGE + " AND m.seq>? ORDER BY m.seq LIMIT ?",
        id,
        after,
        size);
  }

  public DisplayMessage message(String conversation, String id) {
    return db.firstRecord(
        DisplayMessage.class,
        DISPLAY_MESSAGE + " AND m.id=?::uuid",
        conversation,
        id);
  }

  public ExistingSubmission existing(String client) {
    return db.firstRecord(
        ExistingSubmission.class,
        "SELECT"
            + " r.id,r.request_digest,r.trigger_message_id,r.status,m.seq,r.conversation_id,r.retry_of_job_id"
            + " FROM tb_conversation_reply_job r LEFT JOIN tb_conversation_message m ON"
            + " m.id=r.trigger_message_id WHERE r.client_request_id=?::uuid",
        client);
  }

  public String insertMessage(String conversation, long seq, String content, String skillMentions) {
    return db.first(
            "INSERT INTO"
                + " tb_conversation_message(conversation_id,seq,role,content,status,skill_mentions)"
                + " VALUES(?::uuid,?,'USER',?,'QUEUED',?::jsonb) RETURNING id",
            conversation,
            seq,
            content,
            skillMentions)
        .get("id")
        .toString();
  }

  public String insertReplyJob(
      String project,
      String conversation,
      String message,
      long boundary,
      String key,
      String digest,
      String promptHash,
      String schemaHash,
      String model,
      String config,
      String retry) {
    String id =
        db.first(
"""
INSERT INTO tb_conversation_reply_job(project_id,conversation_id,trigger_message_id,history_through_seq,client_request_id,request_digest,prompt_hash,tool_schema_hash,model_id,config_snapshot,status,job_deadline_at,retry_of_job_id)
VALUES(?::uuid,?::uuid,?::uuid,?,?::uuid,?,?,?,?,?::jsonb,'QUEUED',clock_timestamp()+make_interval(secs=>coalesce((?::jsonb->>'jobTimeoutSeconds')::int,300)),?::uuid) RETURNING id
""",
                project,
                conversation,
                message,
                boundary,
                key,
                digest,
                promptHash,
                schemaHash,
                model,
                config,
                config,
                retry)
            .get("id")
            .toString();
    db.update(
        "UPDATE tb_conversation_message SET reply_job_id=?::uuid,status='QUEUED' WHERE id=?::uuid",
        id,
        message);
    return id;
  }

  public void enqueueTitle(String conversation, String message, String model, String config) {
    db.update("""
        UPDATE tb_conversation_title_job SET source_message_id=?::uuid,model_id=?,config_snapshot=?::jsonb,
               status='QUEUED',queued_at=now() WHERE conversation_id=?::uuid AND status='WAITING_FOR_MESSAGE'
        """, message, model, config, conversation);
  }

  public int occupy(String conversation, long expected, String replyJobId, boolean retry, String title) {
    return db.update(
        "UPDATE tb_conversation SET"
            + " (model_id,model_config)=(SELECT model_id,config_snapshot FROM tb_conversation_reply_job WHERE id=?::uuid),"
            + " active_reply_job_id=?::uuid,last_seq=last_seq+?,version=version+1,title=CASE WHEN"
            + " last_seq=0 AND title_source='TEMPORARY' THEN ? ELSE title END,updated_at=now() WHERE id=?::uuid AND last_seq=?"
            + " AND active_reply_job_id IS NULL",
        replyJobId,
        replyJobId,
        retry ? 0 : 1,
        title,
        conversation,
        expected);
  }

  public ReplyJobContext replyJobContext(String replyJobId) {
    return db.firstRecord(
        ReplyJobContext.class,
        "SELECT"
            + " conversation_id,project_id,history_through_seq,trigger_message_id,config_snapshot"
            + " FROM tb_conversation_reply_job WHERE id=?::uuid",
        replyJobId);
  }

  public List<ProtocolMessage> history(String conversation, long boundary, long after) {
    return db.records(
        ProtocolMessage.class,
"""
SELECT p.id,p.reply_job_id,p.message_seq,p.role,p.content,p.tool_call_id,p.tool_execution_id,r.status AS reply_job_status,c.finish_reason,m.seq AS turn_seq
FROM tb_conversation_message m JOIN tb_conversation_reply_job r ON r.id=m.reply_job_id JOIN tb_agent_message p ON p.reply_job_id=r.id
LEFT JOIN tb_agent_model_call c ON c.id=p.model_call_id
WHERE m.conversation_id=?::uuid AND m.role='USER' AND m.seq<=? AND m.seq>? AND COALESCE(c.phase,'TASK')='TASK'
 AND (c.id IS NULL OR c.attempt_id IS NOT DISTINCT FROM r.current_attempt_id)
ORDER BY m.seq,p.message_seq
""",
        conversation,
        boundary,
        after);
  }

  public Usage usage(String conversation, long coveredSeq) {
    return db.firstRecord(Usage.class, """
        WITH latest AS (
          SELECT reply_job_id FROM tb_conversation_message
          WHERE conversation_id=?::uuid AND role='USER' ORDER BY seq DESC LIMIT 1
        ), calls AS (
          SELECT call_index, (usage->>'inputTokens')::bigint AS received,
                 (usage->>'outputTokens')::bigint AS generated
          FROM tb_agent_model_call JOIN latest USING (reply_job_id)
          WHERE status='SUCCEEDED'
        )
        SELECT (array_agg(received ORDER BY call_index DESC))[1] AS last_input,
               (array_agg(generated ORDER BY call_index DESC))[1] AS last_output,
               sum(received) AS task_input, sum(generated) AS task_output,
               count(*) AS calls, count(received) AS reported,
               (SELECT count(*) FROM tb_conversation_compaction WHERE conversation_id=?::uuid) AS compactions,
               (SELECT count(*) FROM tb_conversation_message
                WHERE conversation_id=?::uuid AND role='USER' AND seq<=?) AS summarized_turns
        FROM calls
        """, conversation, conversation, conversation, coveredSeq);
  }

  public ConversationSummary summary(String conversation, long boundary) {
    return db.firstRecord(
        ConversationSummary.class,
        "SELECT id,covered_seq,summary FROM tb_conversation_compaction WHERE"
            + " conversation_id=?::uuid AND covered_seq<=? ORDER BY covered_seq DESC,created_at"
            + " DESC LIMIT 1",
        conversation,
        boundary);
  }

  public void saveSummary(
      String conversation,
      String replyJobId,
      long boundary,
      String content,
      String parent,
      String model,
      int call) {
    db.update(
        "INSERT INTO"
            + " tb_conversation_compaction(conversation_id,reply_job_id,covered_seq,summary,parent_id,model_id,snapshot_id)"
            + " VALUES(?::uuid,?::uuid,?,?,?::uuid,?,(SELECT id FROM tb_agent_input_snapshot WHERE"
            + " reply_job_id=?::uuid AND call_index=?))",
        conversation,
        replyJobId,
        boundary,
        content,
        parent,
        model,
        replyJobId,
        com.mojie.common.security.UserScope.storedCallIndex(call));
    long seq =
        ((Number)
                db.first(
                        "UPDATE tb_conversation_reply_job SET last_event_seq=last_event_seq+1 WHERE id=?::uuid"
                            + " RETURNING last_event_seq",
                        replyJobId)
                    .get("lastEventSeq"))
            .longValue();
    db.update(
        "INSERT INTO tb_agent_event(reply_job_id,seq,type,payload)"
            + " VALUES(?::uuid,?,'context.compacted',?::jsonb)",
        replyJobId,
        seq,
        com.mojie.common.model.JsonSupport.encode(
            Map.of("coveredSeq", boundary, "estimated", true)));
  }
}
