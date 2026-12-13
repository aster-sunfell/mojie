package com.mojie.infrastructure.model;

import static org.junit.jupiter.api.Assertions.*;

import com.mojie.conversation.service.TokenCounter;
import java.nio.file.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class LocalTokenizersTest {
  @Test
  void matchesModelsIndependentlyOfApiAndTreatsSpecialTokenTextAsUserContent() {
    try (var tokenizers = new LocalTokenizers(null)) {
      var modern = tokenizers.forModel("openai/gpt-4o-mini-2024-07-18");
      var legacy = tokenizers.forModel("gpt-4");
      assertEquals(7, modern.count("antidisestablishmentarianism!"));
      assertEquals(8, modern.count("お誕生日おめでとう"));
      assertEquals(9, legacy.count("お誕生日おめでとう"));
      assertTrue(legacy.count("<|endoftext|>") > 1);
      assertSame(TokenCounter.ESTIMATE, tokenizers.forModel("custom-gpt-4"));
      assertSame(TokenCounter.ESTIMATE, tokenizers.forModel(null));
      assertEquals(4, TokenCounter.ESTIMATE.count("abcd中文🌙"));
    }
  }

  @Test
  void loadsAndCachesOnlyListedLocalFilesWithoutTruncating(@TempDir Path dir) throws Exception {
    Files.writeString(dir.resolve("registry.json"), """
        {"my/model":{"type":"huggingface","path":"tokenizer.json"},
         "broken":{"type":"huggingface","path":"invalid.json"},
         "missing":{"type":"huggingface","path":"missing.json"}}""");
    Files.writeString(dir.resolve("invalid.json"), "{}");
    Files.writeString(dir.resolve("tokenizer.json"), """
        {"version":"1.0","truncation":null,"padding":null,"added_tokens":[],
         "normalizer":null,"pre_tokenizer":{"type":"Whitespace"},"post_processor":null,"decoder":null,
         "model":{"type":"WordLevel","vocab":{"[UNK]":0,"hello":1},"unk_token":"[UNK]"}}""");
    try (var tokenizers = new LocalTokenizers(dir)) {
      var counter = tokenizers.forModel("my/model");
      assertNotSame(TokenCounter.ESTIMATE, counter);
      assertSame(counter, tokenizers.forModel("my/model"));
      assertEquals(1200, counter.count("hello ".repeat(1200)));
      assertSame(TokenCounter.ESTIMATE, tokenizers.forModel("missing"));
      assertSame(TokenCounter.ESTIMATE, tokenizers.forModel("broken"));
      assertSame(TokenCounter.ESTIMATE, tokenizers.forModel("tokenizer.json"));
    }
  }
}
