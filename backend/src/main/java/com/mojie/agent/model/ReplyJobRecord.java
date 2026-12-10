package com.mojie.agent.model;

public record ReplyJobRecord(
    String status,
    boolean cancelRequested,
    boolean deadlineReached,
    int modelCalls,
    int toolCalls,
    int toolText) {}
