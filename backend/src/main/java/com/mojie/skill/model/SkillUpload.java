package com.mojie.skill.model;

public record SkillUpload(
    String id,
    String skillId,
    String versionId,
    String status,
    long reservedBytes,
    String errorCode,
    String errorDetail,
    String createdAt) {}
