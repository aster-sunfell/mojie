package com.mojie.infrastructure.skill;

import com.mojie.common.error.BusinessException;
import java.io.IOException;
import java.net.URI;
import java.time.Instant;
import java.util.function.BiConsumer;
import java.util.function.Supplier;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.core.exception.SdkException;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.NoSuchKeyException;

public final class S3Objects implements SkillObjects, AutoCloseable {
  private final S3Client client;
  private final String bucket;

  public S3Objects(URI endpoint, String bucket, String accessKey, String secretKey) {
    this.bucket = bucket;
    client = S3Client.builder()
        .endpointOverride(endpoint)
        .region(Region.US_EAST_1)
        .forcePathStyle(true)
        .credentialsProvider(StaticCredentialsProvider.create(AwsBasicCredentials.create(accessKey, secretKey)))
        .build();
  }

  public void put(String key, byte[] bytes) {
    call(() -> client.putObject(r -> r.bucket(bucket).key(key), RequestBody.fromBytes(bytes)));
  }

  public byte[] get(String key, int limit) {
    try (var response = client.getObject(r -> r.bucket(bucket).key(key))) {
      return response.readNBytes(limit + 1);
    } catch (NoSuchKeyException missing) {
      return null;
    } catch (SdkException | IOException e) {
      throw unavailable(e);
    }
  }

  public void list(String prefix, BiConsumer<String, Instant> visitor) {
    try {
      for (var page : client.listObjectsV2Paginator(r -> r.bucket(bucket).prefix(prefix))) {
        for (var object : page.contents()) visitor.accept(object.key(), object.lastModified());
      }
    } catch (SdkException e) {
      throw unavailable(e);
    }
  }

  public void delete(String key) {
    call(() -> client.deleteObject(r -> r.bucket(bucket).key(key)));
  }

  private static <T> T call(Supplier<T> request) {
    try {
      return request.get();
    } catch (SdkException e) {
      throw unavailable(e);
    }
  }

  private static BusinessException unavailable(Exception cause) {
    var error = new BusinessException("SERVICE_UNAVAILABLE", "Object storage request failed");
    error.initCause(cause);
    return error;
  }

  public void close() {
    client.close();
  }
}
