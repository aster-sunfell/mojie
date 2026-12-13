package com.mojie.agent.repository.jdbc;

import com.mojie.agent.model.*;
import com.mojie.agent.repository.ReplyJobReadRepository;
import com.mojie.common.repository.jdbc.JdbcAccess;
import java.util.*;
import javax.sql.DataSource;

public final class JdbcReplyJobReadRepository implements ReplyJobReadRepository {
  private final JdbcAccess db;

  public JdbcReplyJobReadRepository(DataSource source) {
    this.db = new JdbcAccess(source);
  }

  @Override
  public ReplyJobSnapshot scoped(String replyJobId) {
    return db.firstRecord(
        ReplyJobSnapshot.class,
"""
SELECT r.id, r.project_id, m.content AS instruction,
       r.status, r.cancel_requested, r.queued_at, r.started_at, r.finished_at,
       (SELECT mc.started_at FROM tb_agent_model_call mc
         WHERE r.status='SUCCEEDED' AND mc.reply_job_id=r.id AND mc.phase='TASK'
           AND mc.status='SUCCEEDED' AND mc.finish_reason='FINAL'
         ORDER BY mc.call_index DESC LIMIT 1) AS final_answer_started_at,
       a.content AS analysis, r.error_code, r.error_detail, r.model_call_count,
       r.tool_call_count, r.tool_text_codepoints, r.last_event_seq,
       p.id AS proposal_id,r.conversation_id,r.config_snapshot
  FROM tb_conversation_reply_job r JOIN tb_conversation_message m ON m.id=r.trigger_message_id
  JOIN tb_conversation c ON c.id=r.conversation_id AND c.deleted_at IS NULL
  LEFT JOIN tb_conversation_message a ON a.reply_job_id=r.id AND a.role='ASSISTANT'
  LEFT JOIN LATERAL (SELECT id FROM tb_edit_proposal WHERE reply_job_id=r.id ORDER BY proposal_index LIMIT 1) p ON true
 WHERE r.id = ?::uuid
""",
        replyJobId);
  }

  @Override
  public List<ReplyJobProposal> listProposals(String replyJobId) {
    return db.records(
        ReplyJobProposal.class,
        """
        SELECT p.id AS proposal_id,target_type,operation,target_chapter_id,target_setting_id,
               base_version,COALESCE(base_title,proposed_title,c.title) AS target_title,
               p.status AS proposal_status,created_chapter_id,created_setting_id,p.base_content,p.proposed_content,p.review_decisions
          FROM tb_edit_proposal p LEFT JOIN tb_chapter c ON c.id=p.target_chapter_id
         WHERE reply_job_id=?::uuid ORDER BY p.proposal_index
        """,
        replyJobId);
  }

  @Override
  public List<ReplyJobSource> listSources(String replyJobId) {
    return db.records(
        ReplyJobSource.class,
        """
        SELECT i.id, i.kind, i.chapter_id, i.chapter_version, i.setting_id,
               i.line_number, i.codepoint_offset, i.content_hash, i.tool_execution_id,
               EXISTS (SELECT 1 FROM tb_agent_message m
                        JOIN tb_agent_model_call mc ON mc.reply_job_id = m.reply_job_id
                       AND m.message_seq = ANY(mc.input_message_seqs)
                       AND mc.status = 'SUCCEEDED'
                       WHERE m.reply_job_id = i.reply_job_id AND m.tool_execution_id = i.tool_execution_id)
                 AS provided_to_model
          FROM tb_agent_context_item i WHERE i.reply_job_id = ?::uuid ORDER BY i.created_at, i.id
        """,
        replyJobId);
  }

  @Override
  public List<ReplyJobStep> listSteps(String replyJobId) {
    return db.records(
        ReplyJobStep.class,
        """
        SELECT s.tool_execution_id, s.tool_call_id, s.tool_name, s.args, s.result,
               s.summary, s.status, s.error_code, s.started_at, s.finished_at,
               mc.call_index AS model_call_index,
               CASE WHEN s.tool_name IN ('read_skill','read_skill_file') THEN v.metadata->>'name'
                    WHEN s.status='STARTED' THEN c.title END AS display_title
          FROM tb_agent_step s JOIN tb_agent_model_call mc ON mc.id = s.model_call_id
          JOIN tb_conversation_reply_job j ON j.id=s.reply_job_id
          LEFT JOIN tb_chapter c ON c.project_id=j.project_id AND c.id::text=s.args->>'chapterId'
          LEFT JOIN tb_reply_job_skill rs ON rs.reply_job_id=j.id AND rs.skill_id::text=s.args->>'skillId'
          LEFT JOIN tb_skill_version v ON v.id=rs.version_id
         WHERE s.reply_job_id = ?::uuid ORDER BY mc.call_index, s.started_at, s.tool_execution_id
        """,
        replyJobId);
  }

  @Override
  public List<ReplyJobActivity> listActivities(String replyJobId) {
    return db.records(
        ReplyJobActivity.class,
        """
        SELECT m.id::text AS id, mc.call_index AS model_call_index,
               string_agg(block.value->>'text', E'\\n\\n' ORDER BY block.ordinality) AS text
          FROM tb_agent_message m JOIN tb_agent_model_call mc ON mc.id = m.model_call_id
          CROSS JOIN LATERAL jsonb_array_elements(m.content) WITH ORDINALITY AS block(value, ordinality)
         WHERE m.reply_job_id = ?::uuid AND m.role = 'ASSISTANT'
           AND mc.phase = 'TASK' AND mc.finish_reason = 'TOOL_CALLS'
           AND block.value->>'type' = 'text' AND btrim(block.value->>'text') <> ''
         GROUP BY m.id, m.message_seq, mc.call_index
         ORDER BY m.message_seq
        """,
        replyJobId);
  }

