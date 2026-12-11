package com.mojie.agent.model;

import java.net.URI;

/** One provider endpoint, credential and model selection. */
public record ModelApiConfig(String apiPath, String baseUrl, String apiKey, String modelId) {
  public static final String MESSAGES = "/v1/messages";
  public static final String CHAT_COMPLETIONS = "/v1/chat/completions";

  public boolean configured() {
    return apiKey != null;
  }

  /** Only recognized origins map to a catalog provider; custom origins are never guessed. */
  public String provider() {
    if (baseUrl == null) return "unconfigured";
    URI origin = URI.create(baseUrl);
    if (!"https".equals(origin.getScheme()) || (origin.getPort() != -1 && origin.getPort() != 443))
      return "custom";
    return switch (origin.getHost().toLowerCase(java.util.Locale.ROOT)) {
      case "api.siliconflow.cn" -> "siliconflow-cn";
      case "api.siliconflow.com" -> "siliconflow";
      case "api.anthropic.com" -> "anthropic";
      case "api.openai.com" -> "openai";
      default -> "custom";
    };
  }

  @Override
  public String toString() {
    return "ModelApiConfig[apiPath="
        + apiPath
        + ", baseUrl="
        + baseUrl
        + ", apiKey=<redacted>, modelId="
        + modelId
        + "]";
  }

  public static String normalizeBaseUrl(String raw) {
    try {
      URI uri = URI.create(raw);
      if (!(uri.getScheme().equals("http") || uri.getScheme().equals("https"))
          || uri.getHost() == null
          || uri.getUserInfo() != null
          || (uri.getPath() != null && !uri.getPath().isEmpty() && !uri.getPath().equals("/"))
          || uri.getQuery() != null
          || uri.getFragment() != null) throw new IllegalArgumentException();
      return uri.toString().replaceAll("/+$", "");
    } catch (RuntimeException e) {
      throw new IllegalArgumentException(
          "Provider base URL must be an HTTP(S) origin without /v1 or an API path");
    }
  }
}
