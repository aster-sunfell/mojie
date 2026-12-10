package com.mojie.agent.model;

import java.util.UUID;

public record ReplyClaim(
    String replyJobId,
    String projectId,
    UUID userId,
    UUID attemptId,
    int callOffset,
    UUID providerId,
    long providerRevision) {}
