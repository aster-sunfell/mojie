package com.mojie.infrastructure.model.anthropic;

import com.anthropic.core.RequestOptions;
import com.anthropic.core.http.*;
import com.anthropic.errors.AnthropicIoException;
import com.mojie.common.cancellation.QueryCancellation;
import com.mojie.common.security.UserScope;
import java.io.*;
import java.time.Duration;
import java.util.concurrent.*;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;

/** Carries the SDK's Messages requests to one configured origin, including streaming bodies. */
final class MessagesTransport implements HttpClient {
  private final OkHttpClient http =
      new OkHttpClient.Builder()
          .followRedirects(false)
          .followSslRedirects(false)
          .retryOnConnectionFailure(false)
          .connectTimeout(Duration.ofSeconds(10))
          .readTimeout(Duration.ZERO)
          .build();
  private final String endpoint;
  private final String apiKey;

  MessagesTransport(String origin, String apiKey) {
    this.endpoint = origin + "/v1/messages";
    this.apiKey = apiKey;
  }

  @Override
  public HttpResponse execute(HttpRequest request, RequestOptions options) {
    var bytes = new ByteArrayOutputStream();
    request.body().writeTo(bytes);
    var builder =
        new Request.Builder()
            .url(endpoint)
            .post(RequestBody.create(bytes.toByteArray(), MediaType.get("application/json")));
    for (String name : request.headers().names())
      for (String value : request.headers().values(name)) builder.addHeader(name, value);
    builder.header("x-api-key", apiKey).header("anthropic-version", "2023-06-01");
    var call = http.newCall(builder.build());
    call.timeout().timeout(options.getTimeout().request().toMillis(), TimeUnit.MILLISECONDS);
    var worker = UserScope.execution();
    QueryCancellation.Registration cancellation =
        worker == null ? () -> {} : worker.cancellation().register(call::cancel);
    try {
      var reply = call.execute();
      var responseHeaders = Headers.builder();
      reply.headers().toMultimap().forEach(responseHeaders::put);
      Headers headers = responseHeaders.build();
      return new HttpResponse() {
        public int statusCode() {
          return reply.code();
        }

        public Headers headers() {
          return headers;
        }

        public InputStream body() {
          return reply.body().byteStream();
        }

        public void close() {
          try {
            reply.close();
          } finally {
            cancellation.close();
          }
        }
      };
    } catch (RuntimeException e) {
      cancellation.close();
      throw e;
    } catch (IOException e) {
      cancellation.close();
      throw new AnthropicIoException("Provider connection failed", e);
    }
  }

  @Override
  public CompletableFuture<HttpResponse> executeAsync(HttpRequest request, RequestOptions options) {
    return CompletableFuture.supplyAsync(
        () -> execute(request, options), http.dispatcher().executorService());
  }

  @Override
  public void close() {
    http.dispatcher().cancelAll();
    http.dispatcher().executorService().shutdown();
    http.connectionPool().evictAll();
  }
}
