package com.mojie.infrastructure.model;

import java.time.*;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;

public final class RetryAfter {
  private RetryAfter() {}

  public static long seconds(String header) {
    if (header == null) return 0;
    try {
      return Math.clamp(Long.parseLong(header.trim()), 0, Integer.MAX_VALUE);
    } catch (NumberFormatException e) {
      try {
        Instant date =
            ZonedDateTime.parse(header, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant();
        return Math.clamp(
            Duration.between(Instant.now(), date).toSeconds() + 1, 0, Integer.MAX_VALUE);
      } catch (DateTimeParseException invalidDate) {
        return 0;
      }
    }
  }
}
