package com.mojie.config;

import static org.junit.jupiter.api.Assertions.*;

import java.time.Duration;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.core.env.*;
import org.springframework.core.io.ClassPathResource;

class ModelMetadataPropertiesTest {
  private StandardEnvironment environment(Map<String, Object> overrides) throws Exception {
    var env = new StandardEnvironment();
    env.getPropertySources().remove(StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME);
    env.getPropertySources().remove(StandardEnvironment.SYSTEM_PROPERTIES_PROPERTY_SOURCE_NAME);
    for (var source :
        new YamlPropertySourceLoader()
            .load("application", new ClassPathResource("application.yaml")))
      env.getPropertySources().addLast(source);
    env.getPropertySources().addFirst(new MapPropertySource("test", overrides));
    return env;
  }

  @Test
  void yamlPreservesDefaultsAndBindsMetadataSettings() throws Exception {
    var env = environment(Map.of());
    var properties = Binder.get(env).bind("mojie.model.metadata", ModelMetadataProperties.class).get();
    assertEquals(Duration.ofSeconds(5), properties.requestTimeout());
    assertEquals(Duration.ofHours(24), properties.refreshInterval());
    assertEquals(Duration.ofDays(7), properties.maxCacheAge());
    assertEquals(
        "jdbc:postgresql://localhost:5432/mojie", env.getProperty("spring.datasource.url"));
    assertEquals("127.0.0.1", env.getProperty("server.address"));
    assertEquals("false", env.getProperty("spring.flyway.enabled"));
    assertEquals(
        "false", env.getProperty("spring.jackson.serialization.write-dates-as-timestamps"));
    assertEquals("5000", env.getProperty("spring.datasource.hikari.connection-timeout"));
    assertFalse(new ClassPathResource("application.properties").exists());
  }

  @Test
  void invalidCacheSettingsFailAtBinding() throws Exception {
    var env = environment(Map.of("mojie.model.metadata.max-cache-age", "1h"));
    assertThrows(
        RuntimeException.class, () -> Binder.get(env).bind("mojie.model.metadata", ModelMetadataProperties.class));
  }
}
