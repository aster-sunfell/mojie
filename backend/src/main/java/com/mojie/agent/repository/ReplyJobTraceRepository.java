package com.mojie.agent.repository;

import java.util.*;

public interface ReplyJobTraceRepository {
  default void snapshot(
      String replyJobId,
      int call,
      String request,
      List<String> historyIds,
      List<Long> inputs,
      String phase) {}

  long countInputMessages(String replyJobId, List<Long> sequences);

  Integer reserveModelCall(String replyJobId, int max);

  int insertModelCall(String replyJobId, int callIndex, List<Long> inputs);

  UUID modelCallId(String replyJobId, int callIndex);

  int completeModelCall(
      UUID id, String finishReason, String rawReason, String requestId, String usage);

  int failModelCall(UUID id, String code, String detail);

  int appendOutput(String replyJobId, int callIndex, String text, long eventSeq);

  long nextMessageSequence(String replyJobId);

  int insertMessage(
      String replyJobId,
      long seq,
      String role,
      String body,
      UUID callId,
      String toolCallId,
      UUID executionId);

  Integer reserveToolCall(String replyJobId, int max);

  int insertStep(
      UUID executionId,
      String replyJobId,
      UUID callId,
      String toolCallId,
      String toolName,
      String arguments);

  int completeStep(
      String replyJobId,
      String executionId,
      UUID callId,
      String toolCallId,
      String status,
      String result,
      String code);

  int updateToolText(String replyJobId, int expected, int cumulative);

  int insertAbortedStep(
      String replyJobId,
      UUID callId,
      String toolCallId,
      String toolName,
      String arguments,
      String reason);

  int insertEvidence(
      String replyJobId,
      String executionId,
      String kind,
      String chapterId,
      Integer chapterVersion,
      String settingId,
      Integer line,
      Integer offset,
      String hash);

  int abortOpenCalls(String replyJobId, String status);

  int abortOpenSteps(String replyJobId, String status);

  boolean hasFinalResponse(String replyJobId, int callIndex);

  boolean hasTargetInput(String replyJobId, int callIndex, String chapterId, int version);

  boolean hasSettingInput(String replyJobId, int callIndex, String settingId, int version);

  boolean hasCandidateStep(String replyJobId);

  long openCalls(String replyJobId);

  long openSteps(String replyJobId);
}
