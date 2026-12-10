package com.mojie.agent.service.port;

import com.mojie.common.cancellation.QueryCancellation;

public interface ReplyJobExecutor extends RuntimeStatus {
  interface ExecutionControl extends QueryCancellation {}

  void signalCancel(String replyJobId);
}
