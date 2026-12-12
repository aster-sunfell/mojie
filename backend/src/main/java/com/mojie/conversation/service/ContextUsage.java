package com.mojie.conversation.service;

import static com.mojie.common.model.JsonSupport.*;

import com.mojie.agent.service.loop.LoopLimits;
import com.mojie.agent.service.port.ModelGateway.*;
import com.mojie.conversation.model.*;
import com.mojie.conversation.repository.ConversationRepository;
import java.nio.charset.StandardCharsets;
import java.util.*;

/** Read-only projection of the next request, before drafts or new compaction. */
public final class ContextUsage {
  public record Preview(Map<String, Integer> groups, String countingMethod, Long inputLimit,
      Long characterBudget, int inputBytes, int inputCharacters, boolean canCompact) {}

  record Source(String project, List<Map<String, Object>> directory, ConversationSummary summary,
      List<ProtocolMessage> rows, String previousModel) {}

  static Source read(String project, Conversation conversation, ConversationRepository repo,
      List<Map<String, Object>> directory) {
    if (conversation == null) return new Source(project, directory, null, List.of(), null);
    String id = conversation.id();
    var summary = repo.summary(id, conversation.lastSeq());
    var rows = repo.history(id, conversation.lastSeq(), summary == null ? 0 : summary.coveredSeq());
    return new Source(project, directory, summary, rows, repo.lastModel(id));
  }

  private final TokenCounter counter;
  private final Map<String, Integer> groups = new LinkedHashMap<>();
  private final Map<String, String> toolsByCall = new HashMap<>();

  private ContextUsage(TokenCounter counter) {
    this.counter = counter;
    for (String group : List.of("system", "skills", "tools", "resources", "user", "assistant", "summary", "overhead"))
      groups.put(group, 0);
  }

  static Preview preview(Source source, String schema, String model, Map<String, Object> limits,
      TokenCounter counter) {
    var history = ContextBuilder.history(source.rows());
    var messages = ContextBuilder.assemble(source.summary(), history, "");
    var tools = Arrays.asList(JSON.convertValue(tree(schema), ToolSpec[].class));
    var system = ContextBuilder.system(ConversationService.PROMPT, source.project(), source.directory(), List.of());
    var usage = new ContextUsage(counter);
    usage.add("system", ContextBuilder.system(ConversationService.PROMPT, source.project(), List.of(), List.of()));
    for (var skill : source.directory()) usage.add("skills", encode(skill));
    for (var tool : tools) usage.add("tools", encode(tool));
    if (source.summary() != null) usage.add("summary", encode(messages.getFirst().content()));
    for (Message message : history.messages()) usage.message(message);
    // Approximate role markers and separators, including the pending user turn.
    usage.groups.merge("overhead", 4 * messages.size() + 3, Integer::sum);

    Long inputLimit = null, characterBudget = null;
    int inputBytes = 0, inputCharacters = 0;
    if (limits.get("contextWindowTokens") instanceof Number window
        && limits.get("maxOutputTokens") instanceof Number output) {
      inputLimit = Math.max(0, ContextBuilder.inputBudget(window.intValue(), output.intValue()));
      characterBudget = Math.max(0, ContextBuilder.characterBudget(output.intValue()));
      // The existing request guard also considers serialized bytes and code points.
      var request = new Request(system, messages, tools, model, output.intValue(), LoopLimits.DEFAULT_MAX_REQUEST_MILLIS);
      String serialized = encode(request);
      inputBytes = serialized.getBytes(StandardCharsets.UTF_8).length;
      inputCharacters = serialized.codePointCount(0, serialized.length());
    }
    return new Preview(usage.groups, counter == TokenCounter.ESTIMATE ? "ESTIMATED" : "LOCAL",
        inputLimit, characterBudget, inputBytes, inputCharacters,
        source.rows().stream().map(ProtocolMessage::turnSeq).distinct().limit(3).count() > 2);
  }

  private void add(String group, String text) {
    if (!text.isEmpty()) groups.merge(group, counter.count(text), Integer::sum);
  }

  private void message(Message message) {
    for (ContentPart part : message.content()) {
      switch (part) {
        case TextPart text -> add("assistant".equals(message.role()) ? "assistant" : "user", text.text());
        case ToolCall call -> {
          toolsByCall.put(call.id(), call.name());
          add("tools", encode(call));
        }
        case ToolReply reply -> {
          String name = toolsByCall.remove(reply.callId());
          String group = !Boolean.TRUE.equals(reply.result().get("success")) ? "tools" : switch (name) {
            case "read_skill", "read_skill_file" -> "skills";
            case "read_chapter", "read_settings", "list_chapters", "search_chapters",
                "list_settings", "search_settings", "read_project" -> "resources";
            case null, default -> "tools";
          };
          add(group, encode(reply.result()));
        }
        case OpaquePart block -> add("overhead", encode(block));
      }
    }
  }
}
