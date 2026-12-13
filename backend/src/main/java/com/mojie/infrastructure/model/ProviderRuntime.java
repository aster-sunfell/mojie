package com.mojie.infrastructure.model;

import com.mojie.agent.model.*;
import com.mojie.agent.repository.ModelMetadataRepository;
import com.mojie.agent.service.ModelMetadataResolver;
import com.mojie.agent.service.port.ModelGateway;
import com.mojie.common.error.BusinessException;
import com.mojie.common.security.UserScope;
import com.mojie.config.*;
import com.mojie.infrastructure.model.anthropic.AnthropicModelGateway;
import com.mojie.infrastructure.model.openai.ChatCompletionsModelGateway;
import com.mojie.provider.service.ProviderService;
import com.mojie.provider.service.port.ProviderConnectionTester;
import java.time.Clock;
import java.util.*;
import java.util.function.Consumer;
import org.springframework.stereotype.Component;

@Component
public final class ProviderRuntime implements ModelGateway, ProviderConnectionTester {
  private final ProviderService providers;
  private final ModelMetadataProperties metadataProperties;
  private final ModelStreamingProperties streaming;
  private final ModelMetadataRepository cache;
  private final HttpModelMetadataClient client;
  private final Clock clock;

  public ProviderRuntime(
      ProviderService providers,
      ModelMetadataProperties metadataProperties,
      ModelStreamingProperties streaming,
      ModelMetadataRepository cache,
      HttpModelMetadataClient client,
      Clock clock) {
    this.providers = providers;
    this.metadataProperties = metadataProperties;
    this.streaming = streaming;
    this.cache = cache;
    this.client = client;
    this.clock = clock;
  }

  public ProviderService.Selection selected() {
    return UserScope.once(
        this,
        () -> {
          var execution = UserScope.execution();
          if (execution == null) return providers.selection(null);
          if (execution.providerId() == null)
            throw new BusinessException("PROVIDER_CHANGED", "任务缺少供应商配置");
          var selection = providers.selection(execution.providerId());
          if (selection.revision() != execution.providerRevision())
            throw new BusinessException("PROVIDER_CHANGED", "任务使用的供应商配置已更改");
          return selection;
        });
  }

  public ModelApiConfig config() {
    return selected().config();
  }

  public Map<String, Object> metadata() {
    var selected = selected();
    if (!selected.config().configured())
      throw new BusinessException("MODEL_ERROR", "请先在设置中添加默认供应商");
    var resolver =
        new ModelMetadataResolver(
            selected.config(),
            selected.contextTokens(),
            cache,
            client,
            clock,
            metadataProperties.refreshInterval(),
            metadataProperties.maxCacheAge());
    resolver.loadCache();
    try {
      resolver.refreshIfNeeded();
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    } catch (Exception ignored) {
      /* requireMetadata checks the age of the last successful result. */
    }
    var snapshot = new HashMap<>(resolver.requireMetadata().snapshot());
    snapshot.put("providerId", selected.id().toString());
    snapshot.put("providerRevision", selected.revision());
    return snapshot;
  }

  public boolean available() {
    if (!config().configured()) return false;
    try {
      metadata();
      return true;
    } catch (BusinessException e) {
      return false;
    }
  }

  public Response call(Request request) throws ModelException {
    return invoke(config(), request, null);
  }

  public Response call(Request request, Consumer<TextDelta> onDelta) throws ModelException {
    return invoke(config(), request, onDelta);
  }

  public Response callSnapshot(UUID id, long revision, Request request) throws ModelException {
    var selection = providers.selection(id);
    if (selection.revision() != revision || !selection.config().modelId().equals(request.modelId()))
      throw new ModelException("PROVIDER_CHANGED", "命名供应商配置已更改");
    return invoke(selection.config(), request, null);
  }

  @Override
  public void test(UUID id) {
    var c = providers.selection(id).config();
    try {
      invoke(
          c,
          new Request(
              "Reply briefly.", List.of(Message.user("OK?")), List.of(), c.modelId(), 16, 15000),
          null);
    } catch (ModelException e) {
      throw new BusinessException("MODEL_ERROR", "供应商测试失败，请检查地址、协议、模型和密钥");
    }
  }

  private Response invoke(ModelApiConfig c, Request request, Consumer<TextDelta> sink)
      throws ModelException {
    if (ModelApiConfig.MESSAGES.equals(c.apiPath())) {
      try (var gateway =
          AnthropicModelGateway.configured(c.apiKey(), c.baseUrl(), streaming.timeouts())) {
        return sink == null ? gateway.call(request) : gateway.call(request, sink);
      }
    }
    try (var gateway =
        new ChatCompletionsModelGateway(c.apiKey(), c.baseUrl(), streaming.timeouts())) {
      return sink == null ? gateway.call(request) : gateway.call(request, sink);
    }
  }
}