  @Override
  public ReplyJobOutput latestOutput(String replyJobId) {
    return db.firstRecord(
        ReplyJobOutput.class,
        """
        SELECT o.call_index AS model_call_index, o.text, o.last_event_seq, m.status, m.finish_reason
          FROM tb_agent_output o JOIN tb_agent_model_call m
            ON m.reply_job_id=o.reply_job_id AND m.call_index=o.call_index
         WHERE o.reply_job_id=?::uuid AND m.phase='TASK'
           AND m.call_index=(SELECT max(call_index) FROM tb_agent_model_call
                            WHERE reply_job_id=?::uuid AND phase='TASK')
        """,
        replyJobId,
        replyJobId);
  }

  @Override
  public List<TraceSource> listSourcesDetailed(String replyJobId) {
    return db.records(
        TraceSource.class,
        "SELECT kind, chapter_id, chapter_version, setting_id, line_number, codepoint_offset,"
            + " content_hash, tool_execution_id FROM tb_agent_context_item WHERE reply_job_id = ?::uuid"
            + " ORDER BY created_at, id",
        replyJobId);
  }

  @Override
  public List<TraceStep> listStepsDetailed(String replyJobId) {
    return db.records(
        TraceStep.class,
        "SELECT tool_execution_id, model_call_id, tool_call_id, tool_name, args, result, status,"
            + " error_code, started_at, finished_at FROM tb_agent_step WHERE reply_job_id = ?::uuid ORDER"
            + " BY started_at, tool_execution_id",
        replyJobId);
  }

  @Override
  public List<TraceMessage> listMessages(String replyJobId) {
    return db.records(
        TraceMessage.class,
        "SELECT message_seq, role, content, model_call_id, tool_call_id, tool_execution_id,"
            + " created_at FROM tb_agent_message WHERE reply_job_id = ?::uuid ORDER BY message_seq",
        replyJobId);
  }

  @Override
  public List<TraceModelCall> listModelCalls(String replyJobId) {
    return db.records(
        TraceModelCall.class,
        "SELECT id, attempt_id, call_index, input_message_seqs, status, finish_reason, raw_finish_reason,"
            + " provider_request_id, error_code, error_detail, usage, started_at, finished_at FROM"
            + " tb_agent_model_call WHERE reply_job_id = ?::uuid ORDER BY call_index",
        replyJobId);
  }

  @Override
  public ModelSelection modelSelection(String replyJobId) {
    return db.firstRecord(
        ModelSelection.class,
        "SELECT model_id, config_snapshot, prompt_hash, tool_schema_hash"
            + " FROM tb_conversation_reply_job WHERE id = ?::uuid",
        replyJobId);
  }

  @Override
  public List<ReplyJobSummary> page(
      String projectId,
      String chapterId,
      String status,
      String afterTime,
      String afterId,
      int size) {
    return db.records(
        ReplyJobSummary.class,
"""
SELECT r.id, r.project_id, m.content AS instruction,
       r.status, r.cancel_requested, r.queued_at, r.started_at, r.finished_at,
       a.content AS analysis, r.error_code, r.error_detail, r.last_event_seq, p.id AS proposal_id,
       r.queued_at AS created_at
  FROM tb_conversation_reply_job r JOIN tb_conversation_message m ON m.id=r.trigger_message_id
  JOIN tb_conversation c ON c.id=r.conversation_id AND c.deleted_at IS NULL
  LEFT JOIN tb_conversation_message a ON a.reply_job_id=r.id AND a.role='ASSISTANT'
  LEFT JOIN LATERAL (SELECT id FROM tb_edit_proposal WHERE reply_job_id=r.id ORDER BY proposal_index LIMIT 1) p ON true
 WHERE r.project_id = ?::uuid
   AND (?::uuid IS NULL OR EXISTS (SELECT 1 FROM tb_edit_proposal q WHERE q.reply_job_id=r.id
        AND COALESCE(q.target_chapter_id,q.created_chapter_id)=?::uuid)
        OR EXISTS (SELECT 1 FROM tb_agent_context_item i WHERE i.reply_job_id=r.id AND i.chapter_id=?::uuid))
   AND (?::text IS NULL OR r.status = ?)
   AND (?::timestamptz IS NULL OR (r.queued_at, r.id) < (?::timestamptz, ?::uuid))
 ORDER BY r.queued_at DESC, r.id DESC LIMIT ?
""",
        projectId,
        chapterId,
        chapterId,
        chapterId,
        status,
        status,
        afterTime,
        afterTime,
        afterId,
        size);
  }

  @Override
  public ReplyJobInputRow inputs(String replyJobId) {
    return db.firstRecord(
        ReplyJobInputRow.class,
        """
        SELECT r.id, r.project_id,
               m.content AS instruction, p.content, r.model_id, r.config_snapshot, r.job_deadline_at AS deadline_at
          FROM tb_conversation_reply_job r JOIN tb_conversation_message m ON m.id=r.trigger_message_id
          JOIN tb_agent_prompt_snapshot p ON p.hash = r.prompt_hash
         WHERE r.id = ?::uuid AND r.status = 'RUNNING'
        """,
        replyJobId);
  }
}
