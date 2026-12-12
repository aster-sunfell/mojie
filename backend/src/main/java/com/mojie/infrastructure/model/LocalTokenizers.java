package com.mojie.infrastructure.model;

import static com.mojie.common.model.JsonSupport.JSON;

import ai.djl.huggingface.tokenizers.HuggingFaceTokenizer;
import com.knuddels.jtokkit.Encodings;
import com.knuddels.jtokkit.api.EncodingRegistry;
import com.knuddels.jtokkit.api.EncodingType;
import com.mojie.conversation.service.TokenCounter;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Only administrator-listed files and bundled vocabularies are loaded, never model URLs. */
public final class LocalTokenizers implements TokenCounter.Resolver, AutoCloseable {
  private static final Logger LOG = LoggerFactory.getLogger(LocalTokenizers.class);
  private static final EncodingRegistry ENCODINGS = Encodings.newLazyEncodingRegistry();
  private final Map<String, Path> files = new HashMap<>();
  private final Map<Path, TokenCounter> loaded = new HashMap<>();
  private final List<HuggingFaceTokenizer> nativeTokenizers = new ArrayList<>();

  public LocalTokenizers(Path directory) {
    if (directory == null) return;
    try {
      Path root = directory.toRealPath();
      var registry = JSON.readTree(root.resolve("registry.json").toFile());
      if (!registry.isObject()) throw new IOException("Invalid registry");
      registry.fields().forEachRemaining(entry -> {
        var spec = entry.getValue();
        if (!"huggingface".equals(spec.path("type").asText())) return;
        try {
          Path file = root.resolve(spec.path("path").asText()).toRealPath();
          if (file.startsWith(root) && Files.isRegularFile(file)) files.put(entry.getKey(), file);
          else LOG.warn("Ignoring invalid tokenizer path for {}", entry.getKey());
        } catch (IOException | RuntimeException e) {
          LOG.warn("Missing local tokenizer for {}", entry.getKey());
        }
      });
    } catch (IOException | RuntimeException e) {
      LOG.warn("Could not read local tokenizer registry in {}", directory);
    }
  }

  @Override
  public TokenCounter forModel(String modelId) {
    if (modelId == null) return TokenCounter.ESTIMATE;
    Path file = files.get(modelId);
    if (file != null) return fromFile(file);
    String name = modelId.toLowerCase(Locale.ROOT);
    if (name.startsWith("openai/")) name = name.substring("openai/".length());
    // Match actual model families, independently of the provider's API protocol.
    if (name.matches("(gpt-4o(-mini)?|gpt-4\\.1(-mini|-nano)?|o1(-mini|-preview)?|o3(-mini)?|o4-mini)(-\\d{4}-\\d{2}-\\d{2})?"))
      return ENCODINGS.getEncoding(EncodingType.O200K_BASE)::countTokensOrdinary;
    if (name.matches("(gpt-4(-turbo|-32k)?|gpt-3\\.5-turbo(-16k)?)(-([0-9]{4}(-[0-9]{2}-[0-9]{2})?(-preview)?|preview))?"))
      return ENCODINGS.getEncoding(EncodingType.CL100K_BASE)::countTokensOrdinary;
    return TokenCounter.ESTIMATE;
  }

  private synchronized TokenCounter fromFile(Path file) {
    return loaded.computeIfAbsent(file, path -> {
      try {
        System.setProperty("ai.djl.offline", "true");
        var tokenizer = HuggingFaceTokenizer.newInstance(path,
            Map.of("truncation", "false", "padding", "false", "addSpecialTokens", "false"));
        nativeTokenizers.add(tokenizer);
        return text -> tokenizer.encode(text, false, false).getIds().length;
      } catch (IOException | RuntimeException | LinkageError e) {
        LOG.warn("Cannot load {}. Using the character estimate", path);
        return TokenCounter.ESTIMATE;
      }
    });
  }

  @Override
  public synchronized void close() {
    nativeTokenizers.forEach(HuggingFaceTokenizer::close);
    nativeTokenizers.clear();
    loaded.clear();
  }
}
