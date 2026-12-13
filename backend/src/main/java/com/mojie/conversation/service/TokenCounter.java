package com.mojie.conversation.service;

/** Counts text only. Provider-specific message framing and unsent drafts remain estimates. */
@FunctionalInterface
public interface TokenCounter {
  int count(String text);

  @FunctionalInterface
  interface Resolver {
    TokenCounter forModel(String modelId);
  }

  TokenCounter ESTIMATE = text -> {
    int units = text.codePoints().map(c -> c < 128 ? 1 : 4).sum();
    return (units + 3) / 4;
  };
}
