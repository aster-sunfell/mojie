package com.mojie.agent.service;

import com.mojie.agent.model.*;
import com.mojie.agent.repository.*;
import com.mojie.common.transaction.TransactionRunner;
import java.util.*;

public final class ReplyJobLifecycleService {
  private final ReplyJobRepository replyJobs;
  private final ReplyJobEventRepository events;
  private final ReplyJobCompletionService completion;
  private final TransactionRunner transactions;

  public ReplyJobLifecycleService(
      ReplyJobRepository replyJobs,
      ReplyJobEventRepository events,
      ReplyJobCompletionService completion,
      TransactionRunner transactions) {
    this.replyJobs = replyJobs;
    this.events = events;
    this.completion = completion;
    this.transactions = transactions;
  }

  public ReplyClaim claim(UUID workerId) {
    return transactions.required(
        () -> {
          ReplyClaim claim = replyJobs.claim(workerId);
          if (claim != null)
            append(
                claim.replyJobId(),
                "reply_attempt.started",
                "{\"status\":\"RUNNING\",\"attemptId\":\"" + claim.attemptId() + "\"}");
          return claim;
        });
  }

  public CancelResult requestCancel(String projectId, String replyJobId) {
    return transactions.required(
        () -> {
          lockProject(projectId);
          ReplyJobRecord row = Objects.requireNonNull(replyJobs.lockReplyJob(projectId, replyJobId), "Reply job unavailable");
          if ("QUEUED".equals(row.status()) || "RETRY_WAIT".equals(row.status())) {
            requireOne(replyJobs.cancelQueued(replyJobId));
            append(replyJobId, "reply_job.cancelled", "{\"status\":\"CANCELLED\"}");
            replyJobs.releaseSlot(projectId, replyJobId);
            return new CancelResult("CANCELLED", true);
          }
          if ("RUNNING".equals(row.status())) {
            if (!row.cancelRequested()) requireOne(replyJobs.requestCancel(replyJobId));
            return new CancelResult("RUNNING", true);
          }
          return new CancelResult(row.status(), row.cancelRequested());
        });
  }

  public List<String> sweepTimeouts() {
    List<String> ended = new ArrayList<>();
    for (ActiveReplyJob job : replyJobs.overdue()) {
      TerminalResult result = completion.recover(job.projectId(), job.replyJobId());
      if ("FAILED".equals(result.status()) || "CANCELLED".equals(result.status()))
        ended.add(job.replyJobId());
    }
    return ended;
  }

  private void lockProject(String id) {
    if (!replyJobs.lockProject(id)) throw new IllegalStateException("Project unavailable");
  }

  private void append(String replyJobId, String type, String payload) {
    requireOne(events.insert(replyJobId, events.nextSequence(replyJobId), type, payload));
  }

  private static void requireOne(int count) {
    if (count != 1) throw new IllegalStateException("Reply job record changed concurrently");
  }
}
