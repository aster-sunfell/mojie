package com.mojie.config;

import static com.mojie.common.model.JsonSupport.*;
import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.JsonNode;
import com.mojie.support.*;
import com.sun.net.httpserver.*;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.JdbcTemplate;

@Timeout(90)
class ReplyJobProcessIT {
  private static final String ORIGINAL = "林舟潜入深水。";
  private static final String JOBS = "/conversation-reply-jobs/";
  @TempDir Path dir;

  @Test
  void cancellationFinishesWhileModelIsBlockedAndQueuedCancellationSkipsModel() throws Exception {
    try (var db = new TestDatabase();
        var model = new Model();
        var http = HttpClient.newHttpClient();
        var api = new BackendProcess(dir, db, http, model.url())) {
      api.start();
      var chapter = createChapter(api);
      var running = submit(api, chapter, "等待模型响应");
      var late = model.next();
      assertEquals("RUNNING", status(api.get(running.path())));
      var receipt = api.post(running.path() + "/cancel", null);
      assertTrue(Set.of("RUNNING", "CANCELLED").contains(status(receipt)));
      awaitStatus(api, running, "CANCELLED");
      late.respondAfterCancellation();
      var finished = api.get(running.path());
      assertEquals("CANCELLED", status(finished));
      assertTrue(finished.required("proposals").isEmpty());
      assertTrue(finished.required("activities").isEmpty());
      assertUnchanged(api, chapter);
      assertReplay(api, running);
      assertEquals(1, model.calls.get());

      var first = submit(api, createChapter(api), "占用第一个工作线程");
      var second = submit(api, createChapter(api), "占用第二个工作线程");
      var one = model.next();
      var two = model.next();
      assertEquals("RUNNING", status(api.get(first.path())));
      assertEquals("RUNNING", status(api.get(second.path())));
      var queued = submit(api, createChapter(api), "排队取消");
      assertEquals("QUEUED", status(api.get(queued.path())));
      assertEquals("CANCELLED", status(api.post(queued.path() + "/cancel", null)));
      assertEquals("CANCELLED", status(api.get(queued.path())));
      assertReplay(api, queued);
      for (var job : List.of(first, second)) api.post(job.path() + "/cancel", null);
      one.respondAfterCancellation();
      two.respondAfterCancellation();
      for (var job : List.of(first, second)) awaitStatus(api, job, "CANCELLED");
      assertEquals(3, model.calls.get());
    }
  }

