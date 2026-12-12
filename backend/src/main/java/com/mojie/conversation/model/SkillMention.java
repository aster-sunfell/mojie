package com.mojie.conversation.model;

@com.fasterxml.jackson.annotation.JsonIgnoreProperties(ignoreUnknown = true)
public record SkillMention(String skillId, String name) {
  public SkillMention(String skillId) {
    this(skillId, null);
  }
}
