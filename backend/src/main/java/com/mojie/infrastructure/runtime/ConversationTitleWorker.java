package com.mojie.infrastructure.runtime;

import com.mojie.conversation.service.TitleJobService;
import java.util.concurrent.*;
import org.slf4j.LoggerFactory;

/** Runs title generation independently of the reply executor and its project slots. */
public final class ConversationTitleWorker implements AutoCloseable {
  private final ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor(
      Thread.ofPlatform().daemon().name("conversation-title").factory());
  private final TitleJobService titles;

  public ConversationTitleWorker(TitleJobService titles) {
    this.titles = titles;
  }

  public void start() {
    timer.scheduleWithFixedDelay(() -> {
      try {
        titles.runNext();
      } catch (RuntimeException e) {
        LoggerFactory.getLogger(getClass()).warn("Title job processing interrupted", e);
      }
    }, 0, 1, TimeUnit.SECONDS);
  }

  @Override
  public void close() {
    timer.shutdownNow();
  }
}
