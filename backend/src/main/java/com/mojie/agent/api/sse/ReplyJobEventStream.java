package com.mojie.agent.api.sse;

import com.mojie.common.security.UserScope;

import com.mojie.agent.model.ReplyJobEvent;
import com.mojie.agent.service.ReplyJobEventQueryService;
import com.mojie.common.error.BusinessException;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/** Bounded SSE subscriptions, independent of agent workers and of slow clients. */
public final class ReplyJobEventStream implements AutoCloseable {
  private static final int MAX_CONNECTIONS = 20;
  private final ReplyJobEventQueryService query;
  private final Semaphore capacity = new Semaphore(MAX_CONNECTIONS);
  private final Set<Subscription> subscriptions = ConcurrentHashMap.newKeySet();
  private final ScheduledThreadPoolExecutor timer =
      new ScheduledThreadPoolExecutor(
          2,
          runnable -> {
            Thread thread = new Thread(runnable, "mojie-sse-timer");
            thread.setDaemon(true);
            return thread;
          });
  private final ThreadPoolExecutor delivery =
      new ThreadPoolExecutor(
          MAX_CONNECTIONS,
          MAX_CONNECTIONS,
          0,
          TimeUnit.MILLISECONDS,
          new ArrayBlockingQueue<>(MAX_CONNECTIONS),
          runnable -> {
            Thread thread = new Thread(runnable, "mojie-sse-delivery");
            thread.setDaemon(true);
            return thread;
          });

  public ReplyJobEventStream(ReplyJobEventQueryService query) {
    this.query = query;
    timer.setRemoveOnCancelPolicy(true);
  }

  public static final class CapacityExceeded extends BusinessException {
    public CapacityExceeded() {
      super(
          "STREAM_CAPACITY_EXCEEDED",
          "Too many active event streams; retry or poll the job snapshot");
    }
  }

  public SseEmitter open(String replyJobId, long cursor) {
    if (!capacity.tryAcquire()) throw new CapacityExceeded();
    Subscription subscription = new Subscription(replyJobId, cursor);
    subscriptions.add(subscription);
    try {
      ScheduledFuture<?> task =
          timer.scheduleAtFixedRate(subscription::dispatch, 0, 500, TimeUnit.MILLISECONDS);
      subscription.timerTask.set(task);
      if (subscription.closed.get()) task.cancel(false);
      return subscription.emitter;
    } catch (RuntimeException e) {
      subscription.stop();
      throw e;
    }
  }

  private final class Subscription {

    final Runnable deliver = UserScope.capture(this::send);
    final String replyJobId;
    final SseEmitter emitter = new SseEmitter(0L);
    final AtomicBoolean closed = new AtomicBoolean();
    final AtomicBoolean inFlight = new AtomicBoolean();
    final AtomicReference<ScheduledFuture<?>> timerTask = new AtomicReference<>();
    long cursor;
    long lastHeartbeat = System.nanoTime();

    Subscription(String replyJobId, long cursor) {
      this.replyJobId = replyJobId;
      this.cursor = cursor;
      emitter.onCompletion(this::stop);
      emitter.onTimeout(this::stop);
      emitter.onError(error -> stop());
    }

    void stop() {
      if (!closed.compareAndSet(false, true)) return;
      ScheduledFuture<?> task = timerTask.get();
      if (task != null) task.cancel(false);
      subscriptions.remove(this);
      capacity.release();
    }

    void dispatch() {
      if (closed.get() || !inFlight.compareAndSet(false, true)) return;
      try {
        delivery.execute(deliver);
      } catch (RejectedExecutionException e) {
        inFlight.set(false);
        stop();
        emitter.completeWithError(e);
      }
    }

    void send() {
      try {
        if (closed.get()) return;
        if (!UserScope.sessionValid()) {
          stop();
          emitter.complete();
          return;
        }
        var batch = query.events(replyJobId, cursor, 100);
        for (ReplyJobEvent stored : batch) {
          if (closed.get()) return;
          cursor = stored.seq();
          ReplyJobEvent event = ReplyJobEventQueryService.forAuthor(replyJobId, stored);
          if (event == null) continue;
          emitter.send(
              SseEmitter.event()
                  .id(Long.toString(event.seq()))
                  .name(event.type())
                  .data(
                      Map.of(
                          "schemaVersion",
                          3,
                          "replyJobId",
                          replyJobId,
                          "seq",
                          event.seq(),
                          "type",
                          event.type(),
                          "payload",
                          event.payload())));
        }
        if (System.nanoTime() - lastHeartbeat >= TimeUnit.SECONDS.toNanos(15)) {
          emitter.send(SseEmitter.event().comment("heartbeat"));
          lastHeartbeat = System.nanoTime();
        }
        Map<String, Object> snapshot = batch.isEmpty() ? query.detail(replyJobId) : null;
        boolean terminalSnapshot =
            snapshot != null
                && Set.of("SUCCEEDED", "FAILED", "CANCELLED").contains(snapshot.get("status"))
                && cursor >= ((Number) snapshot.get("lastEventSeq")).longValue();
        if (terminalSnapshot
            || batch.stream()
                .anyMatch(
                    event ->
                        Set.of("reply_job.succeeded", "reply_job.failed", "reply_job.cancelled")
                            .contains(event.type()))) {
          stop();
          emitter.complete();
        }
      } catch (Exception e) {
        stop();
        emitter.completeWithError(e);
      } finally {
        inFlight.set(false);
      }
    }
  }

  @Override
  public void close() {
    timer.shutdownNow();
    for (Subscription subscription : subscriptions) {
      subscription.stop();
      subscription.emitter.complete();
    }
    delivery.shutdownNow();
  }
}
