package com.mojie.agent.model;

import com.fasterxml.jackson.databind.JsonNode;
import com.mojie.common.model.QueryResult;
import java.util.*;

public record ModelSelection(
    String modelId, JsonNode configSnapshot, String promptHash, String toolSchemaHash)
    implements QueryResult {
  public Map<String, Object> fields() {
    Map<String, Object> fields = new LinkedHashMap<>();
    fields.put("modelId", modelId);
    fields.put("configSnapshot", configSnapshot);
    fields.put("promptHash", promptHash);
    fields.put("toolSchemaHash", toolSchemaHash);
    return fields;
  }
}
