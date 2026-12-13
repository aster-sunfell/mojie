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
    var source = ContextUsage.read("p", null, null, List.of(entry));
    var preview = ContextUsage.preview(source, "[]", null, Map.of(), TokenCounter.ESTIMATE);
    assertNull(preview.inputLimit());
    assertEquals("ESTIMATED", preview.countingMethod());
    assertEquals(8, preview.groups().size());
    assertEquals(0, preview.groups().get("user"));
    assertTrue(preview.groups().get("system") > 0);
    assertTrue(preview.groups().get("skills") > 0);
    assertFalse(encode(preview).contains("私有说明"));
    assertFalse(encode(preview).contains("人物"));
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
          case "lastModel" -> "old-model";
          default -> throw new AssertionError("Unexpected write or query " + method);
        });
    var source = ContextUsage.read("p", conversation, repo, List.of());
    assertEquals("old-model", source.previousModel());
    var preview = ContextUsage.preview(source, "[]", "m",
        Map.of("contextWindowTokens", 128000, "maxOutputTokens", 16000), TokenCounter.ESTIMATE);
    assertEquals(107904L, preview.inputLimit());
    assertTrue(preview.groups().get("summary") > 0);
    assertEquals(0, preview.groups().get("tools"));
    assertEquals(4, preview.groups().get("user"));

    assertFalse(encode(preview).contains("早期对话原文摘要"));
    assertFalse(encode(preview).contains("检查章节"));
  }

  @Test
  void toolDataIsCountedOnceInItsOwnCategory() {
    var rows = List.of(
        new ProtocolMessage("a", "j", 1, "ASSISTANT", tree("""
            [{"type":"tool_call","id":"x","name":"read_chapter","arguments":{}},
             {"type":"tool_call","id":"y","name":"read_skill","arguments":{}}]"""),
            null, null, "SUCCEEDED", "TOOL_CALLS", 1),
        new ProtocolMessage("b", "j", 2, "TOOL", tree("""
            {"success":true,"data":{"title":"私有章节"}}"""), "x", "1", "SUCCEEDED", null, 1),
        new ProtocolMessage("c", "j", 3, "TOOL", tree("""
            {"success":true,"data":{"name":"私有技能"}}"""), "y", "2", "SUCCEEDED", null, 1));
    var source = new ContextUsage.Source("p", List.of(), null, rows, "m");
    var preview = ContextUsage.preview(source, "[]", "m", Map.of(), text -> 1);
    assertEquals("LOCAL", preview.countingMethod());
    assertEquals(2, preview.groups().get("tools"));
    assertEquals(1, preview.groups().get("skills"));
    assertEquals(1, preview.groups().get("resources"));
    assertFalse(encode(preview).contains("私有"));
  }
}
