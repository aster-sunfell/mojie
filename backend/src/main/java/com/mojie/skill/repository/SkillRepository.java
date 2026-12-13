package com.mojie.skill.repository;

import com.mojie.skill.model.*;
import java.util.List;

public interface SkillRepository {
  List<SkillVersion> allReadyVersions();

  List<com.mojie.skill.model.RecoveryModels.FailedUpload> unfinishedUploads();

  void unavailable(String version);

  boolean hasVersion(String id);

  void lockQuota();

  Skill skill(String id, boolean lock);

  List<Skill> page(String afterTime, String afterId, int size);

  List<Skill> enabled();

  List<SkillReference> references();

  record CatalogRow(String skillId, String versionId, com.fasterxml.jackson.databind.JsonNode metadata,
                    List<String> paths) {}

  List<CatalogRow> enabledCatalog();

  SkillVersion version(String skill, String version);

  List<SkillVersion> versions(String skill, String afterTime, String afterId, int size);

  List<SkillFileEntry> files(String version);

  SkillUpload upload(String id);

  void reserve(String upload, String skill, long bytes, String version);

  List<com.mojie.skill.model.RecoveryModels.Retained> retainedVersions();

  void validating(String upload);

  Skill publish(String skill, String upload, PublishedSkillPackage pack, String compatibility);

  void fail(String upload, String code, String detail);

  int patch(
      String id, long expected, boolean enabled, String version, boolean deleted, String name);

  List<ReplyJobSkill> replyJobSkills(String replyJobId);

  void bind(String replyJobId, String skill, String version, String source);
}
