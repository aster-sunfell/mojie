package com.mojie.agent.model;

import java.time.Instant;

public record ReplyJobData(
    String replyJobId,
    String projectId,
    String instruction,
    String systemPrompt,
    String modelId,
    int maxOutputTokens,
    int contextWindowTokens,
    Instant deadline) {}
