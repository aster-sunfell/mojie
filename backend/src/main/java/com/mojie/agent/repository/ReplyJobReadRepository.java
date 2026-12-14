package com.mojie.agent.repository;

import com.mojie.agent.model.*;
import java.util.*;

public interface ReplyJobReadRepository {
  ReplyJobSnapshot scoped(String replyJobId);

  List<ReplyJobProposal> listProposals(String replyJobId);

  List<ReplyJobSource> listSources(String replyJobId);

  List<ReplyJobStep> listSteps(String replyJobId);

  List<ReplyJobActivity> listActivities(String replyJobId);

  ReplyDraftRow latestReplyDraft(String replyJobId);

  List<TraceSource> listSourcesDetailed(String replyJobId);

  List<TraceStep> listStepsDetailed(String replyJobId);

  List<TraceMessage> listMessages(String replyJobId);

  List<TraceModelCall> listModelCalls(String replyJobId);

  ModelSelection modelSelection(String replyJobId);

  List<ReplyJobSummary> page(
      String projectId,
      String chapterId,
      String status,
      String afterTime,
      String afterId,
      int size);

  ReplyJobInputRow inputs(String replyJobId);
}
