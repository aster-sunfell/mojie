package com.mojie.support;

import com.fasterxml.jackson.databind.json.JsonMapper;
import java.net.URI;
import java.net.http.*;
import java.nio.file.*;
import java.util.*;
import org.postgresql.ds.PGSimpleDataSource;

/** Provisions a local test account and provider against its dedicated disposable database. */
public final class BrowserTestAccount {
  public static void main(String[] args) throws Exception {
    var db = new PGSimpleDataSource();
    db.setURL(System.getenv("MOJIE_TEST_JDBC_URL"));
    if (Set.of("mojie", "postgres").contains(db.getDatabaseName()))
      throw new IllegalArgumentException("Use a disposable database");
    db.setUser(System.getenv().getOrDefault("MOJIE_TEST_DB_USER", "mojie"));
    db.setPassword(System.getenv().getOrDefault("MOJIE_TEST_DB_PASSWORD", "mojie_dev_only"));
    String base = args.length > 1 ? args[1] : "http://127.0.0.1:18080/api/v1";
    var json = JsonMapper.builder().build();
    try (var http = HttpClient.newHttpClient()) {
      String cookie = TestAccount.login(db, http, base, false);
      var input =
          Map.of(
              "name",
              "Playwright",
              "baseUrl",
              args.length > 2 ? args[2] : "http://127.0.0.1:18081",
              "apiPath",
              "/v1/messages",
              "modelId",
              "browser-test",
              "contextTokens",
              200000,
              "apiKey",
              "browser-test-key");
      var response =
          http.send(
              HttpRequest.newBuilder(URI.create(base + "/providers"))
                  .header("Cookie", cookie)
                  .header("X-Mojie-Request", "1")
                  .header("Content-Type", "application/json")
                  .POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(input)))
                  .build(),
              HttpResponse.BodyHandlers.ofString());
      if (response.statusCode() != 200) throw new IllegalStateException(response.body());
      var state =
          Map.of(
              "cookies",
              List.of(
                  Map.of(
                      "name",
                      "mojie_session",
                      "value",
                      cookie.split("=", 2)[1],
                      "domain",
                      "127.0.0.1",
                      "path",
                      "/",
                      "httpOnly",
                      true,
                      "secure",
                      false,
                      "sameSite",
                      "Lax",
                      "expires",
                      -1)),
              "origins",
              List.of());
      Files.writeString(Path.of(args[0]), json.writeValueAsString(state));
    }
  }
}
