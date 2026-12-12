package com.mojie.conversation.model;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.List;

public final class ConversationModels {
  private ConversationModels() {}

  public record Conversation(
      String id,
      String projectId,
      String title,
      String titleSource,
      String titleJobStatus,
      long lastSeq,
      long version,
      String activeReplyJobId,
      String createdAt,
      String updatedAt,
      long pendingProposalCount,
      long conflictedProposalCount) {}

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

  public record Protocol(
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

  public record ReplyJobContext(
      String conversationId,
      String projectId,
      long historyThroughSeq,
      String triggerMessageId,
      JsonNode configSnapshot) {}

  public record Summary(String id, long coveredSeq, String summary) {}

  @com.fasterxml.jackson.annotation.JsonIgnoreProperties(ignoreUnknown = true)
  public record SkillMention(String skillId, String name) {
    public SkillMention(String skillId) {
      this(skillId, null);
    }
  }

  public record Send(
      String content,
      String clientRequestId,
      Long expectedConversationSeq,
      List<SkillMention> skillMentions) {}

  public record Receipt(String messageId, long conversationSeq, String replyJobId, String status) {}

  public record Existing(
      String id,
      String requestDigest,
      String triggerMessageId,
      String status,
      long seq,
      String conversationId,
      String retryOfJobId) {}
}
