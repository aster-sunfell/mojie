package com.mojie.conversation.api;

import com.mojie.conversation.model.*;
import com.mojie.conversation.service.ConversationService;
import java.util.*;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1")
public final class ConversationController {
  private final ConversationService service;

  public ConversationController(ConversationService s) {
    service = s;
  }

  @PostMapping("/projects/{id}/conversations")
  public ResponseEntity<Conversation> create(@PathVariable String id) {
    return ResponseEntity.status(201).body(service.create(id));
  }

  @GetMapping("/projects/{id}/conversations")
  public Object list(
      @PathVariable String id,
      @RequestParam(required = false) String cursor,
      @RequestParam(defaultValue = "20") int limit,
      @RequestParam(required = false) String keyword,
      @RequestParam(defaultValue = "false") boolean recent) {
    return service.page(id, cursor, limit, keyword, recent);
  }

  @GetMapping("/projects/{id}/context-usage")
  public Object contextUsage(@PathVariable String id, @RequestParam(required = false) String conversationId) {
    return service.contextUsage(id, conversationId);
  }

  @GetMapping("/conversations/{id}")
  public Conversation get(@PathVariable String id) {
    return service.get(id);
  }

  public record RenameConversationRequest(Long expectedVersion, String title) {}

  @PatchMapping("/conversations/{id}")
  public Conversation patch(@PathVariable String id, @RequestBody RenameConversationRequest p) {
    if (p.expectedVersion() == null) throw new IllegalArgumentException("expectedVersion required");
    return service.patch(id, p.expectedVersion(), p.title());
  }

  @DeleteMapping("/conversations/{id}")
  public ResponseEntity<Void> delete(@PathVariable String id, @RequestParam long expectedVersion) {
    service.delete(id, expectedVersion);
    return ResponseEntity.noContent().build();
  }

  @GetMapping("/conversations/{id}/messages")
  public Object messages(
      @PathVariable String id,
      @RequestParam(required = false) String cursor,
      @RequestParam(defaultValue = "20") int limit) {
    return service.messages(id, cursor, limit);
  }

  public record SendMessageRequest(
      String content, String clientRequestId, Long expectedConversationSeq, List<SkillMention> skillMentions) {
    SendMessageCommand command() {
      return new SendMessageCommand(content, clientRequestId, expectedConversationSeq, skillMentions);
    }
  }

  @PostMapping("/conversations/{id}/messages")
  public ResponseEntity<Receipt> send(@PathVariable String id, @RequestBody SendMessageRequest request) {
    return ResponseEntity.accepted().body(service.send(id, request.command()));
  }

  public record RetryMessageRequest(String clientRequestId) {}

  @PostMapping("/conversations/{id}/messages/{message}/retry")
  public ResponseEntity<Receipt> retry(
      @PathVariable String id, @PathVariable String message, @RequestBody RetryMessageRequest p) {
    return ResponseEntity.accepted().body(service.retry(id, message, p.clientRequestId()));
  }
}
