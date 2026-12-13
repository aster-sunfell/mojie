package com.mojie.support;

import static com.mojie.support.RuntimeFixture.FAST_TIMING;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.json.JsonMapper;
import java.io.IOException;
import java.net.*;
import java.net.http.*;
import java.nio.file.*;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/**
 * Runs the packaged backend in its own JVM, retaining the schema, keys and session across restarts.
 */
public final class BackendProcess implements AutoCloseable {
  private static final JsonMapper JSON = JsonMapper.builder().build();
  private final ProcessBuilder builder;
  private final Path log;
  private final String base;
  private final HttpClient http;
  private final TestDatabase db;
  private final String modelUrl;
  private Process process;
  private String cookie;

  public BackendProcess(Path dir, TestDatabase db, HttpClient http, String modelUrl)
      throws Exception {
    this.http = http;
    this.db = db;
    this.modelUrl = modelUrl;
    var source = db.postgres();
    log = dir.resolve("backend.log");
    int port;
    try (var socket = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) {
      port = socket.getLocalPort();
    }
    base = "http://127.0.0.1:" + port + "/api/v1";
    builder =
        new ProcessBuilder(
                Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-XX:TieredStopAtLevel=1",
                "-jar",
                System.getProperty("mojie.test.jar"),
                "--server.address=127.0.0.1",
                "--server.port=" + port,
                "--mojie.session.secure=false",
                "--mojie.provider.key-file=" + TestAccount.keys(dir),
                "--mojie.provider.allowed-origins=" + modelUrl,
                "--mojie.reply-jobs.lease-duration=" + FAST_TIMING.leaseDuration(),
                "--mojie.reply-jobs.heartbeat-interval=" + FAST_TIMING.heartbeatInterval(),
                "--mojie.reply-jobs.sweep-interval=" + FAST_TIMING.sweepInterval(),
                "--mojie.reply-jobs.poll-interval=" + FAST_TIMING.pollInterval(),
                "--mojie.reply-jobs.retry-delay=" + FAST_TIMING.retryDelay())
            .directory(dir.toFile())
            .redirectErrorStream(true)
            .redirectOutput(ProcessBuilder.Redirect.appendTo(log.toFile()));
    builder.environment().put("SPRING_DATASOURCE_URL", source.getURL());
    builder.environment().put("SPRING_DATASOURCE_USERNAME", source.getUser());
    builder.environment().put("SPRING_DATASOURCE_PASSWORD", source.getPassword());
  }

  public void start() throws Exception {
    launch();
    cookie = TestAccount.login(db.source(), http, base, false);
    post(
        "/providers",
        Map.of(
            "name",
            "Test",
            "baseUrl",
            modelUrl,
            "apiPath",
            "/v1/messages",
            "modelId",
            "browser-test",
            "contextTokens",
            200000,
            "apiKey",
            "test-key"));
  }

  public void restartForcibly() throws Exception {
    stop();
    launch();
  }

  private void launch() throws Exception {
    process = builder.start();
    long deadline = System.nanoTime() + Duration.ofSeconds(30).toNanos();
    while (process.isAlive() && System.nanoTime() < deadline) {
      try {
        if ("UP".equals(get("/health").path("status").asText())) return;
      } catch (IOException starting) {
        // The HTTP listener is not ready yet.
      }
      Thread.sleep(100);
    }
    throw new AssertionError("Backend failed to start\n" + Files.readString(log));
  }

  public JsonNode get(String path) throws Exception {
    return JSON.readTree(request("GET", path, null)).required("data");
  }

  public JsonNode post(String path, Object body) throws Exception {
    return JSON.readTree(request("POST", path, body)).required("data");
  }

  public String request(String method, String path, Object body) throws Exception {
    var request =
        HttpRequest.newBuilder(URI.create(base + path))
            .timeout(Duration.ofSeconds(8))
            .header("X-Mojie-Request", "1");
    if (cookie != null) request.header("Cookie", cookie);
    if (body != null) request.header("Content-Type", "application/json");
    request.method(
        method,
        body == null
            ? HttpRequest.BodyPublishers.noBody()
            : HttpRequest.BodyPublishers.ofString(JSON.writeValueAsString(body)));
    var response = http.send(request.build(), HttpResponse.BodyHandlers.ofString());
    if (response.statusCode() / 100 != 2)
      throw new AssertionError(
          method + " " + path + " " + response.statusCode() + " " + response.body());
    return response.body();
  }

  @Override
  public void close() throws InterruptedException {
    stop();
  }

  private void stop() throws InterruptedException {
    if (process != null && !process.destroyForcibly().waitFor(10, TimeUnit.SECONDS))
      throw new AssertionError("Failed to stop test backend");
  }
}
