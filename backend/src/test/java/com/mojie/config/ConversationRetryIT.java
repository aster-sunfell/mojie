package com.mojie.config;

import static com.mojie.common.model.JsonSupport.*;
import static org.junit.jupiter.api.Assertions.*;

import com.mojie.agent.model.ModelApiConfig;
import com.mojie.agent.service.port.ModelGateway;
import com.mojie.agent.service.port.ModelGateway.*;
import com.mojie.common.error.BusinessException;
import com.mojie.common.pagination.PageCursor;
import com.mojie.common.repository.jdbc.JdbcAccess;
import com.mojie.conversation.model.*;
import com.mojie.conversation.service.*;
import com.mojie.infrastructure.skill.*;
import com.mojie.skill.repository.jdbc.JdbcSkillRepository;
import com.mojie.skill.service.SkillService;
import com.mojie.support.*;
import java.nio.file.Path;
import java.time.Clock;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.*;

class ConversationRetryIT {
  private final TestObjects objects = new TestObjects();

  @Test
  void retryReusesInputAndNextTurnOmitsUnpairedDeclarations() throws Exception {
    try (TestDatabase database = new TestDatabase()) {
      var source = database.source();
      var tx = TestServices.transactions(source);
      var content = TestServices.content(source);
      var fail = new AtomicBoolean(true);
      List<Request> requests = Collections.synchronizedList(new ArrayList<>());
      ModelGateway gateway =
          request -> {
            requests.add(request);
            assertEquals(180_000L, request.timeoutMillis());
            if (fail.getAndSet(false)) {
              List<ToolCall> calls = new ArrayList<>();
              for (int n = 0; n < 33; n++)
                calls.add(new ToolCall("unfinished-" + n, "unknown", tree("{}")));
              List<ContentPart> parts = new ArrayList<>();
              parts.add(new OpaquePart(tree("{\"type\":\"thinking\",\"thinking\":\"private reasoning\"}")));
              parts.add(new TextPart("中间计划不能冒充回答"));
              parts.add(new TextPart("接下来查阅相关资料。"));
              parts.addAll(calls);
              return new Response(parts, FinishReason.TOOL_CALLS, "test", "tool_use", Map.of());
            }
            return new Response(
                "恢复后的最终回答", List.of(), FinishReason.FINAL, "test", "end_turn", Map.of());
          };
      UUID process = UUID.randomUUID();
      var agent =
          AgentConfiguration.create(
              source,
              tx,
              PageCursor.configured(),
              gateway,
              Clock.systemUTC(),
              process,
              "test-cursor-key-123456".getBytes(),
              true,
              RuntimeFixture.FAST_TIMING);
      agent.startup().start();
      try {
        var skills =
            new SkillService(
                new JdbcSkillRepository(source),
                new ObjectSkillStorage(objects),
                tx,
                PageCursor.configured());
        var service =
            new ConversationConfiguration()
                .createConversationService(
                    source,
                    tx,
                    PageCursor.configured(),
                    content,
                    agent,
                    skills,
                    new ModelApiConfig(
                        ModelApiConfig.MESSAGES, "http://127.0.0.1", "test", "test-model"),
                    gateway, () -> Map.of("contextWindowTokens", 1000000));
        String project = (String) content.projects().createProject("失败协议测试").get("id");
        var conversation = service.create(project);
        var first =
            service.send(
                conversation.id(),
                new SendMessageCommand("原始输入", UUID.randomUUID().toString(), 0L, List.of()));
        terminal(agent, first.replyJobId());
        assertEquals("FAILED", agent.query().detail(first.replyJobId()).get("status"));
        var activities = tree(encode(agent.query().detail(first.replyJobId()).get("activities")));
        assertEquals(1, activities.size());
        assertEquals(1, activities.get(0).path("modelCallIndex").asInt());
        assertEquals("中间计划不能冒充回答\n\n接下来查阅相关资料。", activities.get(0).path("text").asText());
        assertFalse(activities.toString().contains("private reasoning"));
        assertEquals(activities, tree(encode(agent.query().detail(first.replyJobId()).get("activities"))));
        assertEquals(1, service.get(conversation.id()).lastSeq());
        var db = new JdbcAccess(source);
        var publicQuery = new com.mojie.agent.service.ReplyJobQueryService(
            new com.mojie.agent.repository.jdbc.JdbcReplyJobReadRepository(source), tx, PageCursor.configured(), false);
        assertEquals(activities, tree(encode(publicQuery.detail(first.replyJobId()).get("activities"))));
        db.update("UPDATE tb_agent_model_call SET phase='COMPACTION' WHERE reply_job_id=?::uuid", first.replyJobId());
        assertEquals(List.of(), publicQuery.detail(first.replyJobId()).get("activities"));
        db.update("UPDATE tb_agent_model_call SET phase='TASK' WHERE reply_job_id=?::uuid", first.replyJobId());
        String key = UUID.randomUUID().toString();
        var retry = service.retry(conversation.id(), first.messageId(), key);
        terminal(agent, retry.replyJobId());
        assertEquals(List.of(), agent.query().detail(retry.replyJobId()).get("activities"));
        assertNotEquals(first.replyJobId(), retry.replyJobId());
        assertEquals(first.messageId(), retry.messageId());
        assertEquals(
            retry.replyJobId(),
            service.retry(conversation.id(), first.messageId(), key).replyJobId());
        assertTrue(
            requests.getLast().tools().stream().anyMatch(t -> t.name().equals("propose_chapter_edit")));
        assertTrue(
            requests.getLast().tools().stream().anyMatch(t -> t.name().equals("propose_setting_edit")));
        assertFalse(agent.query().detail(retry.replyJobId()).containsKey("analysisOnly"));
        assertEquals(
            1,
            ((Number)
                    db.first(
                            "SELECT count(*) AS n FROM tb_conversation_message WHERE"
                                + " conversation_id=?::uuid AND role='USER'",
                            conversation.id())
                        .get("n"))
                .intValue());
        assertEquals(2, service.get(conversation.id()).lastSeq());
        assertEquals(
            33,
            ((Number)
                    db.first(
                            "SELECT count(*) AS n FROM tb_agent_step WHERE reply_job_id=?::uuid AND"
                                + " status='ABORTED'",
                            first.replyJobId())
                        .get("n"))
                .intValue());
        var another = service.create(project);
        fail.set(true);
        var failed =
            service.send(
                another.id(),
                new SendMessageCommand(
                    "保留失败输入", UUID.randomUUID().toString(), 0L, List.of()));
        terminal(agent, failed.replyJobId());
        var next =
            service.send(
                another.id(),
                new SendMessageCommand("继续讨论", UUID.randomUUID().toString(), 1L, List.of()));
        terminal(agent, next.replyJobId());
        Request last = requests.getLast();
        assertTrue(
            last.messages().stream()
                .flatMap(m -> m.content().stream())
                .noneMatch(p -> p instanceof ToolCall || p instanceof ToolReply));
        assertTrue(last.messages().toString().contains("保留失败输入"));
        assertTrue(last.messages().toString().contains("ended FAILED"));
        assertFalse(last.messages().toString().contains("中间计划"));
        assertEquals(
            "CONVERSATION_VERSION_CONFLICT",
            assertThrows(
                    BusinessException.class,
                    () ->
                        service.retry(
                            another.id(),
                            failed.messageId(),
                            UUID.randomUUID().toString()))
                .code());
      } finally {
        agent.executor().close();
      }
    }
  }

  private void terminal(AgentConfiguration.Services agent, String job) throws Exception {
    long end = System.nanoTime() + 10000000000L;
    while (System.nanoTime() < end) {
      if (Set.of("SUCCEEDED", "FAILED", "CANCELLED")
          .contains(agent.query().detail(job).get("status"))) return;
      Thread.sleep(20);
    }
    fail("Reply job did not terminate");
  }
}
