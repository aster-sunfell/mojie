package com.mojie.agent.model;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.util.List;

public record AuthorReplyDetail(
    String id,
    String status,
    boolean cancelRequested,
    long lastEventSeq,
    String answer,
    String finishedAt,
    String failureMessage,
    Long processDurationMs,
    List<Activity> activities,
    ReplyDraft replyDraft,
    List<Proposal> proposals) {
  public record ReplyDraft(String id, String text) {}

  @JsonInclude(JsonInclude.Include.NON_EMPTY)
  public record Activity(
      String id, String kind, String status, String text, List<String> details) {}

  public record Proposal(
      String proposalId,
      String targetType,
      String targetTitle,
      String operation,
      String targetChapterId,
      String targetSettingId,
      String proposalStatus,
      Long remainingItemCount) {}
}
