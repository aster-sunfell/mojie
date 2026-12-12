package com.mojie.skill.model;

public record SkillFileEntry(
    String id, String versionId, String relativePath, String hash, long sizeBytes, String mime) {}
