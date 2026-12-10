package com.mojie.agent.service;

import com.fasterxml.jackson.databind.json.JsonMapper;
import com.mojie.agent.model.*;
import com.mojie.agent.repository.*;
import com.mojie.agent.service.loop.LoopOutcome;
import com.mojie.agent.service.tool.ToolContext.Candidate;
import com.mojie.common.transaction.TransactionRunner;
import com.mojie.proposal.repository.ProposalRepository;
import java.util.*;

public final class ReplyJobCompletionService {
  private final ReplyJobRepository replyJobs;
  private final ReplyJobTraceRepository trace;
  private final ReplyJobEventRepository events;
  private final ProposalRepository proposals;
  private final TransactionRunner transactions;
  private final JsonMapper json = JsonMapper.builder().build();

  public ReplyJobCompletionService(
      ReplyJobRepository replyJobs,
      ReplyJobTraceRepository trace,
      ReplyJobEventRepository events,
      ProposalRepository proposals,
      TransactionRunner transactions) {
    this.replyJobs = replyJobs;
    this.trace = trace;
    this.events = events;
    this.proposals = proposals;
    this.transactions = transactions;
  }

  public TerminalResult finish(String projectId, String replyJobId, LoopOutcome outcome) {
    return finish(projectId, replyJobId, outcome, false);
  }

  public TerminalResult recover(String projectId, String replyJobId) {
    return finish(
        projectId,
        replyJobId,
        new LoopOutcome.Failed("LEASE_EXPIRED", "Reply worker lease expired"),
        true);
  }

  private TerminalResult finish(
      String projectId, String replyJobId, LoopOutcome outcome, boolean recovering) {
    return transactions.requiresNew(
        () -> {
          if (!replyJobs.lockProject(projectId)) throw new IllegalStateException("Project unavailable");
          ReplyJobRecord row = Objects.requireNonNull(replyJobs.lockReplyJob(projectId, replyJobId), "Reply job unavailable");
          if (Set.of("SUCCEEDED", "FAILED", "CANCELLED").contains(row.status()))
            return replyJobs.existingTerminal(replyJobId, row.status());
          if (recovering && !replyJobs.needsRecovery(replyJobId))
            return new TerminalResult(row.status(), null, null);
          String status, code = null, detail = null, analysis = null;
          List<Candidate> candidates = List.of();
          if (row.cancelRequested()) status = "CANCELLED";
          else if (row.deadlineReached()) {
            status = "FAILED";
            code = "REPLY_JOB_TIMEOUT";
            detail = "Reply job deadline reached";
          } else if (outcome instanceof LoopOutcome.Cancelled) {
            status = "CANCELLED";
          } else if (outcome instanceof LoopOutcome.Failed failure) {
            status = "FAILED";
            code = failure.code();
            detail = failure.detail();
            if (Set.of(
                        "MODEL_RATE_LIMITED",
                        "MODEL_NETWORK_ERROR",
                        "MODEL_TIMEOUT",
                        "MODEL_UPSTREAM_ERROR",
                        "LEASE_EXPIRED")
                    .contains(code)
                && replyJobs.retryLater(replyJobId, code, failure.retryAfterSeconds())) {
              trace.abortOpenCalls(replyJobId, code);
              trace.abortOpenSteps(replyJobId, code);
              requireOne(
                  events.insert(
                      replyJobId,
                      events.nextSequence(replyJobId),
                      "reply_job.retry_wait",
                      encode(Map.of("status", "RETRY_WAIT", "errorCode", code))));
              return new TerminalResult("RETRY_WAIT", null, code);
            }
          } else if (outcome instanceof LoopOutcome.Completed completed) {
            if (!"RUNNING".equals(row.status()))
              throw new IllegalStateException("Only a running task can succeed");
            validateSuccess(replyJobId, row, completed);
            status = "SUCCEEDED";
            analysis = completed.analysis();
            candidates = completed.candidates();
          } else throw new IllegalArgumentException("Unknown loop outcome");
          replyJobs.finishAttempt(replyJobId, "LEASE_EXPIRED".equals(code) ? "INTERRUPTED" : status, code);
          requireOne(replyJobs.updateTerminal(replyJobId, status, analysis, code, detail));
          String proposalId = null;
          List<String> proposalIds = new ArrayList<>();
          for (Candidate candidate : candidates) {
            String id = UUID.randomUUID().toString();
            if (proposalId == null) proposalId = id;
            proposalIds.add(id);
            if (candidate.operation().equals("CREATE")) {
              requireOne(
                  proposals.insertCreate(
                      id,
                      replyJobId,
                      projectId,
                      candidate.targetType(),
                      candidate.settingEdit() == null
                          ? null
                          : candidate.settingEdit().proposedType(),
                      candidate.proposedTitle(),
                      candidate.proposedContent(),
                      candidate.reason()));
            } else if (candidate.settingEdit() != null) {
              var edit = candidate.settingEdit();
              requireOne(
                  proposals.insertSetting(
                      id,
                      replyJobId,
                      projectId,
                      edit.settingId(),
                      candidate.baseVersion(),
                      edit.baseType(),
                      edit.baseTitle(),
                      candidate.baseContent(),
                      edit.proposedType(),
                      edit.proposedTitle(),
                      candidate.proposedContent(),
                      candidate.reason()));
            } else
              requireOne(
                  proposals.insert(
                      id,
                      replyJobId,
                      projectId,
                      candidate.chapterId(),
                      candidate.baseVersion(),
                      candidate.baseContent(),
                      candidate.proposedContent(),
                      candidate.reason()));
          }
          if (!"SUCCEEDED".equals(status)) {
            trace.abortOpenCalls(replyJobId, status);
            trace.abortOpenSteps(replyJobId, status);
          }
          String type =
              switch (status) {
                case "SUCCEEDED" -> "reply_job.succeeded";
                case "CANCELLED" -> "reply_job.cancelled";
                case "FAILED" -> "reply_job.failed";
                default -> throw new IllegalArgumentException("Invalid terminal status");
              };
          Map<String, Object> payload = new LinkedHashMap<>();
          payload.put("status", status);
          if (code != null) payload.put("errorCode", code);
          if (proposalId != null) payload.put("proposalId", proposalId);
          payload.put("proposalIds", proposalIds);
          long seq = events.nextSequence(replyJobId);
          requireOne(events.insert(replyJobId, seq, type, encode(payload)));
          replyJobs.releaseSlot(projectId, replyJobId);
          return new TerminalResult(status, proposalId, code);
        });
  }

