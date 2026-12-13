package com.mojie.config;

import com.mojie.agent.api.sse.ReplyJobEventStream;
import com.mojie.agent.model.ReplyJobTiming;
import com.mojie.agent.repository.ModelMetadataRepository;
import com.mojie.agent.repository.jdbc.*;
import com.mojie.agent.service.*;
import com.mojie.agent.service.port.ModelGateway;
import com.mojie.agent.service.tool.*;
import com.mojie.common.pagination.PageCursor;
import com.mojie.common.transaction.TransactionRunner;
import com.mojie.content.repository.jdbc.JdbcContentReadRepository;
import com.mojie.content.service.ContentReadService;
import com.mojie.infrastructure.model.*;
import com.mojie.infrastructure.runtime.*;
import com.mojie.proposal.repository.jdbc.JdbcProposalRepository;
import com.mojie.system.repository.jdbc.JdbcDatabaseProbe;
import com.mojie.system.service.*;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.util.*;
import javax.sql.DataSource;
import org.flywaydb.core.Flyway;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.context.annotation.*;
import org.springframework.core.env.Environment;

@Configuration
@EnableConfigurationProperties({ModelMetadataProperties.class, ModelStreamingProperties.class})
public class AgentConfiguration {
  public record Services(
      ReplyJobService replyJobs,
      ReplyJobCompletionService completion,
      ReplyJobLifecycleService lifecycle,
      ReplyJobQueryService query,
      ReplyJobEventQueryService events,
      ReplyJobTraceService trace,
      ToolContentService toolContent,
      ReplyWorkers executor,
      StartupLifecycle startup) {}

  public static Services create(
      DataSource source,
      TransactionRunner transactions,
      PageCursor cursors,
      ModelGateway model,
      Clock clock,
      UUID processId,
      byte[] cursorKey,
      boolean traceEnabled,
      ReplyJobTiming timing) {
    var replyJobRepository = new JdbcReplyJobRepository(source, timing);
    var traceRepository = new JdbcReplyJobTraceRepository(source);
    var eventRepository = new JdbcReplyJobEventRepository(source);
    var query =
        new ReplyJobQueryService(new JdbcReplyJobReadRepository(source), transactions, cursors, traceEnabled);
    var completion =
        new ReplyJobCompletionService(
            replyJobRepository,
            traceRepository,
            eventRepository,
            new JdbcProposalRepository(source),
            transactions);
    var lifecycle =
        new ReplyJobLifecycleService(replyJobRepository, eventRepository, completion, transactions);
    var trace = new ReplyJobTraceService(replyJobRepository, traceRepository, eventRepository, transactions);
    var toolContent =
        new ToolContentService(
            new ContentReadService(new JdbcContentReadRepository(source), transactions),
            new JdbcChapterViewRepository(source),
            transactions);
    var tools = ContentTools.all(toolContent, cursorKey);
    var runner = new AgentRunner(completion, query, model, trace, tools, clock);
    var executor = new ReplyWorkers(lifecycle, replyJobRepository, runner, processId, timing);
    var replyJobs = new ReplyJobService(lifecycle, query, executor, runner);
    var startup = new StartupLifecycle(Flyway.configure().dataSource(source).load(), executor);
    return new Services(
        replyJobs,
        completion,
        lifecycle,
        query,
        new ReplyJobEventQueryService(query, eventRepository),
        trace,
        toolContent,
        executor,
        startup);
  }

  @Bean
  ModelMetadataRepository modelMetadataRepository(DataSource source) {
    return new JdbcModelMetadataRepository(source);
  }

  @Bean(destroyMethod = "close")
  HttpModelMetadataClient modelMetadataClient(ModelMetadataProperties metadata, Clock clock) {
    return new HttpModelMetadataClient(metadata.catalogUrl(), metadata.requestTimeout(), clock);
  }

  @Bean
  ReplyJobTiming replyJobTiming(Environment environment) {
    return Binder.get(environment)
        .bind("mojie.reply-jobs", ReplyJobTiming.class)
        .orElse(ReplyJobTiming.DEFAULT);
  }

  @Bean
  Services agentServices(
      DataSource source,
      TransactionRunner transactions,
      PageCursor cursors,
      ModelGateway model,
      Clock clock,
      UUID processId,
      ReplyJobTiming timing,
      @Value("${MOJIE_DEV_TRACE:false}") boolean traceEnabled) {
    String secret =
        System.getenv()
            .getOrDefault("MOJIE_CURSOR_SIGNING_KEY", "mojie-local-dev-cursor-key-change-me");
    return create(
        source,
        transactions,
        cursors,
        model,
        clock,
        processId,
        secret.getBytes(StandardCharsets.UTF_8),
        traceEnabled,
        timing);
  }

  @Bean
  ReplyJobService replyJobService(Services services) {
    return services.replyJobs();
  }

  @Bean
  ReplyJobQueryService replyJobQueryService(Services services) {
    return services.query();
  }

  @Bean
  ReplyJobEventQueryService replyJobEventQueryService(Services services) {
    return services.events();
  }

  @Bean(destroyMethod = "close")
  ReplyWorkers replyJobExecutor(Services services) {
    return services.executor();
  }

  @Bean(initMethod = "start")
  StartupLifecycle startupLifecycle(Services services, ReplyWorkers executor) {
    return services.startup();
  }

  @Bean(destroyMethod = "close")
  ReplyJobEventStream replyJobEventStream(ReplyJobEventQueryService events) {
    return new ReplyJobEventStream(events);
  }

  @Bean
  HealthService healthService(DataSource source, ReplyWorkers executor) {
    return new HealthService(new JdbcDatabaseProbe(source), executor);
  }

  @Bean
  CapabilityService capabilityService(ProviderRuntime runtime, ReplyWorkers executor) {
    return new CapabilityService(
        executor,
        () -> runtime.config().configured(),
        () -> runtime.config().modelId(),
        runtime::available);
  }
}
