package com.mojie.agent.service;

import com.fasterxml.jackson.databind.JsonNode;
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

  /** Both live delivery and replay pass through this allowlist. Unknown events advance only the scan cursor. */
  public static ReplyJobEvent forAuthor(String job, ReplyJobEvent event) {
    String type;
    Map<String, Object> payload = Map.of();
    switch (event.type()) {
      case "reply_job.queued", "reply_attempt.started", "reply_job.retry_wait" -> type = "reply.updated";
      case "tool.started", "tool.finished", "model.finished", "skill.loaded", "artifact.created" -> type = "activity.updated";
      case "reply_job.succeeded", "reply_job.failed", "reply_job.cancelled" -> type = "reply.finished";
      case "model.text.delta" -> {
        if (!(event.payload() instanceof JsonNode data)
            || !data.path("callIndex").isIntegralNumber() || !data.path("text").isTextual()) return null;
        type = "text.delta";
        payload = Map.of("id", AuthorReply.publicId(job, "text/" + data.get("callIndex").intValue()),
            "text", data.get("text").textValue());
      }
      default -> { return null; }
    }
    return new ReplyJobEvent(event.seq(), type, payload, event.occurredAt());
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
