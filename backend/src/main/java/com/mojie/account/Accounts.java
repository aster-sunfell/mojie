package com.mojie.account;

import com.mojie.common.error.BusinessException;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.Semaphore;
import javax.sql.DataSource;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.argon2.Argon2PasswordEncoder;
import org.springframework.stereotype.Service;

@Service
public final class Accounts {
  public record User(UUID id, String username, Instant createdAt) {}

  private final JdbcTemplate db;
  private final Argon2PasswordEncoder passwords =
      Argon2PasswordEncoder.defaultsForSpringSecurity_v5_8();
  private final String dummy = passwords.encode(UUID.randomUUID().toString());
  private final Semaphore loginSlots = new Semaphore(4);
  private final SecureRandom random = new SecureRandom();

  public Accounts(@Qualifier("maintenancePool") DataSource pool) {
    db = new JdbcTemplate(pool);
  }

  static byte[] digest(String token) {
    try {
      return MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.US_ASCII));
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }

  public User lookup(String token) {
    if (token == null || token.length() != 43) return null;
    return db
        .query(
            """
            SELECT u.id,u.username,u.created_at FROM tb_session s JOIN tb_user u ON u.id=s.user_id
            WHERE s.token_hash=? AND s.expires_at>now() AND u.enabled
            """,
            (rs, n) ->
                new User(
                    rs.getObject("id", UUID.class),
                    rs.getString("username"),
                    rs.getTimestamp("created_at").toInstant()),
            digest(token))
        .stream()
        .findFirst()
        .orElse(null);
  }

  public String login(String username, String password) {
    if (username == null || password == null || username.length() > 100 || password.length() > 1024)
      throw invalid();
    if (!loginSlots.tryAcquire()) throw new BusinessException("LOGIN_BUSY", "请稍后再登录");
    try {
      var rows =
          db.queryForList(
              "SELECT id,password_hash FROM tb_user WHERE lower(username)=lower(?) AND enabled AND"
                  + " (login_after IS NULL OR login_after<=now())",
              username.trim());
      String hash = rows.isEmpty() ? dummy : (String) rows.getFirst().get("password_hash");
      if (!passwords.matches(password, hash) || rows.isEmpty()) {
        if (!rows.isEmpty())
          db.update(
              """
UPDATE tb_user SET failed_logins=failed_logins+1,
login_after=CASE WHEN failed_logins >= 4 THEN now()+interval '1 minute' END WHERE id=?
""",
              rows.getFirst().get("id"));
        throw invalid();
      }
      db.update(
          "UPDATE tb_user SET failed_logins=0,login_after=NULL WHERE id=?",
          rows.getFirst().get("id"));
      byte[] bytes = new byte[32];
      random.nextBytes(bytes);
      String token = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
      db.update("DELETE FROM tb_session WHERE expires_at<=now()");
      if (db.update(
              """
              INSERT INTO tb_session(token_hash,user_id,expires_at)
              SELECT ?,id,now()+interval '7 days' FROM tb_user
              WHERE id=? AND enabled AND password_hash=? FOR SHARE
              """,
              digest(token),
              rows.getFirst().get("id"),
              hash)
          != 1) throw invalid();
      return token;
    } finally {
      loginSlots.release();
    }
  }

  private static BusinessException invalid() {
    return new BusinessException("UNAUTHENTICATED", "用户名或密码错误");
  }

  public void logout(String token) {
    db.update("DELETE FROM tb_session WHERE token_hash=?", digest(token));
  }
}
