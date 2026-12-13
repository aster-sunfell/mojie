package com.mojie.config;

import static com.mojie.common.model.JsonSupport.*;
import static org.junit.jupiter.api.Assertions.*;

import com.mojie.agent.model.ModelApiConfig;
import com.mojie.agent.model.ReplyJobEvent;
import com.mojie.agent.service.port.ModelGateway;
import com.mojie.agent.service.port.ModelGateway.*;
import com.mojie.common.error.BusinessException;
import com.mojie.common.pagination.PageCursor;
import com.mojie.common.repository.jdbc.JdbcAccess;
import com.mojie.conversation.model.*;
import com.mojie.infrastructure.skill.*;
import com.mojie.skill.repository.jdbc.JdbcSkillRepository;
import com.mojie.skill.service.SkillService;
import com.mojie.support.*;
import java.nio.file.Path;
import java.time.Clock;
import java.util.*;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;

class ConversationHistoryMigrationIT {
  private final TestObjects objects = new TestObjects();

  @Test
  void archivedHistoryIsPreservedListedAndCanContinueWithCompatibleModel() throws Exception {
    try (var database = new TestDatabase()) {
      var source = database.source();
      Flyway.configure().dataSource(source).target("10").load().migrate();
      var tx = TestServices.transactions(source);
      var content = TestServices.content(source);
      var requests = Collections.synchronizedList(new ArrayList<Request>());
      ModelGateway gateway = request -> {
        requests.add(request);
        return new Response("继续讨论完成", List.of(), FinishReason.FINAL, "test", "end_turn", Map.of());
      };
      UUID process = UUID.randomUUID();
      var cursor = PageCursor.configured();
      var agent = AgentConfiguration.create(source, tx, cursor, gateway,
          Clock.systemUTC(), process,
          "test-cursor-key-123456".getBytes(), true, RuntimeFixture.FAST_TIMING);
      try {
        var skills = new SkillService(new JdbcSkillRepository(source), new ObjectSkillStorage(objects),
            tx, cursor);
        String project = new JdbcAccess(source).first("INSERT INTO tb_project(name) VALUES('迁移测试') RETURNING id").get("id").toString();
        String recent = UUID.randomUUID().toString();
        String archived = UUID.randomUUID().toString();
        String legacy = UUID.randomUUID().toString();
        var db = new JdbcAccess(source);
        String config = encode(Map.of(
            "maxOutputTokens", 16000, "apiPath", ModelApiConfig.MESSAGES, "maxModelCalls", 16,
            "maxToolCalls", 32, "maxToolTextCodePoints", 120000, "runTimeoutSeconds", 300,
            "queueTimeoutSeconds", 60, "baseUrl", "http://127.0.0.1", "contextWindowTokens", 1000000));
        for (String id : List.of(recent, archived, legacy)) {
          db.update("INSERT INTO tb_conversation(id,project_id,model_id,model_config)"
              + " VALUES(?::uuid,?::uuid,'test-model',?::jsonb)", id, project, config);
        }
        db.update("UPDATE tb_conversation SET created_at='2026-01-03T00:00:00Z' WHERE id=?::uuid", recent);
        db.update("UPDATE tb_conversation SET created_at='2026-01-04T00:00:00Z' WHERE id=?::uuid", legacy);
        db.update("UPDATE tb_conversation SET status='ARCHIVED', title='旧讨论', last_seq=2,"
            + " created_at='2026-01-01T00:00:00Z', updated_at='2026-01-02T00:00:00Z' WHERE id=?::uuid", archived);
        db.update("UPDATE tb_conversation SET status='ARCHIVED', model_id='old-model' WHERE id=?::uuid", legacy);
        db.update("INSERT INTO tb_conversation_message(conversation_id,seq,role,content,status)"
            + " VALUES(?::uuid,1,'USER','保留原始问题','SUCCEEDED'),"
            + " (?::uuid,2,'ASSISTANT','保留原始回答','SUCCEEDED')", archived, archived);
        String oldReplyJob = UUID.randomUUID().toString();
        String oldSetting = UUID.randomUUID().toString();
        db.update("INSERT INTO tb_agent_prompt_snapshot(hash,kind,content) VALUES(repeat('a',64),'SYSTEM_PROMPT','旧提示'),"
            + " (repeat('b',64),'TOOL_SCHEMA','旧工具')");
        db.update("INSERT INTO tb_agent_run(id,project_id,conversation_id,instruction,client_request_id,request_digest,"
            + "status,deadline_at,finished_at,model_id,prompt_hash,tool_schema_hash,config_snapshot,task_type)"
            + " VALUES(?::uuid,?::uuid,?::uuid,'旧讨论',?::uuid,repeat('c',64),'SUCCEEDED',now(),now(),"
            + "'test-model',repeat('a',64),repeat('b',64),'{}','CHAT')", oldReplyJob, project, archived, UUID.randomUUID().toString());
        db.update("INSERT INTO tb_setting(id,project_id,type,title,content) VALUES(?::uuid,?::uuid,'CHARACTER','林舟','迁移前的设定')",
            oldSetting, project);
        db.update("UPDATE tb_agent_run SET input_boundary=0, trigger_message_id=(SELECT id FROM tb_conversation_message WHERE conversation_id=?::uuid AND seq=1) WHERE id=?::uuid",archived, oldReplyJob);
        db.update("UPDATE tb_conversation_message SET run_id=?::uuid WHERE conversation_id=?::uuid", oldReplyJob, archived);
        var conversationsBefore = db.query("""
            SELECT (to_jsonb(c) - 'status' - 'discovery_enabled' - 'active_run_id') || jsonb_build_object(
                'model_config', (model_config - 'runTimeoutSeconds') || jsonb_build_object(
                    'jobTimeoutSeconds', model_config->'runTimeoutSeconds')) AS record
            FROM tb_conversation c ORDER BY id
            """);
        var messagesBefore = db.query("""
            SELECT (to_jsonb(m) - 'run_id' - 'skill_mentions') || jsonb_build_object('reply_job_id', run_id) AS record
            FROM tb_conversation_message m ORDER BY id
            """);
        Flyway.configure().dataSource(source).target("19").load().migrate();
        var attempts = seedV19Retry(db, oldReplyJob);
        agent.startup().start();
        var replay = agent.events().events(oldReplyJob, 0, 100);
        assertEquals(List.of("reply_job.queued", "reply_attempt.started", "reply_job.retry_wait",
            "reply_attempt.started", "reply_job.succeeded"), replay.stream().map(ReplyJobEvent::type).toList());
        assertEquals(List.of(1L, 2L, 3L, 4L, 5L), replay.stream().map(ReplyJobEvent::seq).toList());
        assertEquals(replay.subList(3, 5), agent.events().events(oldReplyJob, 3, 100));
        assertEquals(attempts.getFirst(), tree(encode(replay.get(1).payload())).get("attemptId").asText());
        assertEquals(attempts.getLast(), tree(encode(replay.get(3).payload())).get("attemptId").asText());
        assertEquals("REPLY_JOB_TIMEOUT", tree(encode(replay.get(2).payload())).get("errorCode").asText());
        var modelCall = tree(encode(agent.query().trace(oldReplyJob))).get("modelCalls").get(0);
        assertEquals(attempts.getFirst(), modelCall.get("attemptId").asText());
        assertEquals("REPLY_JOB_TIMEOUT", modelCall.get("errorCode").asText());
        assertEquals(tree("{\"jobTimeoutSeconds\":123,\"extra\":true}"), db.first(
            "SELECT config_snapshot FROM tb_conversation_reply_job WHERE id=?::uuid", oldReplyJob).get("configSnapshot"));
        assertEquals(db.first("SELECT model_config FROM tb_conversation WHERE id=?::uuid", recent).get("modelConfig"),
            db.first("SELECT config_snapshot FROM tb_conversation_title_job WHERE conversation_id=?::uuid", recent).get("configSnapshot"));
        assertEquals(archived,db.first("SELECT conversation_id FROM tb_conversation_reply_job WHERE id=?::uuid", oldReplyJob).get("conversationId"));
        assertEquals("迁移前的设定", content.settings().revisions(oldSetting).getFirst().content());
        assertEquals(1, content.settings().setting(oldSetting).get("version"));
        assertThrows(com.mojie.common.error.StorageException.class,
            () -> db.update("UPDATE tb_conversation_reply_job SET task_type='CHAT' WHERE id=?::uuid", oldReplyJob));
        var service = new ConversationConfiguration().createConversationService(
            source, tx, cursor, content, agent, skills,
            new ModelApiConfig(ModelApiConfig.MESSAGES, "http://127.0.0.1", "test", "test-model"),
            gateway, () -> Map.of("contextWindowTokens", 1000000));
        assertEquals(conversationsBefore, db.query("SELECT to_jsonb(c)-'title_source'-'active_reply_job_id'-'deleted_at' AS record FROM tb_conversation c ORDER BY id"));
        assertEquals(messagesBefore, db.query("SELECT to_jsonb(m)-'skill_mentions' AS record FROM tb_conversation_message m ORDER BY id"));
        assertEquals(0, ((Number) db.first("SELECT count(*) AS n FROM information_schema.columns"
            + " WHERE table_schema=current_schema() AND table_name='tb_conversation' AND column_name='status'").get("n")).intValue());
        assertFalse(tree(encode(service.get(archived))).has("status"));
        var ids = new ArrayList<String>();
        String next = null;
        do {
          var page = service.page(project, next, 1);
          @SuppressWarnings("unchecked")
          var items = (List<Conversation>) page.get("items");
          items.forEach(c -> ids.add(c.id()));
          next = (String) page.get("nextCursor");
        } while (next != null);
        assertEquals(List.of(legacy, recent, archived), ids);
        assertEquals("old-model", db.first("SELECT model_id FROM tb_conversation WHERE id=?::uuid", legacy).get("modelId"));
        var receipt = service.send(archived, new SendMessageCommand("继续旧讨论", UUID.randomUUID().toString(),
            2L, List.of()));
        long end = System.nanoTime() + 10_000_000_000L;
        while (System.nanoTime() < end
            && Set.of("QUEUED", "RUNNING").contains(agent.query().detail(receipt.replyJobId()).get("status"))) {
          Thread.sleep(20);
        }
        assertEquals("SUCCEEDED", agent.query().detail(receipt.replyJobId()).get("status"));
        assertEquals(4, service.get(archived).lastSeq());
        var recentPage = service.page(project, null, 1, "", true);
        assertEquals(archived, ((Conversation) ((List<?>) recentPage.get("items")).getFirst()).id());
        var searchPage = service.page(project, null, 1, "旧讨", true);
        assertEquals(List.of(service.get(archived)), searchPage.get("items"));
        assertEquals(messagesBefore, db.query("SELECT to_jsonb(m)-'skill_mentions' AS record FROM tb_conversation_message m WHERE seq<=2 ORDER BY id"));
        assertTrue(requests.getFirst().messages().getLast().content().stream()
            .filter(TextPart.class::isInstance).map(TextPart.class::cast).map(TextPart::text).findFirst().orElseThrow().endsWith("继续旧讨论"));
      } finally {
        agent.executor().close();
      }
    }
  }
  private static List<String> seedV19Retry(JdbcAccess db, String jobId) {
    String first = db.first("SELECT id FROM tb_conversation_reply_attempt WHERE job_id=?::uuid", jobId).get("id").toString();
    String second = UUID.randomUUID().toString();
    db.update("UPDATE tb_conversation_reply_attempt SET status='INTERRUPTED',error_code='RUN_TIMEOUT' WHERE id=?::uuid", first);
    db.update("""
        INSERT INTO tb_conversation_reply_attempt(id,job_id,attempt_no,status,lease_expires_at,finished_at)
        VALUES (?::uuid,?::uuid,2,'SUCCEEDED',now(),now())
        """, second, jobId);
    db.update("""
        UPDATE tb_conversation_reply_job SET current_attempt_id=?::uuid,last_event_seq=5,
            config_snapshot='{"runTimeoutSeconds":123,"extra":true}' WHERE id=?::uuid
        """, second, jobId);
    db.update("""
        INSERT INTO tb_agent_model_call(run_id,attempt_id,call_index,input_message_seqs,status,error_code,finished_at)
        VALUES (?::uuid,?::uuid,1,'{}','FAILED','RUN_TIMEOUT',now())
        """, jobId, first);
    db.update("""
        INSERT INTO tb_agent_event(run_id,seq,type,payload)
        SELECT ?::uuid,seq,type,payload FROM (VALUES
          (1,'run.queued','{"status":"QUEUED"}'::jsonb),
          (2,'run.started','{"status":"RUNNING"}'::jsonb),
          (3,'run.retry_wait','{"status":"RETRY_WAIT","errorCode":"RUN_TIMEOUT"}'::jsonb),
          (4,'run.started',jsonb_build_object('status','RUNNING','attemptId',?::uuid)),
          (5,'run.succeeded','{"status":"SUCCEEDED"}'::jsonb)
        ) AS events(seq,type,payload)
        """, jobId, second);
    return List.of(first, second);
  }

}
