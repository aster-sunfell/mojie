package com.mojie.agent.service;

import com.mojie.agent.model.ReplyJobData;
import com.mojie.agent.service.loop.*;
import com.mojie.agent.service.port.*;
import com.mojie.agent.service.tool.*;
import com.mojie.common.error.BusinessException;
import java.time.Clock;
import java.util.*;
import java.util.concurrent.CancellationException;

public final class AgentRunner {
  private final ReplyJobCompletionService completion;
  private final ReplyJobQueryService reader;
  private final ModelGateway model;
  private final LoopTrace trace;
  private final List<AgentTool> tools;
  private final Clock clock;
  private volatile ConversationRuntime conversationRuntime;

  public boolean ready() {
    return conversationRuntime != null;
  }

  public void conversationRuntime(ConversationRuntime value) {
    conversationRuntime = value;
  }

  public AgentRunner(
      ReplyJobCompletionService completion,
      ReplyJobQueryService reader,
      ModelGateway model,
      LoopTrace trace,
      List<AgentTool> tools,
      Clock clock) {
    this.completion = completion;
    this.reader = reader;
    this.model = model;
    this.trace = trace;
    this.tools = List.copyOf(tools);
    this.clock = clock;
  }

  public void execute(String projectId, String replyJobId, ReplyJobExecutor.ExecutionControl control) {
    LoopOutcome outcome;
    try {
      ReplyJobData job = reader.load(replyJobId);
      ToolContext context = new ToolContext(job.replyJobId(), job.projectId());
      context.executionClock(clock, job.deadline(), control::cancelled);
      try (var ignored = control.register(context::cancelActiveSearch)) {
        var plan = conversationRuntime.prepare(job, context, tools);
        AgentLoop loop =
            new AgentLoop(model, plan.tools(), trace, plan.limits(), clock, control::cancelled);
        outcome = loop.run(plan.input());
      }
    } catch (ModelGateway.ModelException e) {
      outcome = new LoopOutcome.Failed(e.code(), e.getMessage(), e.retryAfterSeconds());
    } catch (CancellationException e) {
      outcome = new LoopOutcome.Cancelled();
    } catch (BusinessException e) {
      outcome = new LoopOutcome.Failed(e.code(), e.getMessage());
    } catch (RuntimeException e) {
      outcome = new LoopOutcome.Failed("PERSISTENCE_ERROR", "Reply worker failed");
    }

    Thread.interrupted(); // Cancellation also interrupts upstream and database reads.
    try {
      completion.finish(projectId, replyJobId, outcome);
    } catch (CancellationException lostOwnership) {
      // Recovery or a later owner controls publication.
    } catch (RuntimeException commitFailure) {
      // A rolled-back publication can still be settled. An unavailable database leaves
      // the attempt recoverable by lease expiry.
      completion.finish(
          projectId,
          replyJobId,
          new LoopOutcome.Failed("PERSISTENCE_ERROR", "Reply publication failed"));
    }
  }
}
