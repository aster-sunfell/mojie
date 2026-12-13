package com.mojie.config;

import static org.junit.jupiter.api.Assertions.*;

import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.BindException;
import org.springframework.mock.env.MockEnvironment;

class ReplyJobTimingTest {
  private final AgentConfiguration config = new AgentConfiguration();

  @Test
  void defaultsMatchProductionAndPartialOverridesKeepOtherIntervals() {
    var env = new MockEnvironment();
    var defaults = config.replyJobTiming(env);
    assertEquals(Duration.ofSeconds(60), defaults.leaseDuration());
    assertEquals(Duration.ofSeconds(15), defaults.heartbeatInterval());
    assertEquals(Duration.ofSeconds(2), defaults.sweepInterval());
    assertEquals(Duration.ofMillis(250), defaults.pollInterval());
    assertEquals(Duration.ofSeconds(2), defaults.retryDelay());

    env.setProperty("mojie.reply-jobs.retry-delay", "100ms");
    var overrides = config.replyJobTiming(env);
    assertEquals(Duration.ofMillis(100), overrides.retryDelay());
    assertEquals(defaults.leaseDuration(), overrides.leaseDuration());
  }

  @Test
  void rejectsInvalidTimersAndHeartbeatsThatCannotRenewInTime() {
    for (String invalid : new String[] {"-1s", "0ms", "1500us"}) {
      var env = new MockEnvironment().withProperty("mojie.reply-jobs.poll-interval", invalid);
      assertThrows(BindException.class, () -> config.replyJobTiming(env));
    }
    var env = new MockEnvironment().withProperty("mojie.reply-jobs.lease-duration", "15s");
    assertThrows(BindException.class, () -> config.replyJobTiming(env));
  }
}
