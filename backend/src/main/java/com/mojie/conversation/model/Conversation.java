package com.mojie.conversation.model;

public record Conversation(
    String id,
    String projectId,
    String title,
    String titleSource,
    String titleJobStatus,
    long lastSeq,
    long version,
    String activeReplyJobId,
    String createdAt,
    String updatedAt,
    long pendingProposalCount,
    long conflictedProposalCount) {}
