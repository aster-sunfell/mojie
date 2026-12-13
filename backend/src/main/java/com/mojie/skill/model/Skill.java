package com.mojie.skill.model;

public record Skill(
    String id,
    String name,
    boolean enabled,
    String currentVersionId,
    String deletedAt,
    long version,
    String createdAt) {}
