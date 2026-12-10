package com.mojie.config;

import static org.junit.jupiter.api.Assertions.*;

import com.mojie.agent.service.port.ModelGateway.*;
import com.mojie.common.repository.jdbc.JdbcAccess;
import com.mojie.conversation.repository.jdbc.*;
import com.mojie.support.*;
import java.util.*;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;

class ConversationTitleWorkerIT {
  @Test void retriesOneJobAndNeverOverwritesAManualTitle() throws Exception {
    try (var schema = new TestDatabase()) {
      var source = schema.source();
      Flyway.configure().dataSource(source).load().migrate();
      var db = new JdbcAccess(source);
      var tx = TestServices.transactions(source);
      var conversations = new JdbcConversationRepository(source);
      var jobs = new JdbcTitleJobRepository(source);
      String project = db.first("INSERT INTO tb_project(name) VALUES ('作品') RETURNING id").get("id").toString();
      for (boolean rename : List.of(false, true)) {
        var c = conversations.insert(project, "model", "{}");
        assertEquals("WAITING_FOR_MESSAGE", c.titleJobStatus());
        assertNull(jobs.claim());
        String m = conversations.insertMessage(c.id(), 1, "想写一段夏日回忆", "[]");
        conversations.enqueueTitle(c.id(), m, "model", "{}");
        try (var failure = new ConversationTitleWorker(jobs, tx, (input, request) -> {
          throw new ModelException("MODEL_TIMEOUT", "timeout");
        })) {
          failure.runNext();
        }
        var queued = db.first("SELECT id,status,attempt_count FROM tb_conversation_title_job WHERE conversation_id=?::uuid", c.id());
        assertEquals("QUEUED", queued.get("status"));
        assertEquals(1, queued.get("attemptCount"));
        db.update("UPDATE tb_conversation_title_job SET queued_at=now() WHERE id=?::uuid", queued.get("id"));
        try (var worker = new ConversationTitleWorker(jobs, tx, (input, request) -> {
          assertTrue(request.tools().isEmpty());
          assertEquals("想写一段夏日回忆", input.content());
          if (rename) assertEquals(1, conversations.patch(c.id(), c.version(), "自己的标题"));
          return new Response("夏日回忆", List.of(), FinishReason.FINAL, "test", "stop", Map.of());
        })) {
          worker.runNext();
        }
        var saved = conversations.get(c.id(), false);
        assertEquals(rename ? "自己的标题" : "夏日回忆", saved.title());
        assertEquals(rename ? "MANUAL" : "AI", saved.titleSource());
        assertEquals(rename ? "SKIPPED" : "SUCCEEDED", saved.titleJobStatus());
        assertNull(saved.activeReplyJobId());
        assertEquals(1, conversations.messages(c.id(), 0, 10).size());
      }
    }
  }
}
