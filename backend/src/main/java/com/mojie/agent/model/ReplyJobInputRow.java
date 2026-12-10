package com.mojie.agent.model;

import com.fasterxml.jackson.databind.JsonNode;
import com.mojie.common.model.QueryResult;
import java.util.*;

public record ReplyJobInputRow(
    String id,
    String projectId,
    String instruction,
    String content,
    String modelId,
    JsonNode configSnapshot,
    String deadlineAt)
    implements QueryResult {
  public Map<String, Object> fields() {
    Map<String, Object> fields = new LinkedHashMap<>();
    fields.put("id", id);
    fields.put("projectId", projectId);
    fields.put("instruction", instruction);
    fields.put("content", content);
    fields.put("modelId", modelId);
    fields.put("configSnapshot", configSnapshot);
    fields.put("deadlineAt", deadlineAt);
    return fields;
  }
}
