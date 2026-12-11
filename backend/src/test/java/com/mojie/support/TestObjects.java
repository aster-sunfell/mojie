package com.mojie.support;

import com.mojie.infrastructure.skill.SkillObjects;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BiConsumer;

public final class TestObjects implements SkillObjects {
  public RuntimeException readFailure;
  public final Map<String, byte[]> bytes = new ConcurrentHashMap<>();
  public final Map<String, Instant> modified = new ConcurrentHashMap<>();

  public void put(String key, byte[] value) {
    bytes.put(key, value.clone());
    modified.put(key, Instant.now());
  }

  public byte[] get(String key, int limit) {
    if (readFailure != null) throw readFailure;
    return bytes.get(key);
  }

  public void list(String prefix, BiConsumer<String, Instant> visitor) {
    modified.forEach((key, time) -> {
      if (key.startsWith(prefix)) visitor.accept(key, time);
    });
  }

  public void delete(String key) {
    bytes.remove(key);
    modified.remove(key);
  }
}
