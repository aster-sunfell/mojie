package com.mojie.account.repository;

import com.mojie.account.model.AccountUser;
import java.util.UUID;

public interface AccountRepository {
  record LoginCredential(UUID userId, String passwordHash) {
    @Override
    public String toString() {
      return "LoginCredential[redacted]";
    }
  }

  AccountUser findSessionUser(byte[] tokenHash);
  LoginCredential findLoginCredential(String username);
  void recordFailedLogin(UUID userId);
  void resetFailedLogins(UUID userId);
  void deleteExpiredSessions();
  int insertSession(byte[] tokenHash, LoginCredential credential);
  void deleteSession(byte[] tokenHash);
}
