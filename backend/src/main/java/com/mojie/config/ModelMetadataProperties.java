package com.mojie.config;

import java.net.URI;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties("mojie.model.metadata")
public record ModelMetadataProperties(
    URI catalogUrl, Duration requestTimeout, Duration refreshInterval, Duration maxCacheAge) {
  public ModelMetadataProperties {
    if (catalogUrl == null
        || !java.util.Set.of("https", "http").contains(catalogUrl.getScheme())
        || catalogUrl.getHost() == null
        || catalogUrl.getUserInfo() != null
        || catalogUrl.getQuery() != null
        || catalogUrl.getFragment() != null)
      throw new IllegalArgumentException("Invalid model metadata catalog URL");
    for (Duration duration : new Duration[] {requestTimeout, refreshInterval, maxCacheAge})
      if (duration == null || duration.isNegative() || duration.isZero())
        throw new IllegalArgumentException("Model metadata durations must be positive");
    if (maxCacheAge.compareTo(refreshInterval) < 0)
      throw new IllegalArgumentException(
          "Model metadata max-cache-age must cover refresh-interval");
  }
}
