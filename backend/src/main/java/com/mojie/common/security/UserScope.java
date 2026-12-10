package com.mojie.common.security;

import com.mojie.common.cancellation.QueryCancellation;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

/** Explicitly carried across asynchronous work. An unbound thread has no tenant rows. */
public final class UserScope {
  private static final ThreadLocal<UserScope> CURRENT = new ThreadLocal<>();
  private final java.util.Map<Object, Object> values =
      new java.util.concurrent.ConcurrentHashMap<>();

  @SuppressWarnings("unchecked")
  public static <T> T once(Object key, Supplier<T> load) {
    var scope = CURRENT.get();
    if (scope == null || scope.maintenance) throw new IllegalStateException("User scope required");
    return (T) scope.values.computeIfAbsent(key, ignored -> load.get());
  }

  private final BooleanSupplier sessionValid;

  public static boolean sessionValid() {
    var scope = CURRENT.get();
    return scope == null || scope.sessionValid.getAsBoolean();
  }

  public record Execution(
      int callOffset,
      UUID providerId,
      long providerRevision,
      QueryCancellation cancellation,
      Runnable checkWriteOwnership) {}

  private final Execution execution;

  public static UserScope worker(UUID user, Execution execution) {
    return new UserScope(user, false, () -> true, execution);
  }

  public static Execution execution() {
    UserScope scope = CURRENT.get();
    return scope == null ? null : scope.execution;
  }

  public static int storedCallIndex(int index) {
    return execution() == null ? index : index + execution().callOffset();
  }

  private final UUID user;
  private final boolean maintenance;

  private UserScope(
      UUID user, boolean maintenance, BooleanSupplier sessionValid, Execution execution) {
    this.execution = execution;
    this.sessionValid = sessionValid;
    this.user = user;
    this.maintenance = maintenance;
  }

  public static UserScope user(UUID user, BooleanSupplier sessionValid) {
    return new UserScope(user, false, sessionValid, null);
  }

  private static UserScope maintenance() {
    return new UserScope(null, true, () -> true, null);
  }

  public static UUID id() {
    return CURRENT.get() == null ? null : CURRENT.get().user;
  }

  public static boolean privileged() {
    return CURRENT.get() != null && CURRENT.get().maintenance;
  }

  public static Runnable capture(Runnable work) {
    UserScope captured = CURRENT.get();
    return () -> {
      try (var ignored = bind(captured)) {
        work.run();
      }
    };
  }

  public static void runMaintenance(Runnable work) {
    try (var ignored = maintenance().bind()) {
      work.run();
    }
  }

  public interface Binding extends AutoCloseable {
    @Override
    void close();
  }

  public Binding bind() {
    return bind(this);
  }

  private static Binding bind(UserScope scope) {
    UserScope previous = CURRENT.get();
    CURRENT.set(scope);
    return () -> {
      if (previous == null) CURRENT.remove();
      else CURRENT.set(previous);
    };
  }
}
