package com.mojie.skill.service.port;

import com.mojie.skill.model.*;
import java.util.*;

public interface SkillStorage {
  PublishedSkillPackage publish(String uploadId, String versionId, Map<String, byte[]> input);

  byte[] read(SkillVersion version, SkillFileEntry file);

  byte[] export(SkillVersion version, List<SkillFileEntry> files);

  Map<String, byte[]> unpack(byte[] bytes);

  void discardVersion(String id);

  void cleanup(Set<String> versions);

  void verify(SkillVersion version, List<SkillFileEntry> files);
}
