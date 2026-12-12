package com.mojie.config;

import com.mojie.agent.service.port.ModelGateway.*;
import com.mojie.common.error.BusinessException;
import com.mojie.common.security.UserScope;
import com.mojie.common.transaction.TransactionRunner;
import com.mojie.conversation.repository.jdbc.JdbcTitleJobRepository;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.*;
import org.slf4j.LoggerFactory;

/** Runs title generation independently of the reply executor and its project slots. */
public final class ConversationTitleWorker implements AutoCloseable {
  @FunctionalInterface
  interface Generator {
    Response call(JdbcTitleJobRepository.Input input, Request request) throws ModelException;
  }

  private final ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor(
      Thread.ofPlatform().daemon().name("conversation-title").factory());
  private final JdbcTitleJobRepository jobs;
  private final TransactionRunner tx;
  private final Generator model;

  ConversationTitleWorker(JdbcTitleJobRepository jobs, TransactionRunner tx, Generator model) {
    this.jobs = jobs;
    this.tx = tx;
    this.model = model;
  }

  public void start() {
    timer.scheduleWithFixedDelay(() -> {
      try {
        runNext();
      } catch (RuntimeException e) {
        LoggerFactory.getLogger(getClass()).warn("Title job processing interrupted", e);
      }
    }, 0, 1, TimeUnit.SECONDS);
  }

  void runNext() {
    UserScope.runMaintenance(() -> {
      var job = jobs.claim();
      if (job == null) return;
      try (var ignored = UserScope.user(UUID.fromString(job.userId()), () -> true).bind()) {
        var input = jobs.input(job.id());
        if (input == null || !"TEMPORARY".equals(input.titleSource())) {
          finish(job, null, null, null);
        } else if (job.attemptCount() > 3) {
          finish(job, null, "TITLE_TIMEOUT", "命名任务超时");
        } else {
          try {
            String title = generate(input);
            finish(job, title, null, null);
          } catch (ModelException e) {
            finish(job, null, e.code(), "生成标题失败");
          } catch (BusinessException e) {
            finish(job, null, e.code(), "命名供应商配置不可用");
          }
        }
      }
    });
  }

  private String generate(JdbcTitleJobRepository.Input input) throws ModelException {
    Request request = new Request(
        "Generate a short plain-text conversation title in the author's language based on the first message. Return only the title, within 40 characters.",
        List.of(Message.user(input.content())), List.of(), input.modelId(), 128, 30000);
    Response response = model.call(input, request);
    if (response == null || response.finishReason() != FinishReason.FINAL || response.text() == null)
      throw new ModelException("INVALID_TITLE", "模型未返回完整标题");
    String title = response.text().strip().replaceAll("\\s+", " ");
    if (title.isEmpty()) throw new ModelException("INVALID_TITLE", "模型返回了空标题");
    int length = Math.min(40, title.codePointCount(0, title.length()));
    return title.substring(0, title.offsetByCodePoints(0, length));
  }

  private void finish(JdbcTitleJobRepository.Claim job, String title, String code, String detail) {
    tx.required(() -> {
      jobs.finish(job, title, code, detail);
      return null;
    });
  }

  public void close() {
    timer.shutdownNow();
  }
}
