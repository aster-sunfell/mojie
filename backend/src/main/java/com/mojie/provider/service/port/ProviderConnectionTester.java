package com.mojie.provider.service.port;

import java.util.UUID;

public interface ProviderConnectionTester {
  void test(UUID providerId);
}
