package com.mojie.conversation.model;

import com.fasterxml.jackson.databind.JsonNode;

public record ReplyJobContext(
    String conversationId,
    String projectId,
    long historyThroughSeq,
    String triggerMessageId,
    JsonNode configSnapshot) {}
