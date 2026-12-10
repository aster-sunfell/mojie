package com.mojie.support;

import com.mojie.agent.repository.jdbc.*;
import com.mojie.agent.service.*;
import com.mojie.agent.service.tool.ToolContentService;
import com.mojie.common.pagination.PageCursor;
import com.mojie.common.transaction.TransactionRunner;
import com.mojie.config.ContentConfiguration;
import com.mojie.content.repository.jdbc.JdbcContentReadRepository;
import com.mojie.content.service.ContentReadService;
import com.mojie.infrastructure.transaction.SpringTransactionRunner;
import com.mojie.proposal.repository.jdbc.JdbcProposalRepository;
import com.mojie.proposal.service.ProposalService;
import java.time.Clock;
import java.util.UUID;
import javax.sql.DataSource;
import org.springframework.jdbc.support.JdbcTransactionManager;

public final class TestServices {
  private TestServices() {}

  public static TransactionRunner transactions(DataSource source) {
    return new SpringTransactionRunner(new JdbcTransactionManager(source));
  }

  public static ContentConfiguration.Services content(DataSource source) {
    return ContentConfiguration.create(source, transactions(source), PageCursor.configured());
  }

  public static ReplyJobFixture admission(DataSource source) {
    var content = content(source);
    return new ReplyJobFixture(
        new com.mojie.conversation.repository.jdbc.JdbcConversationRepository(source),
        new JdbcReplyJobRepository(source),
        new JdbcReplyJobTraceRepository(source),
        new JdbcReplyJobEventRepository(source),
        content.chapters(),
        content.access(),
        transactions(source));
  }

  public static ReplyJobCompletionService completion(DataSource source) {
    return new ReplyJobCompletionService(
        new JdbcReplyJobRepository(source),
        new JdbcReplyJobTraceRepository(source),
        new JdbcReplyJobEventRepository(source),
        new JdbcProposalRepository(source),
        transactions(source));
  }

  public static ReplyJobLifecycleService lifecycle(DataSource source, ReplyJobCompletionService completion) {
    return new ReplyJobLifecycleService(
        new JdbcReplyJobRepository(source),
        new JdbcReplyJobEventRepository(source),
        completion,
        transactions(source));
  }

  public static ReplyJobTraceService trace(DataSource source) {
    return new ReplyJobTraceService(
        new JdbcReplyJobRepository(source),
        new JdbcReplyJobTraceRepository(source),
        new JdbcReplyJobEventRepository(source),
        transactions(source));
  }

  public static ToolContentService toolContent(DataSource source) {
    return new ToolContentService(
        new ContentReadService(new JdbcContentReadRepository(source), transactions(source)),
        new JdbcChapterViewRepository(source),
        transactions(source));
  }

  public static ReplyJobQueryService query(DataSource source) {
    return new ReplyJobQueryService(
        new JdbcReplyJobReadRepository(source), transactions(source), PageCursor.configured(), true);
  }

  public static ProposalService proposals(DataSource source) {
    return content(source).proposals();
  }

  public static ReplyJobEventQueryService events(DataSource source) {
    return new ReplyJobEventQueryService(query(source), new JdbcReplyJobEventRepository(source));
  }
}
