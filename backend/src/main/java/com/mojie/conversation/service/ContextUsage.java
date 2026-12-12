package com.mojie.conversation.service;

import static com.mojie.common.model.JsonSupport.*;

import com.fasterxml.jackson.databind.JsonNode;
import com.mojie.agent.service.loop.LoopLimits;
import com.mojie.agent.service.port.ModelGateway.*;
import com.mojie.conversation.model.*;
import com.mojie.conversation.repository.ConversationRepository;
import java.nio.charset.StandardCharsets;
import java.util.*;

/** Read-only projection of the next request before draft text and any new compaction. */
public final class ContextUsage {
  public record Preview(int windowTokens, int outputReserve, int safetyReserve,
      int inputBytes, int inputCharacters, int characterBudget, boolean canCompact,
      Map<String, Map<String, Integer>> groups, ConversationRepository.Usage usage) {}

  private final Map<String, Map<String, Integer>> groups = new LinkedHashMap<>();
  private final Map<String, ToolCall> calls = new HashMap<>();
  private final Map<String, String> names = new HashMap<>();

  static Preview preview(String project, Conversation conversation, ConversationRepository repo,
      List<Map<String, Object>> directory, String schema, String model, int window, int output) {
    var summary = conversation == null ? null : repo.summary(conversation.id(), conversation.lastSeq());
    long through = summary == null ? 0 : summary.coveredSeq();
    List<ProtocolMessage> rows = conversation == null ? List.of()
        : repo.history(conversation.id(), conversation.lastSeq(), through);
    var history = ContextBuilder.history(rows);
    var messages = ContextBuilder.assemble(summary, history, "");
    var tools = Arrays.asList(JSON.convertValue(tree(schema), ToolSpec[].class));
    String prompt = ConversationService.PROMPT;
    String system = ContextBuilder.system(prompt, project, directory, List.of());
    var request = new Request(system, messages, tools, model, output, LoopLimits.DEFAULT_MAX_REQUEST_MILLIS);
    String serialized = encode(request);
    var usage = new ContextUsage();
    usage.add("system", "基础指令", prompt);
    usage.add("system", "作品标识与任务格式", ContextBuilder.system("", project, List.of(), List.of()));
    for (var skill : directory) {
      String name = skill.get("name").toString();
      usage.names.put(skill.get("skillId").toString(), name);
      usage.add("skills", "目录 · " + name, encode(skill));
    }
    for (var tool : tools) usage.add("tools", "定义 · " + tool.name(), encode(tool));
    if (summary != null) usage.add("summary", "压缩后的历史", encode(messages.getFirst().content()));
    for (Message message : history.messages()) usage.message(message);
    usage.groups.computeIfAbsent("overhead", k -> new LinkedHashMap<>()).put("消息角色及分隔符", 4 * messages.size() + 3);
    return new Preview(window, output, 4096, serialized.getBytes(StandardCharsets.UTF_8).length,
        serialized.codePointCount(0, serialized.length()), 200000 - 4 * output,
        rows.stream().map(ProtocolMessage::turnSeq).distinct().limit(3).count() > 2,
        usage.groups, conversation == null ? null : repo.usage(conversation.id(), through));
  }

  // Approximate mixed Chinese/Latin text. This is not the byte bound used to admit requests.
  private void add(String group, String label, String value) {
    if (value.isEmpty()) return;
    int units = value.codePoints().map(c -> c < 128 ? 1 : 4).sum();
    groups.computeIfAbsent(group, k -> new LinkedHashMap<>()).merge(label, (units + 3) / 4, Integer::sum);
  }

  private void message(Message message) {
    for (ContentPart part : message.content()) {
      switch (part) {
        case TextPart text -> {
          if ("assistant".equals(message.role())) add("assistant", "历史回复", text.text());
          else if (text.text().startsWith("引用 · ")) {
            int end = text.text().lastIndexOf("\n\n");
            add("user", "历史引用", end < 0 ? text.text() : text.text().substring(0, end));
            if (end >= 0) add("user", "历史输入", text.text().substring(end));
          } else add("user", "历史输入", text.text());
        }
        case ToolCall call -> {
          calls.put(call.id(), call);
          add("tools", "调用 · " + call.name(), encode(call));
        }
        case ToolReply reply -> result(reply);
        case OpaquePart block -> add("overhead", "协议数据", encode(block));
      }
    }
  }

  private void result(ToolReply reply) {
    var call = calls.remove(reply.callId());
    String name = call == null ? "其他" : call.name();
    JsonNode data = JSON.valueToTree(reply.result().get("data"));
    if (!Boolean.TRUE.equals(reply.result().get("success"))) {
      add("tools", "返回 · " + name, encode(reply.result()));
      return;
    }
    switch (name) {
      case "read_skill", "read_skill_file" -> {
        String id = call.arguments().path("skillId").asText();
        String file = call.arguments().path("relativePath").asText("SKILL.md");
        add("skills", names.getOrDefault(id, "历史 Skill") + " · " + file, encode(data));
      }
      case "read_chapter" -> resource("章节", data);
      case "read_settings" -> data.path("settings").forEach(item -> resource("设定", item));
      case "list_chapters", "search_chapters", "list_settings", "search_settings", "read_project" ->
          add("resources", "目录与检索 · " + name, encode(data));
      default -> add("tools", "返回 · " + name, encode(data));
    }
  }

  private void resource(String kind, JsonNode item) {
    add("resources", kind + " · " + item.path("title").asText() + " v" + item.path("version").asText(), encode(item));
  }
}
