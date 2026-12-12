package com.mojie.account.repository.jdbc;

import com.mojie.account.model.AccountUser;
import com.mojie.account.repository.AccountRepository;
import java.util.UUID;
import javax.sql.DataSource;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class JdbcAccountRepository implements AccountRepository {
  private final JdbcTemplate db;

  public JdbcAccountRepository(@Qualifier("maintenancePool") DataSource source) {
    db = new JdbcTemplate(source);
  }

  @Override
  public AccountUser findSessionUser(byte[] tokenHash) {
    return db
        .query(
            """
            SELECT u.id,u.username,u.created_at FROM tb_session s JOIN tb_user u ON u.id=s.user_id
            WHERE s.token_hash=? AND s.expires_at>now() AND u.enabled
            """,
            (rs, n) ->
                new AccountUser(
                    rs.getObject("id", UUID.class),
                    rs.getString("username"),
                    rs.getTimestamp("created_at").toInstant()),
            tokenHash)
        .stream()
        .findFirst()
        .orElse(null);
  }

  @Override
  public LoginCredential findLoginCredential(String username) {
    return db.query(
        """
        SELECT id,password_hash FROM tb_user WHERE lower(username)=lower(?) AND enabled
          AND (login_after IS NULL OR login_after<=now())
        """,
        (rs, n) -> new LoginCredential(rs.getObject("id", UUID.class), rs.getString("password_hash")),
        username).stream().findFirst().orElse(null);
  }

  @Override
  public void recordFailedLogin(UUID userId) {
    db.update("""
        UPDATE tb_user SET failed_logins=failed_logins+1,
          login_after=CASE WHEN failed_logins >= 4 THEN now()+interval '1 minute' END WHERE id=?
        """, userId);
  }

  @Override
  public void resetFailedLogins(UUID userId) {
    db.update("UPDATE tb_user SET failed_logins=0,login_after=NULL WHERE id=?", userId);
  }

  @Override
  public void deleteExpiredSessions() {
    db.update("DELETE FROM tb_session WHERE expires_at<=now()");
  }

  @Override
  public int insertSession(byte[] tokenHash, LoginCredential credential) {
    return db.update("""
        INSERT INTO tb_session(token_hash,user_id,expires_at)
        SELECT ?,id,now()+interval '7 days' FROM tb_user
        WHERE id=? AND enabled AND password_hash=? FOR SHARE
        """, tokenHash, credential.userId(), credential.passwordHash());
  }

  @Override
  public void deleteSession(byte[] tokenHash) {
    db.update("DELETE FROM tb_session WHERE token_hash=?", tokenHash);
  }
}
