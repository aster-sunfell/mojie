package com.mojie.skill.model;

import com.fasterxml.jackson.databind.JsonNode;

public record SkillVersion(
    String id,
    String skillId,
    String packageHash,
    String storageKey,
    String status,
    JsonNode metadata,
    long sizeBytes,
    int fileCount,
    JsonNode compatibility,
    String createdAt) {}
