package com.mojie.provider.repository;

import com.mojie.provider.model.ProviderSummary;
import java.util.List;
import java.util.UUID;

public interface ProviderRepository {
  record Stored(UUID id, long revision, String origin, String path, String model,
                Integer contextTokens, int keyVersion, byte[] ciphertext) {}

  record SettingsWrite(UUID id, String name, String origin, String path, String model,
                       Integer contextTokens, int keyVersion, byte[] ciphertext) {}

  List<ProviderSummary> list();
  void lockOwner();
  Stored find(UUID id);
  void insert(SettingsWrite settings);
  void update(SettingsWrite settings);
  void clearDefault();
  int setDefault(UUID id);
  int delete(UUID id);
}
