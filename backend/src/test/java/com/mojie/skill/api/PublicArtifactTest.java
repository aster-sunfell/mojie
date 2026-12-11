package com.mojie.skill.api;

import static com.mojie.common.model.JsonSupport.*;
import static org.junit.jupiter.api.Assertions.*;

import com.mojie.skill.model.SkillModels.Artifact;
import java.util.Map;
import org.junit.jupiter.api.Test;

class PublicArtifactTest {
  @Test
  void exposesOnlyDownloadMetadataAndHidesStorageLifecycleStates() {
    for (String state : new String[] {"READY", "DELETING", "EXPIRED"}) {
      for (String expiresAt : new String[] {"2000-01-01T00:00:00Z", "2099-01-01T00:00:00Z"}) {
        var artifact =
            new Artifact(
                "id",
                "project",
                "job",
                "execution",
                "报告.txt",
                "private/path",
                "hash",
                18,
                "text/plain",
                expiresAt,
                state,
                null);
        String expected =
            state.equals("READY") && expiresAt.startsWith("2099") ? "READY" : "EXPIRED";
        assertEquals(
            tree(
                encode(
                    Map.of(
                        "id", "id", "name", "报告.txt", "expiresAt", expiresAt, "status", expected))),
            tree(encode(SkillController.PublicArtifact.of(artifact))));
      }
    }
  }
}
