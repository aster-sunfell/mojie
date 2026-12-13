package com.mojie.conversation.model;

public record ExistingSubmission(
    String id,
    String requestDigest,
    String triggerMessageId,
    String status,
    long seq,
    String conversationId,
    String retryOfJobId) {}
