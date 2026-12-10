package com.mojie.agent.repository.jdbc;

import static com.mojie.common.security.UserScope.storedCallIndex;

import com.mojie.agent.repository.ReplyJobTraceRepository;
import com.mojie.common.repository.jdbc.JdbcAccess;
import java.util.*;
import javax.sql.DataSource;

public final class JdbcReplyJobTraceRepository implements ReplyJobTraceRepository {
  private final JdbcAccess db;

  public JdbcReplyJobTraceRepository(DataSource source) {
    this.db = new JdbcAccess(source);
  }

  @Override
  public void snapshot(
      String replyJobId, int call, String request, List<String> history, List<Long> inputs, String phase) {
    var current =
        db.query(
            "SELECT id FROM tb_agent_message WHERE reply_job_id=?::uuid AND message_seq=ANY(?) ORDER BY"
                + " message_seq",
            replyJobId,
            inputs.toArray(Long[]::new));
    List<String> refs = new ArrayList<>(history);
    current.forEach(row -> refs.add(row.get("id").toString()));
    for (String id : history) {
      if (db.first(
              "SELECT m.id FROM tb_agent_message m JOIN tb_conversation_reply_job source ON"
                  + " source.id=m.reply_job_id JOIN tb_conversation_reply_job target ON target.id=?::uuid"
                  + " JOIN tb_conversation_message turn ON turn.id=source.trigger_message_id WHERE"
                  + " m.id=?::uuid AND source.conversation_id=target.conversation_id AND"
                  + " turn.seq<=target.history_through_seq",
              replyJobId,
              id)
          == null) throw new IllegalStateException("Invalid historical input reference");
    }
    db.update(
        "INSERT INTO tb_agent_input_snapshot(reply_job_id,call_index,hash,request,source_message_ids)"
            + " VALUES(?::uuid,?,?,?::jsonb,?::jsonb)",
        replyJobId,
        storedCallIndex(call),
        com.mojie.common.model.JsonSupport.hash(request),
        request,
        com.mojie.common.model.JsonSupport.encode(refs));
    db.update(
        "UPDATE tb_agent_model_call SET phase=? WHERE reply_job_id=?::uuid AND call_index=?",
        phase,
        replyJobId,
        storedCallIndex(call));
    if ("TASK".equals(phase))
      db.update(
          "UPDATE tb_reply_job_skill SET provided_to_model=true WHERE reply_job_id=?::uuid AND loaded AND"
              + " (loaded_message_seq IS NULL OR loaded_message_seq=ANY(?))",
          replyJobId,
          inputs.toArray(Long[]::new));
  }

  @Override
  public long countInputMessages(String replyJobId, List<Long> sequences) {
    return ((Number)
            db.first(
                    "SELECT count(*) AS count FROM tb_agent_message WHERE reply_job_id = ?::uuid AND"
                        + " message_seq = ANY(?)",
                    replyJobId,
                    sequences.toArray(Long[]::new))
                .get("count"))
        .longValue();
  }

  @Override
  public int appendOutput(String replyJobId, int callIndex, String text, long eventSeq) {
    return db.update(
        """
        INSERT INTO tb_agent_output(reply_job_id,call_index,text,last_event_seq)
        SELECT reply_job_id,call_index,?,? FROM tb_agent_model_call
         WHERE reply_job_id=?::uuid AND call_index=? AND status='STARTED' AND phase='TASK'
        ON CONFLICT(reply_job_id,call_index) DO UPDATE
          SET text=tb_agent_output.text || EXCLUDED.text, last_event_seq=EXCLUDED.last_event_seq
        """,
        text,
        eventSeq,
        replyJobId,
        storedCallIndex(callIndex));
  }

  @Override
  public Integer reserveModelCall(String replyJobId, int max) {
    Map<String, Object> r =
        db.first(
            "UPDATE tb_conversation_reply_job SET model_call_count = model_call_count + 1,"
                + " updated_at = now() WHERE id = ?::uuid AND status = 'RUNNING' AND"
                + " cancel_requested = false AND model_call_count <"
                + " COALESCE((config_snapshot->>'maxModelCalls')::int,?) RETURNING"
                + " model_call_count",
            replyJobId,
            max);
    return r == null ? null : ((Number) r.get("modelCallCount")).intValue();
  }

