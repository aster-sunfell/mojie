package com.mojie.support;

import com.mojie.agent.model.CancelResult;
import com.mojie.agent.model.ModelApiConfig;
import com.mojie.agent.model.ReplyJobTiming;
import com.mojie.support.ReplyJobFixture.*;
import com.mojie.agent.service.port.ModelGateway;
import com.mojie.common.pagination.PageCursor;
import com.mojie.config.AgentConfiguration;
import java.time.Clock;
import java.time.Duration;
import java.util.UUID;
import javax.sql.DataSource;

public final class RuntimeFixture implements AutoCloseable {
  public static final ReplyJobTiming FAST_TIMING =
      new ReplyJobTiming(
          Duration.ofSeconds(5),
          Duration.ofSeconds(1),
          Duration.ofMillis(500),
          Duration.ofMillis(100),
          Duration.ofMillis(100));

  private final AgentConfiguration.Services services;
  private final ReplyJobFixture jobs;
  private final Config config;

  public RuntimeFixture(
      DataSource source,
      ModelGateway model,
      Clock clock,
      String prompt,
      String modelId,
      int output,
      byte[] key) {
    this(source, model, clock, prompt, modelId, output, key, ModelApiConfig.MESSAGES);
  }

  public RuntimeFixture(
      DataSource source,
      ModelGateway model,
      Clock clock,
      String prompt,
      String modelId,
      int output,
      byte[] key,
      String path) {
    this(source, model, clock, prompt, modelId, output, key, path, 1_000_000);
  }

  public RuntimeFixture(
      DataSource source,
      ModelGateway model,
      Clock clock,
      String prompt,
      String modelId,
      int output,
      byte[] key,
      String path,
      int window) {
    jobs = TestServices.admission(source);
    config = new Config(prompt, "[]", modelId, java.util.Map.of(
        "contextWindowTokens", window, "apiPath", path, "maxOutputTokens", output));
    services =
        AgentConfiguration.create(
            source,
            TestServices.transactions(source),
            PageCursor.configured(),
            model,
            clock,
            UUID.randomUUID(),
            key,
            true,
            FAST_TIMING);
    services.replyJobs().conversationRuntime((job, context, tools) -> new com.mojie.agent.service.port.ConversationRuntime.Plan(
        new com.mojie.agent.service.loop.LoopInput(context,job.instruction(),job.systemPrompt(),job.modelId(),
            job.maxOutputTokens(),job.deadline()),
        com.mojie.agent.service.loop.LoopLimits.defaults().withContextWindowTokens(job.contextWindowTokens()), tools));
  }

  public void start() {
    services.startup().start();
  }

  public Receipt submit(Request request) {
    var existing = jobs.findExisting(request);
    return existing.orElseGet(() -> jobs.create(request, config));
  }

  public CancelResult cancel(String project, String job) {
    return services.replyJobs().cancelProjectReplyJob(project, job);
  }

  public int runningThreads() {
    return services.executor().runningThreads();
  }

  public void close() {
    services.executor().close();
  }
}
