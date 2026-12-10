package com.mojie.agent.service.loop;

import com.mojie.agent.service.port.ModelGateway;
import com.mojie.agent.service.tool.AgentTool;
import java.util.List;

/** Each method is a durable, atomic write. An exception stops the loop. */
public interface LoopTrace {
  void modelStarted(String replyJobId, int callIndex, List<Long> inputMessageSeqs);

  default void modelRequest(
      String replyJobId,
      int callIndex,
      List<Long> inputs,
      ModelGateway.Request request,
      List<String> historyIds,
      String phase) {
    modelStarted(replyJobId, callIndex, inputs);
  }

  long modelFinished(String replyJobId, int callIndex, ModelGateway.Response response);

  default void modelText(String replyJobId, int callIndex, String text) {}

  long modelFailed(String replyJobId, int callIndex, String code, String detail);

  String toolStarted(String replyJobId, int callIndex, ModelGateway.ToolCall call);

  long toolFinished(
      String replyJobId,
      int callIndex,
      ModelGateway.ToolCall call,
      String executionId,
      AgentTool.ToolResult result,
      String json,
      int cumulativeCodePoints,
      boolean returnedToModel);

  void toolAborted(String replyJobId, int callIndex, ModelGateway.ToolCall call, String reason);
}
