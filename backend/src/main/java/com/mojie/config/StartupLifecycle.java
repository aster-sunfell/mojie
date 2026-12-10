package com.mojie.config;

import com.mojie.common.security.UserScope;
import com.mojie.infrastructure.runtime.ReplyWorkers;
import org.flywaydb.core.Flyway;

public final class StartupLifecycle {
  private final Flyway flyway;
  private final ReplyWorkers workers;
  private boolean started;

  public StartupLifecycle(Flyway flyway, ReplyWorkers workers) {
    this.flyway = flyway;
    this.workers = workers;
  }

  public synchronized void start() {
    if (started) return;
    UserScope.runMaintenance(flyway::migrate);
    workers.start();
    started = true;
  }
}
