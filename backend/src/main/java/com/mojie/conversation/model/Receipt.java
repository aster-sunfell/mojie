package com.mojie.conversation.model;

public record Receipt(String messageId, long conversationSeq, String replyJobId, String status) {}
