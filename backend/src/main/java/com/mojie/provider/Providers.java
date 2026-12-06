package com.mojie.provider;

import com.mojie.agent.model.ModelApiConfig;
import com.mojie.common.error.BusinessException;
import com.mojie.common.security.UserScope;
import java.util.*;
import javax.sql.DataSource;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class Providers {
  public record Input(
      String name,
      String baseUrl,
      String apiPath,
      String modelId,
      Integer contextTokens,
      String apiKey,
      Long revision) {
    @Override
    public String toString() {
      return "Provider input [redacted]";
    }
  }

  public record Selection(UUID id, long revision, ModelApiConfig config, Integer contextTokens) {}

  private final JdbcTemplate db;
  private final ProviderVault vault;
  private final Set<String> origins = new TreeSet<>();

  public Providers(
      DataSource source,
      ProviderVault vault,
      @Value("${mojie.provider.allowed-origins:}") String custom) {
    db = new JdbcTemplate(source);
    this.vault = vault;
    origins.addAll(
        List.of(
            "https://api.openai.com",
            "https://api.anthropic.com",
            "https://api.siliconflow.cn",
            "https://api.siliconflow.com"));
    for (String url : custom.split(","))
      if (!url.isBlank()) origins.add(ModelApiConfig.normalizeBaseUrl(url.trim()));
  }

  public Map<String, Object> list() {
    var rows =
        db.queryForList(
            """
SELECT id,name,base_url AS "baseUrl",api_path AS "apiPath",model_id AS "modelId",
       context_tokens AS "contextTokens",is_default AS "isDefault",revision,updated_at AS "updatedAt"
FROM tb_provider ORDER BY is_default DESC,name,id
""");
    return Map.of("items", rows, "origins", origins);
  }

  private void lockOwner() {
    db.queryForList("SELECT pg_advisory_xact_lock(hashtextextended(mojie_owner()::text, 0))");
  }

  @Transactional
  public UUID save(UUID id, Input input) {
    lockOwner();
    String origin = ModelApiConfig.normalizeBaseUrl(input.baseUrl());
    if (!origins.contains(origin)) throw new IllegalArgumentException("供应商地址尚未由管理员启用");
    if (!Set.of(ModelApiConfig.MESSAGES, ModelApiConfig.CHAT_COMPLETIONS)
            .contains(Objects.toString(input.apiPath(), ""))
        || input.name() == null
        || input.name().isBlank()
        || input.name().length() > 100
        || input.modelId() == null
        || input.modelId().isBlank()
        || input.modelId().length() > 256
        || input.contextTokens() != null && input.contextTokens() < 1)
      throw new IllegalArgumentException("请检查名称、协议、模型和上下文窗口");
    String secret = input.apiKey();
    Stored old = id == null ? null : stored(id);
    if (old != null && !Objects.equals(input.revision(), old.revision()))
      throw new BusinessException("VERSION_CONFLICT", "配置已更新，请刷新");
    if (secret == null || secret.isBlank()) {
      if (old == null || !old.origin().equals(origin))
        throw new IllegalArgumentException("请为此地址输入 API Key");
      secret = decrypt(old);
    }
    secret = secret.strip();
    if (secret.length() > 8192 || secret.chars().anyMatch(c -> c < 33 || c > 126))
      throw new IllegalArgumentException("API Key 格式有误");
    if (id == null) id = UUID.randomUUID();
    byte[] sealed = vault.encrypt(UserScope.id(), id, origin, secret);
    if (old == null) {
      db.update(
          """
INSERT INTO tb_provider(id,name,base_url,api_path,model_id,context_tokens,secret,key_version,is_default)
VALUES(?,?,?,?,?,?,?,?,NOT EXISTS(SELECT FROM tb_provider WHERE is_default))
""",
          id,
          input.name().trim(),
          origin,
          input.apiPath(),
          input.modelId().trim(),
          input.contextTokens(),
          sealed,
          vault.version());
    } else {
      db.update(
          """
          UPDATE tb_provider SET name=?,base_url=?,api_path=?,model_id=?,context_tokens=?,secret=?,
          key_version=?,revision=revision+1,updated_at=now() WHERE id=?
          """,
          input.name().trim(),
          origin,
          input.apiPath(),
          input.modelId().trim(),
          input.contextTokens(),
          sealed,
          vault.version(),
          id);
    }
    return id;
  }

  @Transactional
  public void activate(UUID id) {
    lockOwner();
    db.update("UPDATE tb_provider SET is_default=false WHERE is_default");
    if (db.update("UPDATE tb_provider SET is_default=true WHERE id=?", id) != 1) throw missing();
  }

  @Transactional
  public void remove(UUID id) {
    lockOwner();
    if (db.update("DELETE FROM tb_provider WHERE id=?", id) != 1) throw missing();
  }

  private record Stored(
      UUID id,
      long revision,
      String origin,
      String path,
      String model,
      Integer contextTokens,
      int keyVersion,
      byte[] ciphertext) {}

  private Stored stored(UUID id) {
    String where = id == null ? "is_default" : "id=?";
    var rows =
        db.query(
            "SELECT * FROM tb_provider WHERE " + where,
            (rs, n) ->
                new Stored(
                    rs.getObject("id", UUID.class),
                    rs.getLong("revision"),
                    rs.getString("base_url"),
                    rs.getString("api_path"),
                    rs.getString("model_id"),
                    rs.getObject("context_tokens", Integer.class),
                    rs.getInt("key_version"),
                    rs.getBytes("secret")),
            id == null ? new Object[0] : new Object[] {id});
    if (id != null && rows.isEmpty()) throw missing();
    return rows.isEmpty() ? null : rows.getFirst();
  }

  private String decrypt(Stored row) {
    return vault.decrypt(
        row.keyVersion(), UserScope.id(), row.id(), row.origin(), row.ciphertext());
  }

  public Selection selection(UUID id) {
    var row = stored(id);
    if (row == null)
      return new Selection(
          null, 0, new ModelApiConfig(ModelApiConfig.MESSAGES, null, null, "unconfigured"), null);
    if (!origins.contains(row.origin())) throw new BusinessException("MODEL_ERROR", "供应商地址已停用");
    var config = new ModelApiConfig(row.path(), row.origin(), decrypt(row), row.model());
    return new Selection(row.id(), row.revision(), config, row.contextTokens());
  }

  private static BusinessException missing() {
    return new BusinessException("RESOURCE_NOT_FOUND", "供应商配置不存在");
  }
}
