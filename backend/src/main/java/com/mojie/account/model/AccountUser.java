package com.mojie.account.model;

import java.time.Instant;
import java.util.UUID;

public record AccountUser(UUID id, String username, Instant createdAt) {}