  @Override
  public int insertModelCall(String replyJobId, int callIndex, List<Long> inputs) {
    return db.update(
        "INSERT INTO tb_agent_model_call(reply_job_id, call_index, input_message_seqs, attempt_id,"
            + " status) SELECT id, ?, ?, current_attempt_id, 'STARTED' FROM"
            + " tb_conversation_reply_job WHERE id=?::uuid",
        storedCallIndex(callIndex),
        inputs.toArray(Long[]::new),
        replyJobId);
  }

  @Override
  public UUID modelCallId(String replyJobId, int callIndex) {
    Map<String, Object> r =
        db.first(
            "SELECT id FROM tb_agent_model_call WHERE reply_job_id = ?::uuid AND call_index = ?",
            replyJobId,
            storedCallIndex(callIndex));
    return r == null ? null : UUID.fromString(r.get("id").toString());
  }

  @Override
  public int completeModelCall(
      UUID id, String finishReason, String rawReason, String requestId, String usage) {
    return db.update(
        "UPDATE tb_agent_model_call SET status = 'SUCCEEDED', finish_reason = ?, raw_finish_reason"
            + " = ?, provider_request_id = ?, usage = ?::jsonb, finished_at = now() WHERE id = ?"
            + " AND status = 'STARTED'",
        finishReason,
        rawReason,
        requestId,
        usage,
        id);
  }

  @Override
  public int failModelCall(UUID id, String code, String detail) {
    return db.update(
        "UPDATE tb_agent_model_call SET status = 'FAILED', error_code = ?, error_detail = ?,"
            + " finished_at = now() WHERE id = ? AND status = 'STARTED'",
        code,
        detail,
        id);
  }

  @Override
  public long nextMessageSequence(String replyJobId) {
    return ((Number)
            db.first(
                    "SELECT COALESCE(MAX(message_seq), 0) + 1 AS seq FROM tb_agent_message WHERE"
                        + " reply_job_id = ?::uuid",
                    replyJobId)
                .get("seq"))
        .longValue();
  }

  @Override
  public int insertMessage(
      String replyJobId,
      long seq,
      String role,
      String body,
      UUID callId,
      String toolCallId,
      UUID executionId) {
    int changed =
        db.update(
            "INSERT INTO tb_agent_message(reply_job_id, message_seq, role, content, model_call_id,"
                + " tool_call_id, tool_execution_id) VALUES (?::uuid, ?, ?, ?::jsonb, ?, ?, ?)",
            replyJobId,
            seq,
            role,
            body,
            callId,
            toolCallId,
            executionId);
    db.update(
        "UPDATE tb_agent_message m SET conversation_id=r.conversation_id FROM"
            + " tb_conversation_reply_job r WHERE m.reply_job_id=r.id AND m.reply_job_id=?::uuid AND"
            + " m.message_seq=?",
        replyJobId,
        seq);
    if ("TOOL".equals(role)) {
      var data = com.mojie.common.model.JsonSupport.tree(body);
      var step =
          db.first("SELECT tool_name FROM tb_agent_step WHERE tool_execution_id=?", executionId);
      if (step != null
          && "read_skill".equals(step.get("toolName"))
          && data.path("success").asBoolean()
          && !data.path("data").path("alreadyLoaded").asBoolean()) {
        String skill = data.path("data").path("skillId").asText();
        db.update(
            "UPDATE tb_reply_job_skill SET"
                + " loaded=true,loaded_message_seq=?,guidance=?::jsonb,guidance_hash=? WHERE"
                + " reply_job_id=?::uuid AND skill_id=?::uuid",
            seq,
            com.mojie.common.model.JsonSupport.encode(data.path("data")),
            com.mojie.common.model.JsonSupport.hash(
                com.mojie.common.model.JsonSupport.encode(data.path("data"))),
            replyJobId,
            skill);
        long event =
            ((Number)
                    db.first(
                            "UPDATE tb_conversation_reply_job SET last_event_seq=last_event_seq+1"
                                + " WHERE id=?::uuid RETURNING last_event_seq",
                            replyJobId)
                        .get("lastEventSeq"))
                .longValue();
        db.update(
            "INSERT INTO tb_agent_event(reply_job_id,seq,type,payload)"
                + " VALUES(?::uuid,?,'skill.loaded',?::jsonb)",
            replyJobId,
            event,
            com.mojie.common.model.JsonSupport.encode(
                java.util.Map.of(
                    "skillId",
                    skill,
                    "versionId",
                    data.path("data").path("versionId").asText(),
                    "providedToModel",
                    false)));
      }
    }
    return changed;
  }

