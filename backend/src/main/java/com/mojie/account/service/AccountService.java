package com.mojie.account.service;

import com.mojie.account.model.AccountUser;
import com.mojie.account.repository.AccountRepository;
import com.mojie.common.error.BusinessException;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.util.*;
import java.util.concurrent.Semaphore;
import org.springframework.security.crypto.argon2.Argon2PasswordEncoder;
import org.springframework.stereotype.Service;

@Service
public final class AccountService {
  private final AccountRepository accounts;
  private final Argon2PasswordEncoder passwords =
      Argon2PasswordEncoder.defaultsForSpringSecurity_v5_8();
  private final String dummy = passwords.encode(UUID.randomUUID().toString());
  private final Semaphore loginSlots = new Semaphore(4);
  private final SecureRandom random = new SecureRandom();

  public AccountService(AccountRepository accounts) {
    this.accounts = accounts;
  }

  static byte[] digest(String token) {
    try {
      return MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.US_ASCII));
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }

  public AccountUser lookup(String token) {
    if (token == null || token.length() != 43) return null;
    return accounts.findSessionUser(digest(token));
  }

  public String login(String username, String password) {
    if (username == null || password == null || username.length() > 100 || password.length() > 1024)
      throw invalid();
    if (!loginSlots.tryAcquire()) throw new BusinessException("LOGIN_BUSY", "请稍后再登录");
    try {
      var credential = accounts.findLoginCredential(username.trim());
      String hash = credential == null ? dummy : credential.passwordHash();
      if (!passwords.matches(password, hash) || credential == null) {
        if (credential != null) accounts.recordFailedLogin(credential.userId());
        throw invalid();
      }
      accounts.resetFailedLogins(credential.userId());
      byte[] bytes = new byte[32];
      random.nextBytes(bytes);
      String token = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
      accounts.deleteExpiredSessions();
      if (accounts.insertSession(digest(token), credential) != 1) throw invalid();
      return token;
    } finally {
      loginSlots.release();
    }
  }

  private static BusinessException invalid() {
    return new BusinessException("UNAUTHENTICATED", "用户名或密码错误");
  }

  public void logout(String token) {
    accounts.deleteSession(digest(token));
  }
}
