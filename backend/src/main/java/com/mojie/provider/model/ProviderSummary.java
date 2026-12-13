package com.mojie.provider.model;

import java.util.Date;
import java.util.UUID;

public record ProviderSummary(
    UUID id, String name, String baseUrl, String apiPath, String modelId,
    Integer contextTokens, boolean isDefault, long revision, Date updatedAt) {}