  @Test
  void restartAfterHeartbeatRetriesOnlyTheExpiredAttemptAndPreservesPendingProposal()
      throws Exception {
    try (var db = new TestDatabase();
        var model = new Model();
        var http = HttpClient.newHttpClient();
        var api = new BackendProcess(dir, db, http, model.url())) {
      api.start();
      var chapter = createChapter(api);
      var completed = submit(api, chapter, "阅读目标章并提出整章建议");
      model.next().tool("read_chapter", Map.of("chapterId", chapter.id()));
      var propose = model.next();
      var read =
          tree(propose.body().required("messages").required(2).at("/content/0/content").asText());
      assertEquals(chapter.version(), read.at("/data/version").asInt());
      propose.tool(
          "propose_chapter_edit",
          Map.of(
              "operation",
              "UPDATE",
              "chapterId",
              chapter.id(),
              "expectedVersion",
              chapter.version(),
              "proposedContent",
              "林舟借助绳索穿过深水。",
              "reason",
              "补充过河方式。"));
      model.next().text("已完整阅读目标章，建议补充过河方式。");
      var success = awaitStatus(api, completed, "SUCCEEDED");
      String proposal = success.required("proposals").required(0).required("proposalId").asText();
      assertEquals("PENDING", status(api.get("/edit-proposals/" + proposal)));

      var active = submit(api, chapter, "等待模型响应");
      var blocked = model.next();
      assertEquals("RUNNING", status(api.get(active.path())));
      var sql = new JdbcTemplate(db.source());
      awaitRenewal(sql, active);
      api.restartForcibly();
      blocked.exchange().close();
      model.next().text("恢复完成。");
      var recovered = awaitStatus(api, active, "SUCCEEDED");
      assertEquals("恢复完成。", recovered.required("analysis").asText());
      assertTrue(recovered.required("proposals").isEmpty());
      var attempts =
          sql.queryForList(
              """
              SELECT attempt_no, status, error_code, finished_at >= lease_expires_at AS expired
              FROM tb_conversation_reply_attempt WHERE job_id=?::uuid ORDER BY attempt_no
              """,
              active.id());
      assertEquals(2, attempts.size());
      assertEquals(1, attempts.getFirst().get("attempt_no"));
      assertEquals("INTERRUPTED", attempts.getFirst().get("status"));
      assertEquals("LEASE_EXPIRED", attempts.getFirst().get("error_code"));
      assertEquals(true, attempts.getFirst().get("expired"));
      assertEquals(2, attempts.getLast().get("attempt_no"));
      assertEquals("SUCCEEDED", attempts.getLast().get("status"));
      var messages =
          api.get("/conversations/" + active.conversation() + "/messages").required("items");
      int replies = 0;
      for (var message : messages)
        if ("ASSISTANT".equals(message.path("role").asText())
            && active.id().equals(message.path("replyJobId").asText())) replies++;
      assertEquals(1, replies);
      var previous = api.get(completed.path());
      assertEquals("SUCCEEDED", status(previous));
      assertEquals(proposal, previous.at("/proposals/0/proposalId").asText());
      assertEquals("PENDING", status(api.get("/edit-proposals/" + proposal)));
      assertUnchanged(api, chapter);
      assertTrue(assertReplay(api, active) >= 4);
      assertEquals(5, model.calls.get());
    }
  }

  private static void awaitRenewal(JdbcTemplate sql, Job job) throws InterruptedException {
    String query =
        """
        SELECT lease_expires_at FROM tb_conversation_reply_attempt
        WHERE job_id=?::uuid AND attempt_no=1 AND status='RUNNING'
        """;
    var initial = sql.queryForObject(query, java.sql.Timestamp.class, job.id());
    long deadline = System.nanoTime() + RuntimeFixture.FAST_TIMING.leaseDuration().toNanos();
    do {
      Thread.sleep(50);
      if (sql.queryForObject(query, java.sql.Timestamp.class, job.id()).after(initial)) return;
    } while (System.nanoTime() < deadline);
    fail("Worker did not renew its lease");
  }

  private record Chapter(String project, String id, int version) {}

  private record Job(String conversation, String id) {
    String path() {
      return JOBS + id;
    }
  }

  private static Chapter createChapter(BackendProcess api) throws Exception {
    String project = api.post("/projects", Map.of("title", "回复任务测试")).required("id").asText();
    String id =
        api.post("/projects/" + project + "/chapters", Map.of("title", "深水"))
            .required("id")
            .asText();
    var saved =
        tree(api.request(
                "PUT",
                "/chapters/" + id + "/content",
                Map.of("content", ORIGINAL, "expectedVersion", 1)))
            .required("data");
    return new Chapter(project, id, saved.required("version").asInt());
  }

  private static void assertUnchanged(BackendProcess api, Chapter chapter) throws Exception {
    var current = api.get("/chapters/" + chapter.id());
    assertEquals(ORIGINAL, current.required("content").asText());
    assertEquals(chapter.version(), current.required("version").asInt());
  }

  private static Job submit(BackendProcess api, Chapter chapter, String instruction)
      throws Exception {
    String conversation =
        api.post("/projects/" + chapter.project() + "/conversations", null).required("id").asText();
    var receipt =
        api.post(
            "/conversations/" + conversation + "/messages",
            Map.of(
                "expectedConversationSeq",
                0,
                "content",
                instruction + " " + chapter.id(),
                "clientRequestId",
                UUID.randomUUID().toString()));
    return new Job(conversation, receipt.required("replyJobId").asText());
  }

