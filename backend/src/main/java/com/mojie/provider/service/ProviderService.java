package com.mojie.provider.service;

import com.mojie.agent.model.ModelApiConfig;
import com.mojie.common.error.BusinessException;
import com.mojie.common.security.UserScope;
import com.mojie.provider.model.ProviderSettings;
import com.mojie.provider.repository.ProviderRepository.SettingsWrite;
import com.mojie.provider.repository.ProviderRepository.Stored;
import com.mojie.provider.repository.ProviderRepository;
import com.mojie.provider.service.port.ProviderSecrets;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class ProviderService {
  public record Selection(UUID id, long revision, ModelApiConfig config, Integer contextTokens) {}

  private final ProviderRepository providers;
  private final ProviderSecrets vault;
  private final Set<String> origins = new TreeSet<>();

  public ProviderService(
      ProviderRepository providers,
      ProviderSecrets vault,
      @Value("${mojie.provider.allowed-origins:}") String custom) {
    this.providers = providers;
    this.vault = vault;
    origins.addAll(
        List.of(
            "https://api.openai.com",
            "https://api.anthropic.com",
            "https://api.siliconflow.cn",
            "https://api.siliconflow.com"));
    for (String url : custom.split(","))
      if (!url.isBlank()) origins.add(ModelApiConfig.normalizeBaseUrl(url.trim()));
  }

  public Map<String, Object> list() {
    return Map.of("items", providers.list(), "origins", origins);
  }

  @Transactional
  public UUID save(UUID id, ProviderSettings input) {
    providers.lockOwner();
    String origin = ModelApiConfig.normalizeBaseUrl(input.baseUrl());
    if (!origins.contains(origin)) throw new IllegalArgumentException("供应商地址尚未由管理员启用");
    if (!Set.of(ModelApiConfig.MESSAGES, ModelApiConfig.CHAT_COMPLETIONS)
            .contains(Objects.toString(input.apiPath(), ""))
        || input.name() == null
        || input.name().isBlank()
        || input.name().length() > 100
        || input.modelId() == null
        || input.modelId().isBlank()
        || input.modelId().length() > 256
        || input.contextTokens() != null && input.contextTokens() < 1)
      throw new IllegalArgumentException("请检查名称、协议、模型和上下文窗口");
    String secret = input.apiKey();
    Stored old = id == null ? null : stored(id);
    if (old != null && !Objects.equals(input.revision(), old.revision()))
      throw new BusinessException("VERSION_CONFLICT", "配置已更新，请刷新");
    if (secret == null || secret.isBlank()) {
      if (old == null || !old.origin().equals(origin))
        throw new IllegalArgumentException("请为此地址输入 API Key");
      secret = decrypt(old);
    }
    secret = secret.strip();
    if (secret.length() > 8192 || secret.chars().anyMatch(c -> c < 33 || c > 126))
      throw new IllegalArgumentException("API Key 格式有误");
    if (id == null) id = UUID.randomUUID();
    byte[] sealed = vault.encrypt(UserScope.id(), id, origin, secret);
    var settings = new SettingsWrite(id, input.name().trim(), origin, input.apiPath(),
        input.modelId().trim(), input.contextTokens(), vault.version(), sealed);
    if (old == null) providers.insert(settings);
    else providers.update(settings);
    return id;
  }

  @Transactional
  public void activate(UUID id) {
    providers.lockOwner();
    providers.clearDefault();
    if (providers.setDefault(id) != 1) throw missing();
  }

  @Transactional
  public void remove(UUID id) {
    providers.lockOwner();
    if (providers.delete(id) != 1) throw missing();
  }

  private Stored stored(UUID id) {
    var row = providers.find(id);
    if (id != null && row == null) throw missing();
    return row;
  }

  private String decrypt(Stored row) {
    return vault.decrypt(
        row.keyVersion(), UserScope.id(), row.id(), row.origin(), row.ciphertext());
  }

  public Selection selection(UUID id) {
    var row = stored(id);
    if (row == null)
      return new Selection(
          null, 0, new ModelApiConfig(ModelApiConfig.MESSAGES, null, null, "unconfigured"), null);
    if (!origins.contains(row.origin())) throw new BusinessException("MODEL_ERROR", "供应商地址已停用");
    var config = new ModelApiConfig(row.path(), row.origin(), decrypt(row), row.model());
    return new Selection(row.id(), row.revision(), config, row.contextTokens());
  }

  private static BusinessException missing() {
    return new BusinessException("RESOURCE_NOT_FOUND", "供应商配置不存在");
  }
}
