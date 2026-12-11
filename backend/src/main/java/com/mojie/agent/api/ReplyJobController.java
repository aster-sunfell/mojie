package com.mojie.agent.api;

import com.mojie.agent.service.*;
import com.mojie.common.error.BusinessException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1")
public final class ReplyJobController {
  private final ReplyJobService replyJobs;
  private final ReplyJobQueryService query;
  private final String diagnosticToken;

  public ReplyJobController(ReplyJobService replyJobs, ReplyJobQueryService query,
      @Value("${MOJIE_DEV_TRACE_TOKEN:}") String diagnosticToken) {
    this.diagnosticToken = diagnosticToken;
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
    return data(query.authorPage(projectId, chapterId, status, cursor, limit));
  }

  @GetMapping("/conversation-reply-jobs/{id}")
  public Map<String, Object> replyJob(@PathVariable String id) {
    return data(query.authorDetail(id));
  }

  @PostMapping("/conversation-reply-jobs/{id}/cancel")
  public Map<String, Object> cancel(@PathVariable String id) {
    return data(replyJobs.cancel(id));
  }

  @GetMapping("/conversation-reply-jobs/{id}/trace")
  public Map<String, Object> trace(@PathVariable String id,
      @RequestHeader(value = "X-Mojie-Diagnostic-Token", required = false) String token) {
    if (diagnosticToken.isBlank() || token == null || !MessageDigest.isEqual(
        diagnosticToken.getBytes(StandardCharsets.UTF_8), token.getBytes(StandardCharsets.UTF_8)))
      throw new BusinessException("RESOURCE_NOT_FOUND", "Resource unavailable");
    return data(query.trace(id));
  }
}
