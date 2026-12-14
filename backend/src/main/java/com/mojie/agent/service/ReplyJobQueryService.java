package com.mojie.agent.service;

import static com.mojie.common.model.QueryResult.fields;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.databind.node.*;
import com.mojie.agent.model.AuthorReplyDetail;
import com.mojie.agent.model.AuthorReplySummary;
import com.mojie.agent.model.ReplyJobData;
import com.mojie.agent.model.ReplyJobSummary;
import com.mojie.agent.repository.ReplyJobReadRepository;
import com.mojie.common.error.BusinessException;
import com.mojie.common.pagination.*;
import com.mojie.common.transaction.TransactionRunner;
import java.time.OffsetDateTime;
import java.util.*;

public final class ReplyJobQueryService {
  private final ReplyJobReadRepository reads;
  private final TransactionRunner transactions;
  private final PageCursor cursors;
  private final boolean traceEnabled;
  private final JsonMapper json = JsonMapper.builder().build();

  public ReplyJobQueryService(
      ReplyJobReadRepository reads,
      TransactionRunner transactions,
      PageCursor cursors,
      boolean traceEnabled) {
    this.reads = reads;
    this.transactions = transactions;
    this.cursors = cursors;
    this.traceEnabled = traceEnabled;
  }

  public List<Map<String, Object>> list(
      String projectId, String chapterId, String status, int limit) {
    return page(projectId, chapterId, status, null, limit).items();
  }

  public Page<Map<String, Object>> page(
      String projectId, String chapterId, String status, String cursor, int limit) {
    var page = summaries(projectId, chapterId, status, cursor, limit);
    return new Page<>(fields(page.items()), page.nextCursor());
  }

  private Page<ReplyJobSummary> summaries(
      String projectId, String chapterId, String status, String cursor, int limit) {
    if (limit < 1 || limit > 50) throw new IllegalArgumentException("Invalid limit");
    UUID.fromString(projectId);
    if (chapterId != null) UUID.fromString(chapterId);
    String scope = "replyJobs:" + projectId + ":" + chapterId + ":" + status;
    String marker = cursors.decode(scope, cursor);
    String afterTime = null, afterId = null;
    if (marker != null) {
      String[] parts = marker.split("\\|", -1);
      if (parts.length != 2) throw new IllegalArgumentException("Invalid cursor");
      try {
        OffsetDateTime.parse(parts[0]);
        UUID.fromString(parts[1]);
      } catch (RuntimeException e) {
        throw new IllegalArgumentException("Invalid cursor", e);
      }
      afterTime = parts[0];
      afterId = parts[1];
    }
    var rows = reads.page(projectId, chapterId, status, afterTime, afterId, limit + 1);
    if (rows.size() <= limit) return new Page<>(rows, null);
    var items = rows.subList(0, limit);
    var last = items.getLast();
    return new Page<>(items, cursors.encode(scope, last.createdAt() + "|" + last.id()));
  }

  public AuthorReplyDetail authorDetail(String id) {
    return transactions.readSnapshot(() -> {
      var job = reads.scoped(id);
      if (job == null) throw new BusinessException("RESOURCE_NOT_FOUND", "Reply unavailable");
      return AuthorReply.project(job, reads.listActivities(id), reads.listSteps(id), reads.latestReplyDraft(id),
          "SUCCEEDED".equals(job.status()) ? reads.listProposals(id) : List.of());
    });
  }

  public Page<AuthorReplySummary> authorPage(String project, String chapter, String status, String cursor, int limit) {
    var page = summaries(project, chapter, status, cursor, limit);
    return new Page<>(page.items().stream().map(row -> new AuthorReplySummary(
        row.id(), row.status(), row.instruction(), row.createdAt(), row.proposalId(),
        AuthorReply.failure(row.status(), row.errorCode()))).toList(), page.nextCursor());
  }

  public Map<String, Object> detail(String replyJobId) {
    return transactions.readSnapshot(
        () -> {
          Map<String, Object> job = scoped(replyJobId);
          job.put("proposals", fields(reads.listProposals(replyJobId)));
          job.put("steps", fields(reads.listSteps(replyJobId)));
          job.put("activities", fields(reads.listActivities(replyJobId)));
          job.put("replyDraft", fields(reads.latestReplyDraft(replyJobId)));
          job.put("sources", fields(reads.listSources(replyJobId)));
          return job;
        });
  }

  public Map<String, Object> trace(String replyJobId) {
    if (!traceEnabled)
      throw new BusinessException("RESOURCE_NOT_FOUND", "Reply job or proposal unavailable");
    return transactions.readSnapshot(
        () -> {
          Map<String, Object> result = scoped(replyJobId);
          Map<String, Object> selection = fields(reads.modelSelection(replyJobId));
          result.put("modelId", selection.get("modelId"));
          result.put("promptHash", selection.get("promptHash"));
          result.put("toolSchemaHash", selection.get("toolSchemaHash"));
          JsonNode snapshot = (JsonNode) decode(selection.get("configSnapshot").toString());
          Map<String, Object> modelConfig = new LinkedHashMap<>();
          for (String name :
              List.of(
                  "apiPath",
                  "maxOutputTokens",
                  "contextWindowTokens",
                  "contextWindowSource",
                  "contextWindowFetchedAt")) {
            if (snapshot.has(name)) modelConfig.put(name, snapshot.get(name));
          }
          result.put("modelConfig", modelConfig);
          result.put("modelCalls", fields(reads.listModelCalls(replyJobId)));
          List<Map<String, Object>> messages = fields(reads.listMessages(replyJobId));
          for (Map<String, Object> message : messages) redactOpaqueBlocks(message.get("content"));
          result.put("messages", messages);
          result.put("steps", fields(reads.listStepsDetailed(replyJobId)));
          result.put("sources", fields(reads.listSourcesDetailed(replyJobId)));
          return result;
        });
  }

  public Map<String, Object> scoped(String replyJobId) {
    Map<String, Object> value = fields(reads.scoped(replyJobId));
    if (value == null)
      throw new BusinessException("RESOURCE_NOT_FOUND", "Reply job or proposal unavailable");
    return value;
  }

  public ReplyJobData load(String replyJobId) {
    Map<String, Object> row =
        Objects.requireNonNull(fields(reads.inputs(replyJobId)), "Reply job is not active");
    JsonNode config = (JsonNode) decode(row.get("configSnapshot").toString());
    int max = config.path("maxOutputTokens").asInt(16_000),
        window = config.path("contextWindowTokens").asInt(0);
    if (max <= 0 || window <= 0) throw new IllegalStateException("Invalid job model configuration");
    return new ReplyJobData(
        row.get("id").toString(),
        row.get("projectId").toString(),
        (String) row.get("instruction"),
        (String) row.get("content"),
        (String) row.get("modelId"),
        max,
        window,
        OffsetDateTime.parse(row.get("deadlineAt").toString()).toInstant());
  }

  private Object decode(String value) {
    try {
      return json.readTree(value);
    } catch (Exception e) {
      throw new IllegalStateException("Stored JSON is invalid", e);
    }
  }

  private static void redactOpaqueBlocks(Object content) {
    if (!(content instanceof ArrayNode blocks)) return;
    for (JsonNode block : blocks) {
      if (!(block instanceof ObjectNode part) || !"opaque".equals(part.path("type").asText()))
        continue;
      String protocolType = part.path("block").path("type").asText("unknown");
      ObjectNode redacted = JsonNodeFactory.instance.objectNode();
      redacted.put("type", protocolType);
      redacted.put("redacted", true);
      part.set("block", redacted);
    }
  }
}
