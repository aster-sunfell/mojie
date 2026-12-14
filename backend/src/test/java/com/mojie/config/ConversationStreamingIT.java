package com.mojie.config;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.mojie.MojieApplication;
import com.mojie.support.TestDatabase;
import com.sun.net.httpserver.HttpServer;
import java.io.*;
import java.net.*;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.web.servlet.context.ServletWebServerApplicationContext;

class ConversationStreamingIT {
  private static final JsonMapper JSON = JsonMapper.builder().build();
  @org.junit.jupiter.api.io.TempDir java.nio.file.Path temp;
  private String cookie;
  private final HttpClient http = HttpClient.newHttpClient();

  @Test void publicDraftsAreDurableReplayableAndNeverPublishedOnCancellationOrTruncation() throws Exception {
    try (var database = new TestDatabase(); var provider = new Provider()) {
      var source = database.postgres();
      String jdbc = source.getURL();
      try (var context = (ServletWebServerApplicationContext) new SpringApplication(MojieApplication.class).run(
          "--server.port=0", "--MOJIE_DEV_TRACE=true", "--MOJIE_DEV_TRACE_TOKEN=integration-diagnostic", "--mojie.provider.key-file="+com.mojie.support.TestAccount.keys(temp), "--server.address=127.0.0.1",
          "--spring.datasource.url=" + jdbc, "--spring.datasource.username=" + source.getUser(),
          "--spring.datasource.password=" + source.getPassword(), "--spring.main.banner-mode=off", "--logging.level.root=ERROR",
          "--mojie.provider.allowed-origins=http://127.0.0.1:" + provider.server.getAddress().getPort())) {
        String base = "http://127.0.0.1:" + context.getWebServer().getPort() + "/api/v1";
        cookie=com.mojie.support.TestAccount.login(source,http,base,true);
        String providerId = request(base, "POST", "/providers", Map.of("name", "Stream test",
            "baseUrl", "http://127.0.0.1:" + provider.server.getAddress().getPort(), "apiPath",
            "/v1/chat/completions", "apiKey", "test-key", "modelId", "test", "contextTokens", 1000000)).asText();
        String other=com.mojie.support.TestAccount.login(source,http,base,false);
        String project = request(base, "POST", "/projects", Map.of("title", "流式验证")).path("id").asText();
        String conversation = request(base, "POST", "/projects/" + project + "/conversations", null).path("id").asText();
        for (int attempt = 1; attempt <= 3; attempt++) {
          provider.release = new CountDownLatch(1);
          long boundary = request(base, "GET", "/conversations/" + conversation, null).path("lastSeq").asLong();
          String job = request(base, "POST", "/conversations/" + conversation + "/messages", Map.of(
              "content", "讨论构思", "clientRequestId", UUID.randomUUID().toString(), "expectedConversationSeq", boundary))
              .path("replyJobId").asText();
          try {
            JsonNode draft = awaitDraft(base, job);
            assertTrue(draft.required("answer").isNull());
            assertFalse(draft.has("analysis"));
            assertFalse(draft.has("output"));
            assertEquals("RUNNING", draft.path("status").asText());
            assertEquals("第一段😀", draft.path("replyDraft").path("text").asText());
            assertEquals(Set.of("id", "text"), draft.path("replyDraft").properties().stream()
                .map(Map.Entry::getKey).collect(java.util.stream.Collectors.toSet()));
            assertFalse(draft.has("steps"));
            assertFalse(draft.has("modelCallCount"));
            assertEquals("第一段😀", request(base, "GET", "/conversation-reply-jobs/" + job, null).path("replyDraft").path("text").asText());
            try (InputStream replay = http.send(HttpRequest.newBuilder(URI.create(base + "/conversation-reply-jobs/" + job + "/events?afterSeq=0"))
                .header("Cookie",cookie).timeout(Duration.ofSeconds(3)).build(), HttpResponse.BodyHandlers.ofInputStream()).body();
                 var worker = Executors.newSingleThreadExecutor()) {
              Future<JsonNode> event = worker.submit(() -> {
                var reader = new BufferedReader(new InputStreamReader(replay, StandardCharsets.UTF_8));
                String line;
                while ((line = reader.readLine()) != null) if (line.startsWith("data:")) {
                  JsonNode value = JSON.readTree(line.substring(5));
                  if (value.path("type").asText().equals("text.delta")) return value;
                }
                throw new AssertionError("No model text event received");
              });
              JsonNode delta = event.get(3, TimeUnit.SECONDS);
              assertEquals(3, delta.path("schemaVersion").asInt());
              assertEquals(draft.path("replyDraft"), delta.path("payload"));
            }
            if (attempt == 1) {
              for (String suffix : List.of("", "/events", "/resources", "/trace")) {
                var stranger=http.send(HttpRequest.newBuilder(URI.create(base+"/conversation-reply-jobs/"+job+suffix))
                    .header("Cookie",other).build(),HttpResponse.BodyHandlers.ofString());
                assertEquals(404,stranger.statusCode());
              }
              var traceUrl = URI.create(base + "/conversation-reply-jobs/" + job + "/trace");
              for (String credential : List.of("", "incorrect", "integration-diagnostic")) {
                var owner = HttpRequest.newBuilder(traceUrl).header("Cookie",cookie);
                if (!credential.isEmpty()) owner.header("X-Mojie-Diagnostic-Token", credential);
                var response = http.send(owner.build(), HttpResponse.BodyHandlers.ofString());
                assertEquals(credential.equals("integration-diagnostic") ? 200 : 404, response.statusCode());
              }
              assertEquals(404, http.send(HttpRequest.newBuilder(traceUrl).header("Cookie",other)
                  .header("X-Mojie-Diagnostic-Token","integration-diagnostic").build(),
                  HttpResponse.BodyHandlers.discarding()).statusCode());
              request(base,"PUT","/providers/"+providerId,Map.of("revision",1,"name","新版本","modelId","new-model",
                  "apiPath","/v1/chat/completions","contextTokens",1000000,
                  "baseUrl","http://127.0.0.1:"+provider.server.getAddress().getPort(),"apiKey","replacement"));
            }
            if (attempt == 2) request(base, "POST", "/conversation-reply-jobs/" + job + "/cancel", null);
            else provider.release.countDown();
            JsonNode terminal = awaitTerminal(base, job);
            assertFalse(terminal.has("analysis"));
            assertFalse(terminal.has("output"));
            assertEquals(attempt == 1 ? "SUCCEEDED" : attempt == 2 ? "CANCELLED" : "FAILED", terminal.path("status").asText());
            if (attempt == 1) {
              assertTrue(terminal.path("replyDraft").isNull());
              assertEquals("第一段😀第二段", terminal.path("answer").asText());
            } else {
              assertTrue(terminal.required("answer").isNull());
              assertEquals("第一段😀", terminal.path("replyDraft").path("text").asText());
            }
            JsonNode messages = request(base, "GET", "/conversations/" + conversation + "/messages", null).path("items");
            int replies = 0;
            for (JsonNode message : messages) if (job.equals(message.path("replyJobId").asText()) && "ASSISTANT".equals(message.path("role").asText())) {
              replies++;
              assertEquals("第一段😀第二段", message.path("content").asText());
            }
            assertEquals(attempt == 1 ? 1 : 0, replies);
            if (attempt == 3) assertEquals("这次处理未能完成。", terminal.path("failureMessage").asText());
          } finally { provider.release.countDown(); }
        }
        assertEquals(3, provider.calls.get(), "Each task must use one provider attempt");
      }
    }
  }

