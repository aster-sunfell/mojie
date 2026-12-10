package com.mojie.agent.model;

public record ReplyJobEvent(long seq, String type, Object payload, String occurredAt) {}
