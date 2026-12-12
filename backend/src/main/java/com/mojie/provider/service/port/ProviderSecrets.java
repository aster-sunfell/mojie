package com.mojie.provider.service.port;

import java.util.UUID;

public interface ProviderSecrets {
  int version();
  byte[] encrypt(UUID user, UUID id, String origin, String secret);
  String decrypt(int version, UUID user, UUID id, String origin, byte[] sealed);
}
