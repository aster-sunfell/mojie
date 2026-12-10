package com.mojie.agent.api;

import com.mojie.agent.service.*;
import java.util.*;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1")
public final class ReplyJobController {
  private final ReplyJobService replyJobs;
  private final ReplyJobQueryService query;

  public ReplyJobController(ReplyJobService replyJobs, ReplyJobQueryService query) {
    this.replyJobs = replyJobs;
    this.query = query;
  }

  private static Map<String, Object> data(Object value) {
    return Map.of("data", value);
  }

  @GetMapping("/conversation-reply-jobs")
  public Map<String, Object> replyJobs(
      @RequestParam String projectId,
      @RequestParam(required = false) String chapterId,
      @RequestParam(required = false) String status,
      @RequestParam(required = false) String cursor,
      @RequestParam(required = false, defaultValue = "20") int limit) {
    return data(query.page(projectId, chapterId, status, cursor, limit));
  }

  @GetMapping("/conversation-reply-jobs/{id}")
  public Map<String, Object> replyJob(@PathVariable String id) {
    return data(query.detail(id));
  }

  @PostMapping("/conversation-reply-jobs/{id}/cancel")
  public Map<String, Object> cancel(@PathVariable String id) {
    return data(replyJobs.cancel(id));
  }

  @GetMapping("/conversation-reply-jobs/{id}/trace")
  public Map<String, Object> trace(@PathVariable String id) {
    return data(query.trace(id));
  }
}
