package com.mojie.conversation.model;

import java.util.List;

public record SendMessageCommand(
    String content,
    String clientRequestId,
    Long expectedConversationSeq,
    List<SkillMention> skillMentions) {}
