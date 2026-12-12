package com.mojie.conversation.model;

import com.fasterxml.jackson.databind.JsonNode;

public record ProtocolMessage(
    String id,
    String replyJobId,
    long messageSeq,
    String role,
    JsonNode content,
    String toolCallId,
    String toolExecutionId,
    String replyJobStatus,
    String finishReason,
    long turnSeq) {}