  private JsonNode awaitDraft(String base, String job) throws Exception {
    long deadline = System.nanoTime() + Duration.ofSeconds(8).toNanos();
    do {
      JsonNode snapshot = request(base, "GET", "/conversation-reply-jobs/" + job, null);
      if (snapshot.path("replyDraft").path("text").asText().equals("第一段😀")) return snapshot;
      assertTrue(Set.of("QUEUED", "RUNNING").contains(snapshot.path("status").asText()), snapshot.toString());
      Thread.sleep(20);
    } while (System.nanoTime() < deadline);
    throw new AssertionError("No public draft received while the provider was paused");
  }
  private JsonNode awaitTerminal(String base, String job) throws Exception {
    long deadline = System.nanoTime() + Duration.ofSeconds(8).toNanos();
    do {
      JsonNode snapshot = request(base, "GET", "/conversation-reply-jobs/" + job, null);
      if (!Set.of("QUEUED", "RUNNING").contains(snapshot.path("status").asText())) return snapshot;
      Thread.sleep(20);
    } while (System.nanoTime() < deadline);
    throw new AssertionError("Streaming job did not terminate");
  }
  private JsonNode request(String base, String method, String path, Object body) throws Exception {
    var builder = HttpRequest.newBuilder(URI.create(base + path)).header("Cookie",cookie).header("X-Mojie-Request","1").timeout(Duration.ofSeconds(4));
    if (body != null) builder.header("Content-Type", "application/json");
    var response = http.send(builder.method(method, body == null ? HttpRequest.BodyPublishers.noBody()
        : HttpRequest.BodyPublishers.ofString(JSON.writeValueAsString(body))).build(), HttpResponse.BodyHandlers.ofString());
    assertTrue(response.statusCode() >= 200 && response.statusCode() < 300, response.body());
    return JSON.readTree(response.body()).path("data");
  }
  private static final class Provider implements AutoCloseable {
    final HttpServer server;
    final AtomicInteger calls = new AtomicInteger();
    volatile CountDownLatch release = new CountDownLatch(1);
    Provider() throws Exception {
      server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
      server.createContext("/v1/chat/completions", exchange -> {
        CountDownLatch gate = release;
        var body=JSON.readTree(exchange.getRequestBody());
        if (!body.path("stream").asBoolean()) {
          byte[] title = "{\"choices\":[{\"message\":{\"role\":\"assistant\",\"content\":\"大纲构思\"},\"finish_reason\":\"stop\"}]}".getBytes(StandardCharsets.UTF_8);
          exchange.sendResponseHeaders(200, title.length);
          exchange.getResponseBody().write(title);
          exchange.close();
          return;
        }
        int index = calls.incrementAndGet();
        assertTrue(body.path("stream").asBoolean());
        assertEquals(index==1 ? "test" : "new-model",body.path("model").asText());
        assertEquals(index==1 ? "Bearer test-key" : "Bearer replacement",exchange.getRequestHeaders().getFirst("Authorization"));
        exchange.getResponseHeaders().set("Content-Type", "text/event-stream");
        exchange.sendResponseHeaders(200, 0);
        try (var output = exchange.getResponseBody()) {
          write(output, Map.of("choices", List.of(Map.of("index", 0, "delta", Map.of("content", "第一段😀")))));
          try { assertTrue(gate.await(10, TimeUnit.SECONDS)); }
          catch (InterruptedException e) { Thread.currentThread().interrupt(); return; }
          if (index != 1) return; // Cancelled or truncated streams have no successful terminal marker.
          write(output, Map.of("choices", List.of(Map.of("index", 0, "delta", Map.of("content", "第二段"), "finish_reason", "stop"))));
          output.write("data: [DONE]\n\n".getBytes(StandardCharsets.UTF_8)); output.flush();
        } catch (IOException ignored) { /* The cancelled client closes the body. */ }
        finally { exchange.close(); }
      });
      server.start();
    }
    private static void write(OutputStream output, Object chunk) throws IOException {
      output.write(("data: " + JSON.writeValueAsString(chunk) + "\n\n").getBytes(StandardCharsets.UTF_8)); output.flush();
    }
    public void close() { release.countDown(); server.stop(0); }
  }
}
