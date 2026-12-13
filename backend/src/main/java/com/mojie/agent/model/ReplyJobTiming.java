package com.mojie.agent.model;

import java.time.Duration;

/** Shared by the database lease, retry scheduler and worker timers. */
public record ReplyJobTiming(
    Duration leaseDuration,
    Duration heartbeatInterval,
    Duration sweepInterval,
    Duration pollInterval,
    Duration retryDelay) {
  public static final ReplyJobTiming DEFAULT = new ReplyJobTiming(null, null, null, null, null);

  public ReplyJobTiming {
    leaseDuration = positive(leaseDuration, 60_000);
    heartbeatInterval = positive(heartbeatInterval, 15_000);
    sweepInterval = positive(sweepInterval, 2_000);
    pollInterval = positive(pollInterval, 250);
    retryDelay = positive(retryDelay, 2_000);
    if (heartbeatInterval.compareTo(leaseDuration) >= 0)
      throw new IllegalArgumentException("Heartbeat interval must be shorter than the lease");
  }

  private static Duration positive(Duration value, long defaultMillis) {
    if (value == null) return Duration.ofMillis(defaultMillis);
    if (value.toMillis() < 1 || value.getNano() % 1_000_000 != 0)
      throw new IllegalArgumentException("Reply job durations must be positive whole milliseconds");
    return value;
  }
}
