package com.mojie.conversation.service;

import static com.mojie.common.model.JsonSupport.*;
import static org.junit.jupiter.api.Assertions.*;

import com.mojie.conversation.model.*;
import com.mojie.conversation.repository.ConversationRepository;
import java.lang.reflect.Proxy;
import java.util.*;
import org.junit.jupiter.api.Test;

class ContextUsageTest {
  @Test
  void draftHasNoConversationAndNeverReturnsPromptOrSkillText() {
    var entry = Map.<String, Object>of("skillId", "s", "name", "人物", "description", "私有说明");
    var preview = ContextUsage.preview("p", null, null, List.of(entry), "[]", "m", 128000, 16000);
    assertNull(preview.usage());
    assertTrue(preview.groups().get("system").get("基础指令") > 0);
    assertTrue(preview.groups().get("skills").get("目录 · 人物") > 0);
    assertFalse(encode(preview).contains("私有说明"));
    assertFalse(encode(preview).contains("You are Mojie"));
  }

  @Test
  void summaryReplacesCoveredHistoryAndIgnoresUnpairedToolCalls() {
    var conversation = new Conversation("c", "p", "标题", null, null, 10, 1, null, null, null, 0, 0);
    var repo = (ConversationRepository) Proxy.newProxyInstance(getClass().getClassLoader(),
        new Class<?>[]{ConversationRepository.class}, (proxy, method, args) -> switch (method.getName()) {
          case "summary" -> new ConversationSummary("s", 8, "早期对话原文摘要");
          case "history" -> {
            assertArrayEquals(new Object[]{"c", 10L, 8L}, args);
            yield List.of(
                new ProtocolMessage("u", "j", 1, "USER", tree("""
                    [{"type":"text","text":"检查章节"}]"""), null, null, "SUCCEEDED", null, 9),
                new ProtocolMessage("a", "j", 2, "ASSISTANT", tree("""
                    [{"type":"tool_call","id":"x","name":"read_chapter","arguments":{}}]"""),
                    null, null, "SUCCEEDED", "TOOL_CALLS", 9));
          }
          case "usage" -> new ConversationRepository.Usage(10L, 1L, 10L, 1L, 1, 1, 1, 4);
          default -> throw new AssertionError("Unexpected write or query " + method);
        });
    var preview = ContextUsage.preview("p", conversation, repo, List.of(), "[]", "m", 128000, 16000);
    assertTrue(preview.groups().containsKey("summary"));
    assertFalse(preview.groups().containsKey("tools"));
    assertEquals(4, preview.groups().get("user").get("历史输入"));
    assertEquals(4, preview.usage().summarizedTurns());
    assertFalse(encode(preview).contains("早期对话原文摘要"));
    assertFalse(encode(preview).contains("检查章节"));
  }
}