  private static String status(JsonNode detail) {
    return detail.required("status").asText();
  }

  private static JsonNode awaitStatus(BackendProcess api, Job job, String expected)
      throws Exception {
    long deadline = System.nanoTime() + Duration.ofSeconds(10).toNanos();
    JsonNode detail;
    do {
      detail = api.get(job.path());
      if (expected.equals(status(detail))) return detail;
      if (Set.of("FAILED", "CANCELLED", "SUCCEEDED").contains(status(detail))) break;
      Thread.sleep(50);
    } while (System.nanoTime() < deadline);
    return fail("Expected " + expected + ", got " + detail);
  }

  private static int assertReplay(BackendProcess api, Job job) throws Exception {
    String stream = api.request("GET", job.path() + "/events?afterSeq=0", null);
    long seq = 0;
    int updates = 0;
    String last = null;
    for (String line : stream.lines().toList()) {
      if (!line.startsWith("data:")) continue;
      var event = tree(line.substring(5));
      assertEquals(3, event.required("schemaVersion").asInt());
      assertEquals(job.id(), event.required("replyJobId").asText());
      assertTrue(event.required("seq").asLong() > seq);
      seq = event.required("seq").asLong();
      last = event.required("type").asText();
      if ("reply.updated".equals(last)) updates++;
    }
    assertEquals("reply.finished", last);
    assertTrue(stream.lines().anyMatch(line -> line.matches("event:\\s*reply\\.finished")));
    return updates;
  }

  // Each test controls exactly when a task request receives its first byte.
  private static final class Model implements AutoCloseable {
    final HttpServer server;
    final AtomicInteger calls = new AtomicInteger();
    final BlockingQueue<Call> requests = new LinkedBlockingQueue<>();

    Model() throws IOException {
      server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
      server.createContext(
          "/v1/messages",
          exchange -> {
            var body = JSON.readTree(exchange.getRequestBody());
            var call = new Call(exchange, body);
            if (body.path("system")
                .toString()
                .contains("Generate a short plain-text conversation title")) {
              call.text("回复任务测试");
            } else {
              calls.incrementAndGet();
              requests.add(call);
            }
          });
      server.start();
    }

    String url() {
      return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    Call next() throws InterruptedException {
      var call = requests.poll(15, TimeUnit.SECONDS);
      assertNotNull(call, "Timed out waiting for model call " + (calls.get() + 1));
      return call;
    }

    public void close() {
      server.stop(0);
    }
  }

  private record Call(HttpExchange exchange, JsonNode body) {
    void respondAfterCancellation() {
      try {
        text("迟到的响应不能推进已取消的任务。");
      } catch (IOException ignored) {
        // A cancelled client may already have disconnected.
      }
    }

    void text(String value) throws IOException {
      respond(Map.of("type", "text", "text", value), "end_turn");
    }

    void tool(String name, Object input) throws IOException {
      respond(
          Map.of("type", "tool_use", "id", "call_" + name, "name", name, "input", input),
          "tool_use");
    }

    void respond(Object block, String stop) throws IOException {
      try (exchange) {
        String message =
            encode(
                Map.of(
                    "id",
                    "msg_" + UUID.randomUUID(),
                    "type",
                    "message",
                    "role",
                    "assistant",
                    "model",
                    body.required("model").asText(),
                    "content",
                    List.of(block),
                    "stop_reason",
                    stop,
                    "usage",
                    Map.of("input_tokens", 100, "output_tokens", 50)));
        boolean stream = body.path("stream").asBoolean();
        exchange
            .getResponseHeaders()
            .set("Content-Type", stream ? "text/event-stream" : "application/json");
        byte[] data;
        try {
          data =
              (stream ? StreamingResponses.anthropic(message) : message)
                  .getBytes(StandardCharsets.UTF_8);
        } catch (Exception e) {
          throw new IOException(e);
        }
        exchange.sendResponseHeaders(200, data.length);
        exchange.getResponseBody().write(data);
      }
    }
  }
}
