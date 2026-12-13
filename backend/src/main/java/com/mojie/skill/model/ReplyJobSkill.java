package com.mojie.skill.model;

import com.fasterxml.jackson.databind.JsonNode;

@com.fasterxml.jackson.annotation.JsonIgnoreProperties(ignoreUnknown = true)
public record ReplyJobSkill(
    String skillId,
    String versionId,
    String source,
    boolean loaded,
    boolean providedToModel,
    Long loadedMessageSeq,
    String name,
    JsonNode metadata,
    JsonNode compatibility) {}
