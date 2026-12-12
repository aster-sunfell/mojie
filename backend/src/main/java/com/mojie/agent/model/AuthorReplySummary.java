package com.mojie.agent.model;

public record AuthorReplySummary(
    String id,
    String status,
    String instruction,
    String createdAt,
    String proposalId,
    String failureMessage) {}
