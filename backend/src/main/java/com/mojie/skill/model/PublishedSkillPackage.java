package com.mojie.skill.model;

import java.util.List;
import java.util.Map;

public record PublishedSkillPackage(
    String versionId,
    String hash,
    long bytes,
    Map<String, Object> metadata,
    List<PackageFile> files) {}
