package com.mojie.agent.service;

import com.fasterxml.jackson.databind.json.JsonMapper;
import com.mojie.agent.model.ReplyJobRecord;
import com.mojie.agent.repository.*;
import com.mojie.agent.service.loop.*;
import com.mojie.agent.service.port.ModelGateway.*;
import com.mojie.agent.service.tool.AgentTool;
import com.mojie.agent.service.tool.AgentTool.Evidence;
import com.mojie.common.transaction.TransactionRunner;
import java.util.*;

public final class ReplyJobTraceService implements LoopTrace {
  private final ReplyJobRepository replyJobs;
  private final ReplyJobTraceRepository trace;
  private final ReplyJobEventRepository events;
  private final TransactionRunner transactions;
  private final JsonMapper json = JsonMapper.builder().build();

  public ReplyJobTraceService(
      ReplyJobRepository replyJobs,
      ReplyJobTraceRepository trace,
      ReplyJobEventRepository events,
      TransactionRunner transactions) {
    this.replyJobs = replyJobs;
    this.trace = trace;
    this.events = events;
    this.transactions = transactions;
  }

  @Override
  public void modelStarted(String replyJobId, int callIndex, List<Long> inputs) {
    transactions.required(
        () -> {
          requireActive(replyJobId);
          if (inputs.isEmpty() || new HashSet<>(inputs).size() != inputs.size())
            throw new IllegalStateException("Invalid model input message sequence");
          if (trace.countInputMessages(replyJobId, inputs) != inputs.size())
            throw new IllegalStateException("Model input message is not committed");
          Integer reserved = trace.reserveModelCall(replyJobId, LoopLimits.defaults().maxModelCalls());
          if (reserved == null || reserved != callIndex)
            throw new IllegalStateException("Model call budget changed");
          requireOne(trace.insertModelCall(replyJobId, callIndex, inputs));
          append(
              replyJobId,
              "model.started",
              Map.of("callIndex", com.mojie.common.security.UserScope.storedCallIndex(callIndex)));
          return null;
        });
  }

  @Override
  public void modelRequest(
      String replyJobId,
      int index,
      List<Long> inputs,
      Request request,
      List<String> history,
      String phase) {
    transactions.required(
        () -> {
          modelStarted(replyJobId, index, inputs);
          trace.snapshot(replyJobId, index, encode(request), history, inputs, phase);
          return null;
        });
  }

  @Override
  public long modelFinished(String replyJobId, int callIndex, Response response) {
    return transactions.required(
        () -> {
          requireActive(replyJobId);
          UUID id = callId(replyJobId, callIndex);
          requireOne(
              trace.completeModelCall(
                  id,
                  response.finishReason().name(),
                  response.rawFinishReason(),
                  response.providerRequestId(),
                  response.usage() == null ? null : encode(response.usage())));
          long seq = trace.nextMessageSequence(replyJobId);
          requireOne(
              trace.insertMessage(
                  replyJobId, seq, "ASSISTANT", encode(content(response.content())), id, null, null));
          append(
              replyJobId,
              "model.finished",
              Map.of(
                  "callIndex",
                  com.mojie.common.security.UserScope.storedCallIndex(callIndex),
                  "status",
                  "SUCCEEDED",
                  "finishReason",
                  response.finishReason().name()));
          return seq;
        });
  }

  @Override
  public void modelText(String replyJobId, int callIndex, String text) {
    if (text == null || text.isEmpty()) return;
    transactions.required(
        () -> {
          requireActive(replyJobId);
          long seq =
              append(
                  replyJobId,
                  "model.text.delta",
                  Map.of(
                      "callIndex",
                      com.mojie.common.security.UserScope.storedCallIndex(callIndex),
                      "text",
                      text));
          requireOne(trace.appendOutput(replyJobId, callIndex, text, seq));
          return null;
        });
  }

  @Override
  public long modelFailed(String replyJobId, int callIndex, String code, String detail) {
    return transactions.required(
        () -> {
          requireActive(replyJobId);
          requireOne(trace.failModelCall(callId(replyJobId, callIndex), code, detail));
          return append(
              replyJobId,
              "model.finished",
              Map.of(
                  "callIndex",
                  com.mojie.common.security.UserScope.storedCallIndex(callIndex),
                  "status",
                  "FAILED",
                  "errorCode",
                  code));
        });
  }

  @Override
  public String toolStarted(String replyJobId, int callIndex, ToolCall call) {
    return transactions.required(
        () -> {
          requireActive(replyJobId);
          UUID callId = callId(replyJobId, callIndex);
          if (trace.reserveToolCall(replyJobId, LoopLimits.defaults().maxToolCalls()) == null)
            throw new IllegalStateException("Tool call budget changed");
          UUID executionId = UUID.randomUUID();
          requireOne(
              trace.insertStep(
                  executionId,
                  replyJobId,
                  callId,
                  call.id(),
                  call.name(),
                  call.arguments() == null ? null : encode(call.arguments())));
          append(
              replyJobId,
              "tool.started",
              Map.of(
                  "callIndex",
                  com.mojie.common.security.UserScope.storedCallIndex(callIndex),
                  "toolExecutionId",
                  executionId.toString(),
                  "toolName",
                  call.name()));
          return executionId.toString();
        });
  }

