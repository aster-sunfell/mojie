package com.mojie.infrastructure.runtime;

import com.mojie.agent.model.ReplyClaim;
import com.mojie.agent.model.ReplyJobTiming;
import com.mojie.agent.repository.ReplyJobRepository;
import com.mojie.agent.service.AgentRunner;
import com.mojie.agent.service.ReplyJobLifecycleService;
import com.mojie.agent.service.port.ReplyJobExecutor;
import com.mojie.common.security.UserScope;
import java.util.UUID;
import java.util.concurrent.*;
import org.slf4j.LoggerFactory;

/** Each poll runs on the same worker that will perform the claimed job. */
public final class ReplyWorkers implements ReplyJobExecutor, AutoCloseable {
  private final ScheduledExecutorService workers = Executors.newScheduledThreadPool(2);
  private final ScheduledExecutorService maintenance = Executors.newScheduledThreadPool(2);
  private final ConcurrentMap<UUID, Control> active = new ConcurrentHashMap<>();
  private final ReplyJobLifecycleService lifecycle;
  private final ReplyJobRepository jobs;
  private final AgentRunner runner;
  private final UUID workerId;
  private final ReplyJobTiming timing;
  private volatile boolean started;

  public ReplyWorkers(
      ReplyJobLifecycleService lifecycle,
      ReplyJobRepository jobs,
      AgentRunner runner,
      UUID workerId,
      ReplyJobTiming timing) {
    this.lifecycle = lifecycle;
    this.jobs = jobs;
    this.runner = runner;
    this.workerId = workerId;
    this.timing = timing;
  }

  public void start() {
    started = true;
    for (int i = 0; i < 2; i++)
      workers.scheduleWithFixedDelay(
          () -> safely(this::poll), 0, timing.pollInterval().toMillis(), TimeUnit.MILLISECONDS);
    long heartbeatMillis = timing.heartbeatInterval().toMillis();
    maintenance.scheduleWithFixedDelay(
        () -> safely(this::heartbeat),
        Math.min(1000, heartbeatMillis),
        heartbeatMillis,
        TimeUnit.MILLISECONDS);
    maintenance.scheduleWithFixedDelay(
        () -> safely(() -> lifecycle.sweepTimeouts().forEach(this::signalCancel)),
        0,
        timing.sweepInterval().toMillis(),
        TimeUnit.MILLISECONDS);
  }

  private void safely(Runnable work) {
    try {
      UserScope.runMaintenance(work);
    } catch (RuntimeException e) {
      if (started) LoggerFactory.getLogger(getClass()).warn("Reply worker operation failed", e);
    }
  }

  private void poll() {
    if (!runner.ready() || !started) return;
    ReplyClaim claim = lifecycle.claim(workerId);
    if (claim == null) return;
    Control control = new Control(claim);
    active.put(claim.attemptId(), control);
    var execution =
        new UserScope.Execution(
            claim.callOffset(),
            claim.providerId(),
            claim.providerRevision(),
            control,
            () -> {
              if (!started) throw new CancellationException("Reply worker stopped");
              jobs.fence(claim);
            });
    try (var ignored = UserScope.worker(claim.userId(), execution).bind()) {
      runner.execute(claim.projectId(), claim.replyJobId(), control);
    } finally {
      control.retire();
      active.remove(claim.attemptId(), control);
      Thread.interrupted();
    }
  }

  private void heartbeat() {
    for (Control control : active.values()) {
      if (!jobs.renew(control.claim)) control.stop();
    }
  }

  public void signalCancel(String replyJobId) {
    for (Control control : active.values()) if (control.claim.replyJobId().equals(replyJobId)) control.stop();
  }

  public boolean healthy() {
    return started;
  }

  public int runningThreads() {
    return active.size();
  }

  public void close() {
    started = false;
    active.values().forEach(Control::stop);
    maintenance.shutdownNow();
    workers.shutdownNow();
  }

  private static final class Control implements ExecutionControl {
    final ReplyClaim claim;
    private Thread thread = Thread.currentThread();
    private final java.util.Set<Runnable> callbacks = new java.util.HashSet<>();
    private volatile boolean cancelled;

    Control(ReplyClaim claim) {
      this.claim = claim;
    }

    public boolean cancelled() {
      return cancelled;
    }

    public synchronized Registration register(Runnable callback) {
      if (cancelled) callback.run();
      else callbacks.add(callback);
      return () -> unregister(callback);
    }

    private synchronized void unregister(Runnable callback) {
      callbacks.remove(callback);
    }

    synchronized void stop() {
      if (thread == null || cancelled) return;
      cancelled = true;
      thread.interrupt();
      callbacks.forEach(Runnable::run);
    }

    synchronized void retire() {
      thread = null;
      callbacks.clear();
    }
  }
}
