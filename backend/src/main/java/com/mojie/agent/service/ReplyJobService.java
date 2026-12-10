package com.mojie.agent.service;

import com.mojie.agent.model.CancelResult;
import com.mojie.agent.service.port.ConversationRuntime;
import com.mojie.agent.service.port.ReplyJobExecutor;

public final class ReplyJobService {
  private final ReplyJobLifecycleService lifecycle;
  private final ReplyJobQueryService query;
  private final ReplyJobExecutor executor;
  private final AgentRunner runner;

  public ReplyJobService(
      ReplyJobLifecycleService lifecycle,
      ReplyJobQueryService query,
      ReplyJobExecutor executor,
      AgentRunner runner) {
    this.lifecycle = lifecycle;
    this.query = query;
    this.executor = executor;
    this.runner = runner;
  }

  public void conversationRuntime(ConversationRuntime runtime) {
    runner.conversationRuntime(runtime);
  }

  public CancelResult cancel(String replyJobId) {
    return cancelProjectReplyJob(query.scoped(replyJobId).get("projectId").toString(), replyJobId);
  }

  public CancelResult cancelProjectReplyJob(String projectId, String replyJobId) {
    CancelResult result = lifecycle.requestCancel(projectId, replyJobId);
    executor.signalCancel(replyJobId);
    return result;
  }
}