  private void validateSuccess(String replyJobId, ReplyJobRecord row, LoopOutcome.Completed completed) {
    if (completed.analysis() == null || completed.analysis().isBlank())
      throw new IllegalStateException("Empty analysis");
    if (row.modelCalls() != completed.modelCalls()
        || row.toolCalls() != completed.toolCalls()
        || row.toolText() != completed.toolTextCodePoints())
      throw new IllegalStateException("Budget counters differ from trace");
    if (!trace.hasFinalResponse(replyJobId, completed.modelCalls()))
      throw new IllegalStateException("Final model response is not committed");
    if (completed.candidates().size() > 8) throw new IllegalStateException("Too many candidates");
    for (Candidate candidate : completed.candidates()) {
      if (!trace.hasCandidateStep(replyJobId))
        throw new IllegalStateException("Candidate has no successful tool step");
      if (candidate.operation().equals("CREATE")) continue;
      if (candidate.chapterId() != null
          && !trace.hasTargetInput(
              replyJobId, completed.modelCalls(), candidate.chapterId(), candidate.baseVersion()))
        throw new IllegalStateException("Candidate chapter was not sent to final model call");
      if (candidate.settingEdit() != null
          && !trace.hasSettingInput(
              replyJobId,
              completed.modelCalls(),
              candidate.settingEdit().settingId(),
              candidate.baseVersion()))
        throw new IllegalStateException("Candidate setting was not sent to final model call");
    }
    if (trace.openCalls(replyJobId) != 0) throw new IllegalStateException("Model call remains open");
    if (trace.openSteps(replyJobId) != 0) throw new IllegalStateException("Tool step remains open");
  }

  private static void requireOne(int count) {
    if (count != 1) throw new IllegalStateException("Reply job record changed concurrently");
  }

  private String encode(Object value) {
    try {
      return json.writeValueAsString(value);
    } catch (Exception e) {
      throw new IllegalStateException("Cannot serialize event", e);
    }
  }
}
