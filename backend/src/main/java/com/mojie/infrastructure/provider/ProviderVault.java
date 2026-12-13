package com.mojie.infrastructure.provider;

import com.mojie.common.error.BusinessException;
import com.mojie.provider.service.port.ProviderSecrets;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.*;
import java.util.*;
import javax.crypto.Cipher;
import javax.crypto.spec.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
public final class ProviderVault implements ProviderSecrets {
  private final TreeMap<Integer, SecretKeySpec> keys = new TreeMap<>();
  private final SecureRandom random = new SecureRandom();

  public ProviderVault(@Value("${mojie.provider.key-file:}") String path) throws IOException {
    if (path.isBlank()) return;
    var properties = new Properties();
    try (var reader = Files.newBufferedReader(Path.of(path))) {
      properties.load(reader);
    }
    for (String name : properties.stringPropertyNames()) {
      byte[] key = Base64.getDecoder().decode(properties.getProperty(name));
      int version = Integer.parseInt(name);
      if (version < 1 || key.length != 32)
        throw new IllegalStateException("Invalid provider master key");
      keys.put(version, new SecretKeySpec(key, "AES"));
    }
    if (keys.isEmpty()) throw new IllegalStateException("Empty provider key file");
  }

  @Override
  public int version() {
    if (keys.isEmpty()) throw new BusinessException("SERVICE_UNAVAILABLE", "请先配置服务器密钥文件");
    return keys.lastKey();
  }

  @Override
  public byte[] encrypt(UUID user, UUID id, String origin, String secret) {
    byte[] nonce = new byte[12];
    random.nextBytes(nonce);
    byte[] ciphertext =
        crypt(
            Cipher.ENCRYPT_MODE,
            version(),
            user,
            id,
            origin,
            nonce,
            secret.getBytes(StandardCharsets.UTF_8));
    return ByteBuffer.allocate(12 + ciphertext.length).put(nonce).put(ciphertext).array();
  }

  @Override
  public String decrypt(int version, UUID user, UUID id, String origin, byte[] sealed) {
    if (sealed == null || sealed.length < 28)
      throw new BusinessException("SERVICE_UNAVAILABLE", "供应商密文无效");
    byte[] clear =
        crypt(
            Cipher.DECRYPT_MODE,
            version,
            user,
            id,
            origin,
            Arrays.copyOf(sealed, 12),
            Arrays.copyOfRange(sealed, 12, sealed.length));
    return new String(clear, StandardCharsets.UTF_8);
  }

  private byte[] crypt(
      int mode, int version, UUID user, UUID id, String origin, byte[] nonce, byte[] value) {
    try {
      var cipher = Cipher.getInstance("AES/GCM/NoPadding");
      cipher.init(mode, keys.get(version), new GCMParameterSpec(128, nonce));
      cipher.updateAAD(
          (version + "|" + user + "|" + id + "|" + origin).getBytes(StandardCharsets.UTF_8));
      return cipher.doFinal(value);
    } catch (GeneralSecurityException e) {
      throw new BusinessException("SERVICE_UNAVAILABLE", "供应商密钥无法读取，请检查服务器密钥版本");
    }
  }
}