  @Override
  public Integer reserveToolCall(String replyJobId, int max) {
    Map<String, Object> r =
        db.first(
            "UPDATE tb_conversation_reply_job SET tool_call_count = tool_call_count + 1, updated_at"
                + " = now() WHERE id = ?::uuid AND status = 'RUNNING' AND cancel_requested = false"
                + " AND tool_call_count < COALESCE((config_snapshot->>'maxToolCalls')::int,?)"
                + " RETURNING tool_call_count",
            replyJobId,
            max);
    return r == null ? null : ((Number) r.get("toolCallCount")).intValue();
  }

  @Override
  public int insertStep(
      UUID executionId,
      String replyJobId,
      UUID callId,
      String toolCallId,
      String toolName,
      String arguments) {
    return db.update(
        "INSERT INTO tb_agent_step(tool_execution_id, reply_job_id, model_call_id, tool_call_id,"
            + " tool_name, args, status) VALUES (?, ?::uuid, ?, ?, ?, ?::jsonb, 'STARTED')",
        executionId,
        replyJobId,
        callId,
        toolCallId,
        toolName,
        arguments);
  }

  @Override
  public int completeStep(
      String replyJobId,
      String executionId,
      UUID callId,
      String toolCallId,
      String status,
      String result,
      String code) {
    int changed =
        db.update(
            "UPDATE tb_agent_step SET status = ?, result = ?::jsonb, error_code = ?, finished_at ="
                + " now() WHERE reply_job_id = ?::uuid AND tool_execution_id = ?::uuid AND model_call_id"
                + " = ? AND tool_call_id = ? AND status = 'STARTED'",
            status,
            result,
            code,
            replyJobId,
            executionId,
            callId,
            toolCallId);
    return changed;
  }

  @Override
  public int updateToolText(String replyJobId, int expected, int cumulative) {
    return db.update(
        "UPDATE tb_conversation_reply_job SET tool_text_codepoints = ?, updated_at = now() WHERE id"
            + " = ?::uuid AND tool_text_codepoints = ? AND status = 'RUNNING' AND cancel_requested"
            + " = false",
        cumulative,
        replyJobId,
        expected);
  }

  @Override
  public int insertAbortedStep(
      String replyJobId,
      UUID callId,
      String toolCallId,
      String toolName,
      String arguments,
      String reason) {
    return db.update(
        "INSERT INTO tb_agent_step(reply_job_id, model_call_id, tool_call_id, tool_name, args, status,"
            + " error_code, finished_at) VALUES (?::uuid, ?, ?, ?, ?::jsonb, 'ABORTED', ?, now())",
        replyJobId,
        callId,
        toolCallId,
        toolName,
        arguments,
        reason);
  }

  @Override
  public int insertEvidence(
      String replyJobId,
      String executionId,
      String kind,
      String chapterId,
      Integer chapterVersion,
      String settingId,
      Integer line,
      Integer offset,
      String hash) {
    return db.update(
        "INSERT INTO tb_agent_context_item(reply_job_id, tool_execution_id, kind, chapter_id,"
            + " chapter_version, setting_id, line_number, codepoint_offset, content_hash) VALUES"
            + " (?::uuid, ?::uuid, ?, ?::uuid, ?, ?::uuid, ?, ?, ?)",
        replyJobId,
        executionId,
        kind,
        chapterId,
        chapterVersion,
        settingId,
        line,
        offset,
        hash);
  }

