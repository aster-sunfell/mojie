package com.mojie.agent.repository;

import com.mojie.agent.model.*;
import java.util.List;
import java.util.UUID;

public interface ReplyJobRepository {
  boolean lockProject(String projectId);

  String activeSlot(String projectId);

  int occupySlot(String projectId, String replyJobId);

  int releaseSlot(String projectId, String replyJobId);

  ReplyJobRecord lockReplyJob(String projectId, String replyJobId);

  int insertSnapshot(String hash, String kind, String content);

  ReplyClaim claim(UUID workerId);

  void fence(ReplyClaim claim);

  boolean renew(ReplyClaim claim);

  boolean needsRecovery(String replyJobId);

  boolean retryLater(String replyJobId, String code, long retryAfter);

  void finishAttempt(String replyJobId, String status, String error);

  int cancelQueued(String replyJobId);

  int requestCancel(String replyJobId);

  List<ActiveReplyJob> overdue();

  int updateTerminal(String replyJobId, String status, String analysis, String code, String detail);

  TerminalResult existingTerminal(String replyJobId, String status);
}
