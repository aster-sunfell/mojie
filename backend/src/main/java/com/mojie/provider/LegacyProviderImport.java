package com.mojie.provider;

import com.mojie.agent.model.ModelApiConfig;
import com.mojie.common.security.UserScope;
import java.io.IOException;
import java.util.Map;
import java.util.UUID;
import javax.sql.DataSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionTemplate;

/** Operator-only migration from the former single-author deployment. */
public final class LegacyProviderImport {
  private static final UUID OWNER = UUID.fromString("00000000-0000-4000-8000-000000000001");

  private LegacyProviderImport() {}

  public static void run(Map<String, String> env) throws IOException {
    var source =
        new DriverManagerDataSource(
            required(env, "MOJIE_DB_URL"),
            required(env, "MOJIE_DB_USER"),
            required(env, "MOJIE_DB_PASSWORD"));
    var vault = new ProviderVault(required(env, "MOJIE_PROVIDER_KEY_FILE"));
    var config = ModelApiConfig.from(env);
    var window = env.getOrDefault("MOJIE_MODEL_CONTEXT_TOKENS", "").trim();
    boolean added =
        migrate(
            source,
            vault,
            env.getOrDefault("MOJIE_PROVIDER_ALLOWED_ORIGINS", ""),
            config,
            window.isEmpty() ? null : Integer.valueOf(window));
    System.out.println(added ? "Provider migrated." : "Provider already migrated.");
  }

  private static String required(Map<String, String> env, String name) {
    var value = env.get(name);
    if (value == null || value.isBlank()) throw new IllegalArgumentException("Missing " + name);
    return value;
  }

  public static boolean migrate(
      DataSource source,
      ProviderVault vault,
      String allowedOrigins,
      ModelApiConfig config,
      Integer window) {
    var db = new JdbcTemplate(source);
    var providers = new Providers(source, vault, allowedOrigins);
    var tx = new TransactionTemplate(new DataSourceTransactionManager(source));
    try (var ignored = UserScope.user(OWNER, () -> true).bind()) {
      return Boolean.TRUE.equals(
          tx.execute(
              status -> {
                db.execute("SET LOCAL ROLE mojie_tenant");
                db.queryForObject(
                    "SELECT set_config('mojie.user_id', ?, true)", String.class, OWNER.toString());
                int claimed =
                    db.update(
                        "INSERT INTO tb_provider_import DEFAULT VALUES ON CONFLICT DO NOTHING");
                if (claimed == 0) return false;
                if (!config.configured())
                  throw new IllegalArgumentException("Missing legacy model credential");
                providers.save(
                    null,
                    new Providers.Input(
                        "原服务器配置",
                        config.baseUrl(),
                        config.apiPath(),
                        config.modelId(),
                        window,
                        config.apiKey(),
                        null));
                return true;
              }));
    }
  }
}
