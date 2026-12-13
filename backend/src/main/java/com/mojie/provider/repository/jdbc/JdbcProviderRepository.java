package com.mojie.provider.repository.jdbc;

import com.mojie.provider.model.ProviderSummary;
import com.mojie.provider.repository.ProviderRepository;
import java.util.List;
import java.util.UUID;
import javax.sql.DataSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class JdbcProviderRepository implements ProviderRepository {
  private final JdbcTemplate db;

  public JdbcProviderRepository(DataSource source) {
    db = new JdbcTemplate(source);
  }

  @Override
  public List<ProviderSummary> list() {
    return db.query("""
        SELECT id,name,base_url,api_path,model_id,context_tokens,is_default,revision,updated_at
        FROM tb_provider ORDER BY is_default DESC,name,id
        """, (rs, n) -> new ProviderSummary(
            rs.getObject("id", UUID.class), rs.getString("name"), rs.getString("base_url"),
            rs.getString("api_path"), rs.getString("model_id"), rs.getObject("context_tokens", Integer.class),
            rs.getBoolean("is_default"), rs.getLong("revision"), rs.getTimestamp("updated_at")));
  }

  @Override
  public void lockOwner() {
    db.queryForList("SELECT pg_advisory_xact_lock(hashtextextended(mojie_owner()::text, 0))");
  }

  @Override
  public Stored find(UUID id) {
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
    return rows.isEmpty() ? null : rows.getFirst();
  }

  @Override
  public void insert(SettingsWrite s) {
    db.update("""
        INSERT INTO tb_provider(id,name,base_url,api_path,model_id,context_tokens,secret,key_version,is_default)
        VALUES(?,?,?,?,?,?,?,?,NOT EXISTS(SELECT FROM tb_provider WHERE is_default))
        """, s.id(), s.name(), s.origin(), s.path(), s.model(), s.contextTokens(), s.ciphertext(), s.keyVersion());
  }

  @Override
  public void update(SettingsWrite s) {
    db.update("""
        UPDATE tb_provider SET name=?,base_url=?,api_path=?,model_id=?,context_tokens=?,secret=?,
          key_version=?,revision=revision+1,updated_at=now() WHERE id=?
        """, s.name(), s.origin(), s.path(), s.model(), s.contextTokens(), s.ciphertext(), s.keyVersion(), s.id());
  }

  @Override
  public void clearDefault() {
    db.update("UPDATE tb_provider SET is_default=false WHERE is_default");
  }

  @Override
  public int setDefault(UUID id) {
    return db.update("UPDATE tb_provider SET is_default=true WHERE id=?", id);
  }

  @Override
  public int delete(UUID id) {
    return db.update("DELETE FROM tb_provider WHERE id=?", id);
  }
}
