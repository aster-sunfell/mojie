package com.mojie.agent.service;

import static com.mojie.common.model.JsonSupport.*;
import static org.junit.jupiter.api.Assertions.*;

import com.mojie.agent.model.*;
import com.mojie.agent.model.AuthorReplyDetail;
import java.util.List;
import org.junit.jupiter.api.Test;

class AuthorReplyTest {
  private static final String PRIVATE = "private-canary";

  private static ReplyJobStep step(
      String tool, String status, String args, String result, int call) {
    return new ReplyJobStep(
        PRIVATE + call,
        PRIVATE,
        tool,
        tree(args),
        tree(result),
        PRIVATE,
        status,
        PRIVATE,
        null,
        null,
        call,
        null);
  }

  @Test
  void authorActivitiesOnlyIncludeSelectedFactsAndStopTimingBeforeTheAnswer() {
    var job =
        new ReplyJobSnapshot(
            "job",
            PRIVATE,
            PRIVATE,
            "SUCCEEDED",
            false,
            null,
            "2026-01-01T01:00:00Z",
            "2026-01-01T01:01:20Z",
            "2026-01-01T01:00:47Z",
            "回答",
            null,
            PRIVATE,
            4,
            3,
            1000,
            9,
            null,
            PRIVATE,
            tree("{}"));
    var steps =
        List.of(
            step(
                "read_chapter",
                "SUCCEEDED",
                "{}",
                """
                {"data":{"title":"深水","version":12,"content":"private-canary"}}
                """,
                1),
            step(
                "search_settings",
                "SUCCEEDED",
                """
                {"keyword":"船","limit":20,"cursor":"private-canary"}
                """,
                """
                {"data":{"items":[{"excerpt":"private-canary"}],"hasMore":true}}
                """,
                2),
            step(PRIVATE, "FAILED", "{}", "{}", 3));
    var comments = List.of(new ReplyJobActivity(PRIVATE, 1, "先核对章节。"));
    var snapshot = AuthorReply.project(job, comments, steps, null, List.of());
    assertEquals(47000L, snapshot.processDurationMs());
    assertEquals(
        List.of("先核对章节。", "已阅读《深水》", "已搜索设定：“船” · 本次找到 1 处匹配", "未完成：处理请求"),
        snapshot.activities().stream().map(AuthorReplyDetail.Activity::text).toList());
    assertEquals(List.of("这次处理未能完成。"), snapshot.activities().getLast().details());
    assertFalse(encode(snapshot).contains(PRIVATE));
    assertFalse(encode(snapshot).contains("version"));
  }

  @Test
  void replayRejectsUnknownEventTypesAndDiscardsUnrecognizedPayloadFields() {
    var payload =
        tree(
            """
            {"callIndex":2,"text":"公开进展","reasoning":"private-canary","toolName":"private-canary"}
            """);
    assertNull(
        ReplyJobEventQueryService.forAuthor("job", new ReplyJobEvent(1, PRIVATE, payload, null)));
    var delta =
        ReplyJobEventQueryService.forAuthor(
            "job", new ReplyJobEvent(2, "model.text.delta", payload, null));
    assertEquals(
        tree(encode(new AuthorReplyDetail.ReplyDraft(AuthorReply.publicId("job", "text/2"), "公开进展"))),
        tree(encode(delta.payload())));
    var notice =
        ReplyJobEventQueryService.forAuthor(
            "job", new ReplyJobEvent(3, "tool.finished", payload, null));
    assertEquals("activity.updated", notice.type());
    assertEquals("{}", encode(notice.payload()));
  }
}
