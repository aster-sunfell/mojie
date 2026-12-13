package com.mojie.provider.model;

public record ProviderSettings(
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
