package com.mojie.support;

import com.fasterxml.jackson.databind.json.JsonMapper;
import java.net.URI;
import java.net.http.*;
import java.nio.file.*;
import java.security.SecureRandom;
import java.util.*;
import javax.sql.DataSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.argon2.Argon2PasswordEncoder;

public final class TestAccount {
  public static final UUID OWNER = UUID.fromString("00000000-0000-4000-8000-000000000001");

  public static Path keys(Path dir) throws Exception {
    byte[] bytes = new byte[32];
    new SecureRandom().nextBytes(bytes);
    return Files.writeString(
        dir.resolve("provider.keys"), "1=" + Base64.getEncoder().encodeToString(bytes));
  }

  public static String login(DataSource source, HttpClient http, String base, boolean owner)
      throws Exception {
    String name = UUID.randomUUID().toString(), password = UUID.randomUUID().toString();
    String hash = Argon2PasswordEncoder.defaultsForSpringSecurity_v5_8().encode(password);
    var db = new JdbcTemplate(source);
    if (owner)
      db.update(
          "UPDATE tb_user SET enabled=true,username=?,password_hash=? WHERE id=?",
          name,
          hash,
          OWNER);
    else db.update("INSERT INTO tb_user(username,password_hash) VALUES(?,?)", name, hash);
    var req =
        HttpRequest.newBuilder(URI.create(base + "/auth/login"))
            .header("Content-Type", "application/json")
            .header("X-Mojie-Request", "1")
            .POST(
                HttpRequest.BodyPublishers.ofString(
                    JsonMapper.builder()
                        .build()
                        .writeValueAsString(Map.of("username", name, "password", password))))
            .build();
    var result = http.send(req, HttpResponse.BodyHandlers.ofString());
    if (result.statusCode() != 200) throw new AssertionError(result.body());
    return result.headers().firstValue("Set-Cookie").orElseThrow().split(";", 2)[0];
  }
}
