package com.mojie.agent.service;

import com.mojie.agent.model.ReplyJobEvent;
import com.mojie.agent.repository.ReplyJobEventRepository;
import java.util.*;

public final class ReplyJobEventQueryService {
  private final ReplyJobQueryService replyJobs;
  private final ReplyJobEventRepository events;

  public ReplyJobEventQueryService(ReplyJobQueryService replyJobs, ReplyJobEventRepository events) {
    this.replyJobs = replyJobs;
    this.events = events;
  }

  public void requireExists(String replyJobId) {
    replyJobs.scoped(replyJobId);
  }

  public Map<String, Object> detail(String replyJobId) {
    return replyJobs.scoped(replyJobId);
  }

  public List<ReplyJobEvent> events(String replyJobId, long afterSeq, int limit) {
    if (afterSeq < 0 || limit < 1 || limit > 100)
      throw new IllegalArgumentException("Invalid event cursor");
    requireExists(replyJobId);
    return events.after(replyJobId, afterSeq, limit);
  }
}
