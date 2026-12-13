package com.mojie.conversation.model;

import java.util.List;

public record DisplayMessage(
    String id,
    String conversationId,
    long seq,
    String role,
    String content,
    List<SkillMention> skillMentions,
    String clientRequestId,
    String replyJobId,
    String status,
    String createdAt) {}
