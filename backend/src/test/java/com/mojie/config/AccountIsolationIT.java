package com.mojie.config;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.mojie.MojieApplication;
import com.mojie.common.error.BusinessException;
import com.mojie.common.security.UserScope;
import com.mojie.infrastructure.model.ProviderRuntime;
import com.mojie.support.*;
import java.net.URI;
import java.net.http.*;
import java.nio.file.Path;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.postgresql.ds.PGSimpleDataSource;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.web.servlet.context.ServletWebServerApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;

class AccountIsolationIT {
  @TempDir Path dir;
  final JsonMapper json = JsonMapper.builder().build();
  String base;
  HttpClient client;

  @Test
  void accountsOwnContentCredentialsAndSessions() throws Exception {
    try (var db = new TestDatabase();
        var http = HttpClient.newHttpClient()) {
      client = http;
      var source = (PGSimpleDataSource) db.source();
      try (var app =
          (ServletWebServerApplicationContext)
              new SpringApplication(MojieApplication.class)
                  .run(
                      "--server.port=0",
                      "--server.address=127.0.0.1",
                      "--logging.level.root=ERROR",
                      "--spring.datasource.url="
                          + source.getURL()
                          + "?currentSchema="
                          + source.getCurrentSchema(),
                      "--spring.datasource.username=" + source.getUser(),
                      "--spring.datasource.password=" + source.getPassword(),
                      "--mojie.provider.key-file=" + TestAccount.keys(dir))) {
        base = "http://127.0.0.1:" + app.getWebServer().getPort() + "/api/v1";
        String alice = TestAccount.login(source, http, base, true),
            bob = TestAccount.login(source, http, base, false);
        expect(401, null, "GET", "/projects", null);
        var csrf =
            client.send(
                HttpRequest.newBuilder(URI.create(base + "/auth/logout"))
                    .header("Cookie", alice)
                    .POST(HttpRequest.BodyPublishers.noBody())
                    .build(),
                HttpResponse.BodyHandlers.ofString());
        assertEquals(403, csrf.statusCode());
        String project =
            expect(201, alice, "POST", "/projects", Map.of("title", "私人作品")).path("id").asText();
        String chapter =
            expect(201, alice, "POST", "/projects/" + project + "/chapters", Map.of("title", "第一章"))
                .path("id")
                .asText();
        assertFalse(expect(200, bob, "GET", "/projects", null).toString().contains(project));
        expect(404, bob, "GET", "/projects/" + project, null);
        expect(404, bob, "GET", "/chapters/" + chapter, null);
        expect(404, bob, "DELETE", "/projects/" + project, null);
        Map<String, Object> input =
            new HashMap<>(
                Map.of(
                    "name",
                    "测试",
                    "baseUrl",
                    "https://api.openai.com",
                    "apiPath",
                    "/v1/chat/completions",
                    "modelId",
                    "model-a",
                    "apiKey",
                    "private-key-1",
                    "contextTokens",
                    32000));
        String id = expect(200, alice, "POST", "/providers", input).asText();
        assertEquals(0, expect(200, bob, "GET", "/providers", null).path("items").size());
        expect(404, bob, "POST", "/providers/" + id + "/test", null);
        expect(404, bob, "POST", "/providers/" + id + "/default", null);
        expect(404, bob, "DELETE", "/providers/" + id, null);
        var jdbc = new JdbcTemplate(source);
        String cipher =
            jdbc.queryForObject("SELECT encode(secret,'escape') FROM tb_provider", String.class);
        assertFalse(cipher.contains("private-key-1"));
        assertFalse(
            expect(200, alice, "GET", "/providers", null).toString().contains("private-key"));
        input.put("revision", 1);
        input.put("apiKey", "");
        input.put("baseUrl", "https://api.anthropic.com");
        expect(400, alice, "PUT", "/providers/" + id, input);
        input.put("baseUrl", "https://api.openai.com");
        input.put("apiKey", "private-key-2");
        input.put("modelId", "model-b");
        expect(200, alice, "PUT", "/providers/" + id, input);
        expect(409, alice, "PUT", "/providers/" + id, input);
        var oldJob = new UserScope.Execution(0, UUID.fromString(id), 1, null, () -> {});
        try (var ignored = UserScope.worker(TestAccount.OWNER, oldJob).bind()) {
          var error = assertThrows(BusinessException.class, app.getBean(ProviderRuntime.class)::selected);
          assertEquals("PROVIDER_CHANGED", error.code());
        }
        assertNotEquals(
            cipher,
            jdbc.queryForObject("SELECT encode(secret,'escape') FROM tb_provider", String.class));
        assertEquals(
            "model-b",
            expect(200, alice, "GET", "/system/capabilities", null).path("modelId").asText());
        assertFalse(
            expect(200, bob, "GET", "/system/capabilities", null)
                .path("agentConfigured")
                .asBoolean());
        expect(204, alice, "DELETE", "/providers/" + id, null);
        assertFalse(
            expect(200, alice, "GET", "/system/capabilities", null)
                .path("agentConfigured")
                .asBoolean());
        jdbc.update("UPDATE tb_user SET enabled=false WHERE id=?", TestAccount.OWNER);
        expect(401, alice, "GET", "/auth/me", null);
        expect(204, bob, "POST", "/auth/logout", null);
        expect(401, bob, "GET", "/auth/me", null);
      }
    }
  }

  private JsonNode expect(int status, String cookie, String method, String path, Object body)
      throws Exception {
    var request = HttpRequest.newBuilder(URI.create(base + path)).header("X-Mojie-Request", "1");
    if (cookie != null) request.header("Cookie", cookie);
    if (body != null) request.header("Content-Type", "application/json");
    var response =
        client.send(
            request
                .method(
                    method,
                    body == null
                        ? HttpRequest.BodyPublishers.noBody()
                        : HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body)))
                .build(),
            HttpResponse.BodyHandlers.ofString());
    assertEquals(status, response.statusCode(), method + " " + path + " " + response.body());
    return response.body().isEmpty() ? null : json.readTree(response.body()).path("data");
  }
}
