package com.mojie.agent.repository;

import com.mojie.agent.model.ReplyJobEvent;
import java.util.*;

public interface ReplyJobEventRepository {
  long nextSequence(String replyJobId);

  int insert(String replyJobId, long seq, String type, String payload);

  List<ReplyJobEvent> after(String replyJobId, long afterSeq, int limit);
}