  @Override
  public long toolFinished(
      String replyJobId,
      int callIndex,
      ToolCall call,
      String executionId,
      AgentTool.ToolResult result,
      String wireJson,
      int cumulativeCodePoints,
      boolean returnedToModel) {
    return transactions.required(
        () -> {
          requireActive(replyJobId);
          UUID callId = callId(replyJobId, callIndex);
          requireOne(
              trace.completeStep(
                  replyJobId,
                  executionId,
                  callId,
                  call.id(),
                  result.success() ? "SUCCEEDED" : "FAILED",
                  wireJson,
                  result.error() == null ? null : result.error().code()));
          for (Evidence evidence : result.evidence()) {
            boolean chapter = "CHAPTER".equals(evidence.resourceType());
            boolean setting = "SETTING".equals(evidence.resourceType());
            if (!chapter && !setting)
              throw new IllegalArgumentException("Unknown evidence resource type");
            requireOne(
                trace.insertEvidence(
                    replyJobId,
                    executionId,
                    evidence.kind(),
                    chapter ? evidence.resourceId() : null,
                    chapter ? Integer.parseInt(evidence.version()) : null,
                    setting ? evidence.resourceId() : null,
                    evidence.line(),
                    evidence.codePointOffset(),
                    setting ? evidence.version() : null));
          }
          long seq = -1;
          if (returnedToModel) {
            requireOne(
                trace.updateToolText(
                    replyJobId,
                    cumulativeCodePoints - wireJson.codePointCount(0, wireJson.length()),
                    cumulativeCodePoints));
            seq = trace.nextMessageSequence(replyJobId);
            requireOne(
                trace.insertMessage(
                    replyJobId, seq, "TOOL", wireJson, callId, call.id(), UUID.fromString(executionId)));
          }
          Map<String, Object> payload = new LinkedHashMap<>();
          payload.put("toolExecutionId", executionId);
          payload.put("toolName", call.name());
          payload.put("status", result.success() ? "SUCCEEDED" : "FAILED");
          payload.put("returnedToModel", returnedToModel);
          if (result.error() != null) payload.put("errorCode", result.error().code());
          append(replyJobId, "tool.finished", payload);
          return seq;
        });
  }

  @Override
  public void toolAborted(String replyJobId, int callIndex, ToolCall call, String reason) {
    transactions.required(
        () -> {
          Objects.requireNonNull(replyJobs.lockReplyJob(null, replyJobId), "Reply job unavailable");
          requireOne(
              trace.insertAbortedStep(
                  replyJobId,
                  callId(replyJobId, callIndex),
                  call.id(),
                  call.name(),
                  call.arguments() == null ? null : encode(call.arguments()),
                  reason));
          return null;
        });
  }

  private void requireActive(String replyJobId) {
    ReplyJobRecord state = Objects.requireNonNull(replyJobs.lockReplyJob(null, replyJobId), "Reply job unavailable");
    if (!"RUNNING".equals(state.status()) || state.cancelRequested())
      throw new IllegalStateException("Reply job is no longer active");
  }

  private UUID callId(String replyJobId, int index) {
    return Objects.requireNonNull(trace.modelCallId(replyJobId, index), "Model call unavailable");
  }

  private long append(String replyJobId, String type, Object payload) {
    long seq = events.nextSequence(replyJobId);
    requireOne(events.insert(replyJobId, seq, type, encode(payload)));
    return seq;
  }

  private static List<Map<String, Object>> content(List<ContentPart> parts) {
    List<Map<String, Object>> serialized = new ArrayList<>();
    for (ContentPart part : parts) {
      if (part instanceof TextPart text)
        serialized.add(Map.of("type", "text", "text", text.text()));
      else if (part instanceof ToolCall call)
        serialized.add(
            Map.of(
                "type",
                "tool_call",
                "id",
                call.id(),
                "name",
                call.name(),
                "arguments",
                call.arguments() == null ? Map.of() : call.arguments()));
      else if (part instanceof OpaquePart opaque)
        serialized.add(Map.of("type", "opaque", "block", opaque.providerBlock()));
      else throw new IllegalArgumentException("Unexpected response part");
    }
    return serialized;
  }

  private String encode(Object value) {
    try {
      return json.writeValueAsString(value);
    } catch (Exception e) {
      throw new IllegalStateException("Cannot serialize job record", e);
    }
  }

  private static void requireOne(int count) {
    if (count != 1) throw new IllegalStateException("Reply job record changed concurrently");
  }
}
