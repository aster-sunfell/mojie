package com.mojie.conversation.repository;

import com.mojie.conversation.model.*;
import java.util.List;

public interface ConversationRepository {
  Conversation get(String id, boolean lock);

  Conversation insert(String project, String model, String config);

  default List<Conversation> page(String project, String afterTime, String afterId, int size) {
    return page(project, afterTime, afterId, size, "", false);
  }

  List<Conversation> page(String project, String afterTime, String afterId, int size, String keyword, boolean recent);

  int patch(String id, long version, String title);

  List<String> pendingProposals(String conversation);

  void softDelete(String id);

  List<DisplayMessage> messages(String id, long after, int size);

  DisplayMessage message(String conversation, String id);

  ExistingSubmission existing(String client);

  String insertMessage(String conversation, long seq, String content, String skillMentions);

  String insertReplyJob(
      String project,
      String conversation,
      String message,
      long boundary,
      String key,
      String digest,
      String promptHash,
      String schemaHash,
      String model,
      String config,
      String retry);

  void enqueueTitle(String conversation, String message, String model, String config);

  int occupy(String conversation, long expected, String replyJobId, boolean retry, String title);

  ReplyJobContext replyJobContext(String replyJobId);

  List<ProtocolMessage> history(String conversation, long boundary, long after);

  record Usage(Long lastInput, Long lastOutput, Long taskInput, Long taskOutput, long calls, long reported,
               long compactions, long summarizedTurns) {}

  Usage usage(String conversation, long coveredSeq);

  ConversationSummary summary(String conversation, long boundary);

  void saveSummary(
      String conversation,
      String replyJobId,
      long boundary,
      String content,
      String parent,
      String model,
      int call);
}
