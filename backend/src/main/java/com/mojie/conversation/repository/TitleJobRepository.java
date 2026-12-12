package com.mojie.conversation.repository;

public interface TitleJobRepository {
  record Claim(String id, String userId, int attemptCount) {}

  record Input(String titleSource, String content, String modelId, String providerId, long providerRevision) {}

  Claim claim();

  Input input(String id);

  void finish(Claim job, String title, String errorCode, String detail);
}