  @Override
  public int abortOpenCalls(String replyJobId, String status) {
    return db.update(
        "UPDATE tb_agent_model_call SET status = 'ABORTED', error_code = ?, finished_at = now()"
            + " WHERE reply_job_id = ?::uuid AND status = 'STARTED'",
        status,
        replyJobId);
  }

  @Override
  public int abortOpenSteps(String replyJobId, String status) {
    return db.update(
        "UPDATE tb_agent_step SET status = 'ABORTED', error_code = ?, finished_at = now() WHERE"
            + " reply_job_id = ?::uuid AND status = 'STARTED'",
        status,
        replyJobId);
  }

  @Override
  public boolean hasFinalResponse(String replyJobId, int callIndex) {
    return (Boolean)
        db.first(
                "SELECT EXISTS (SELECT 1 FROM tb_agent_model_call mc JOIN tb_agent_message m ON"
                    + " m.reply_job_id = mc.reply_job_id AND m.model_call_id = mc.id AND m.role = 'ASSISTANT'"
                    + " WHERE mc.reply_job_id = ?::uuid AND mc.call_index = ? AND mc.status = 'SUCCEEDED'"
                    + " AND mc.finish_reason = 'FINAL') AS valid",
                replyJobId,
                storedCallIndex(callIndex))
            .get("valid");
  }

  @Override
  public boolean hasTargetInput(String replyJobId, int callIndex, String chapterId, int version) {
    return (Boolean)
        db.first(
                "SELECT EXISTS (SELECT 1 FROM tb_agent_context_item i JOIN tb_agent_message m ON"
                    + " m.reply_job_id = i.reply_job_id AND m.tool_execution_id = i.tool_execution_id AND"
                    + " m.role = 'TOOL' JOIN tb_agent_model_call mc ON mc.reply_job_id = i.reply_job_id AND"
                    + " mc.call_index = ? WHERE i.reply_job_id = ?::uuid AND i.kind = 'FULL_CHAPTER' AND"
                    + " i.chapter_id = ?::uuid AND i.chapter_version = ? AND m.message_seq ="
                    + " ANY(mc.input_message_seqs)) AS valid",
                storedCallIndex(callIndex),
                replyJobId,
                chapterId,
                version)
            .get("valid");
  }

  @Override
  public boolean hasCandidateStep(String replyJobId) {
    return (Boolean)
        db.first(
                "SELECT EXISTS (SELECT 1 FROM tb_agent_step WHERE reply_job_id = ?::uuid AND tool_name IN"
                    + " ('propose_chapter_edit', 'propose_setting_edit') AND status = 'SUCCEEDED')"
                    + " AS valid",
                replyJobId)
            .get("valid");
  }

  @Override
  public boolean hasSettingInput(String replyJobId, int callIndex, String settingId, int version) {
    return (Boolean)
        db.first(
                """
SELECT EXISTS (
  SELECT 1 FROM tb_agent_step s
  JOIN tb_agent_message m ON m.reply_job_id = s.reply_job_id AND m.tool_execution_id = s.tool_execution_id AND m.role = 'TOOL'
  JOIN tb_agent_model_call mc ON mc.reply_job_id = s.reply_job_id AND mc.call_index = ?
  WHERE s.reply_job_id = ?::uuid AND s.tool_name = 'read_settings' AND s.status = 'SUCCEEDED'
    AND s.result->'data'->'settings' @> jsonb_build_array(jsonb_build_object('settingId', ?::text, 'version', ?::int))
    AND m.message_seq = ANY(mc.input_message_seqs)
) AS valid
""",
                storedCallIndex(callIndex),
                replyJobId,
                settingId,
                version)
            .get("valid");
  }

  @Override
  public long openCalls(String replyJobId) {
    return ((Number)
            db.first(
                    "SELECT count(*) AS count FROM tb_agent_model_call WHERE reply_job_id = ?::uuid AND"
                        + " status = 'STARTED'",
                    replyJobId)
                .get("count"))
        .longValue();
  }

  @Override
  public long openSteps(String replyJobId) {
    return ((Number)
            db.first(
                    "SELECT count(*) AS count FROM tb_agent_step WHERE reply_job_id = ?::uuid AND status"
                        + " = 'STARTED'",
                    replyJobId)
                .get("count"))
        .longValue();
  }
}
