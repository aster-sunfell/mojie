package com.mojie.infrastructure.skill;

import java.time.Instant;
import java.util.function.BiConsumer;

public interface SkillObjects {
  void put(String key, byte[] bytes);

  /** Returns null only when the requested object does not exist. */
  byte[] get(String key, int limit);

  void list(String prefix, BiConsumer<String, Instant> visitor);

  void delete(String key);
}
