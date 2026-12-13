package com.mojie.content;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.JsonNode;
import com.mojie.MojieApplication;
import com.mojie.support.TestAccount;
import com.mojie.support.TestDatabase;
import java.net.http.HttpClient;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.web.servlet.context.ServletWebServerApplicationContext;
import org.springframework.web.client.RestClient;

class ContentHttpIT {
  @Test
  void authenticatedChapterAndSettingRequestsPreserveContentAcrossPagesAndRevisions(
      @TempDir Path dir) throws Exception {
    try (var db = new TestDatabase();
        var http = HttpClient.newHttpClient()) {
      var source = db.postgres();
      try (var app =
          (ServletWebServerApplicationContext)
              new SpringApplication(MojieApplication.class)
                  .run(
                      "--server.port=0",
                      "--server.address=127.0.0.1",
                      "--logging.level.root=ERROR",
                      "--spring.datasource.url=" + source.getURL(),
                      "--spring.datasource.username=" + source.getUser(),
                      "--spring.datasource.password=" + source.getPassword(),
                      "--mojie.provider.key-file=" + TestAccount.keys(dir))) {
        String base = "http://127.0.0.1:" + app.getWebServer().getPort() + "/api/v1";
        var api =
            RestClient.builder()
                .baseUrl(base)
                .defaultHeader("Cookie", TestAccount.login(source, http, base, false))
                .defaultHeader("X-Mojie-Request", "1")
                .build();
        String project = "/projects/" + create(api, "/projects", Map.of("title", "分页与正文"));
        String chapters = project + "/chapters";
        String settings = project + "/settings";
        var chapterIds = new HashSet<String>();
        var settingIds = new HashSet<String>();
        for (int i = 1; i <= 100; i++)
          chapterIds.add(create(api, chapters, Map.of("title", "第 " + i + " 章")));
        for (int i = 1; i <= 200; i++)
          settingIds.add(
              create(api, settings, Map.of("type", "WORLD", "title", "设定 " + i, "content", "正文")));
        assertEquals(100, chapterIds.size());
        assertEquals(200, settingIds.size());
        assertPages(api, chapters, chapterIds);
        assertPages(api, settings, settingIds);
        assertTextRoundTrip(api, "/chapters/" + chapterIds.iterator().next());
      }
    }
  }

  private static String create(RestClient api, String path, Map<String, String> body) {
    return api.post()
        .uri(path)
        .body(body)
        .retrieve()
        .body(JsonNode.class)
        .required("data")
        .required("id")
        .asText();
  }

  private static JsonNode get(RestClient api, String path) {
    return api.get().uri(path).retrieve().body(JsonNode.class).required("data");
  }

  private static void assertPages(RestClient api, String path, Set<String> expected) {
    var seen = new HashSet<String>();
    String cursor = "";
    while (seen.size() < expected.size()) {
      var page = get(api, path + "?limit=50" + cursor);
      assertEquals(50, page.required("items").size());
      for (var item : page.get("items"))
        assertTrue(seen.add(item.required("id").asText()), "Duplicate ID in " + path);
      var next = page.required("nextCursor");
      if (seen.size() == expected.size()) assertTrue(next.isNull());
      else {
        assertTrue(next.isTextual() && !next.asText().isBlank());
        cursor = "&cursor=" + next.asText();
      }
    }
    assertEquals(expected, seen);
  }

  private static void assertTextRoundTrip(RestClient api, String chapter) {
    String input = "\r\n中文😀\r\n\r\n第二段🚀\r第三行\r\n\r\n";
    String expected = "\n中文😀\n\n第二段🚀\n第三行\n\n";
    for (int version : new int[] {1, 2}) {
      var saved =
          api.put()
              .uri(chapter + "/content")
              .body(Map.of("content", input, "expectedVersion", version))
              .retrieve()
              .body(JsonNode.class)
              .required("data");
      assertEquals(2, saved.required("version").asInt());
      assertEquals(expected, saved.required("content").asText());
    }
    var current = get(api, chapter);
    assertEquals(2, current.required("version").asInt());
    assertEquals(expected, current.required("content").asText());
    assertEquals(expected, get(api, chapter + "/revisions/2").required("content").asText());
    var history = get(api, chapter + "/revisions?limit=50");
    assertEquals(2, history.required("items").size());
    assertTrue(history.required("nextCursor").isNull());
  }
}
