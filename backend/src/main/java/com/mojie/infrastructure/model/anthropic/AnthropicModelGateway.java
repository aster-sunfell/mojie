package com.mojie.infrastructure.model.anthropic;

import com.anthropic.client.AnthropicClient;
import com.anthropic.client.AnthropicClientImpl;
import com.anthropic.core.ClientOptions;
import com.anthropic.core.JsonValue;
import com.anthropic.core.RequestOptions;
import com.anthropic.core.Timeout;
import com.anthropic.errors.*;
import com.anthropic.models.messages.*;
import com.anthropic.helpers.MessageAccumulator;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.mojie.agent.service.port.ModelGateway;
import com.mojie.infrastructure.model.StreamTimeouts;
import com.mojie.infrastructure.model.StreamWatchdog;
import com.mojie.infrastructure.model.ModelTextBuffer;
import java.io.InterruptedIOException;
import java.net.SocketTimeoutException;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.CancellationException;
import java.util.function.Consumer;

/** Anthropic Messages adapter: one SDK request, zero SDK retries, no tool execution. */
public final class AnthropicModelGateway implements ModelGateway, AutoCloseable {
    private final AnthropicClient client;
    private final JsonMapper json = JsonMapper.builder().build();
    private final boolean ownsClient;
    private final StreamTimeouts streamTimeouts;

    public static AnthropicModelGateway fromEnvironment() {
        String apiKey = System.getenv("ANTHROPIC_API_KEY");
        if (apiKey == null || apiKey.isBlank()) throw new IllegalStateException("ANTHROPIC_API_KEY is missing");
        return new AnthropicModelGateway(createClient(apiKey, System.getenv("MOJIE_ANTHROPIC_BASE_URL")), true);
    }

    public static AnthropicModelGateway configured(String apiKey, String baseUrl) {
        return new AnthropicModelGateway(createClient(apiKey, baseUrl), true);
    }

    public static AnthropicModelGateway configured(String apiKey, String baseUrl, StreamTimeouts timeouts) {
        return new AnthropicModelGateway(createClient(apiKey, baseUrl), true, timeouts);
    }

    static AnthropicClient createClient(String apiKey, String baseUrl) {
        String origin = baseUrl == null ? "https://api.anthropic.com" : baseUrl;
        return new AnthropicClientImpl(ClientOptions.builder()
                .baseUrl(origin).httpClient(new MessagesTransport(origin, apiKey))
                .timeout(Timeout.builder().connect(Duration.ofSeconds(10)).request(Duration.ofSeconds(60)).build())
                .maxRetries(0).build());
    }

    /** Injection constructor for deterministic adapter tests. */
    public AnthropicModelGateway(AnthropicClient client) { this(client, false); }
    private AnthropicModelGateway(AnthropicClient client, boolean ownsClient) {
        this(client, ownsClient, StreamTimeouts.defaults());
    }
    public AnthropicModelGateway(AnthropicClient client, StreamTimeouts timeouts) {
        this(client, false, timeouts);
    }
    private AnthropicModelGateway(AnthropicClient client, boolean ownsClient, StreamTimeouts timeouts) {
        this.client = Objects.requireNonNull(client); this.ownsClient = ownsClient;
        this.streamTimeouts = Objects.requireNonNull(timeouts);
    }

    @Override public Response call(Request request, Consumer<ModelGateway.TextDelta> onDelta) throws ModelException {
        if (request.timeoutMillis() <= 0) throw new ModelException("REPLY_JOB_TIMEOUT", "No request time remains");
        Objects.requireNonNull(onDelta);
        long started = System.nanoTime();
        MessageCreateParams.Builder params = MessageCreateParams.builder()
                .model(request.modelId()).maxTokens(request.maxOutputTokens())
                .system(request.systemPrompt()).messages(toMessages(request.messages()));
        for (ToolSpec spec : request.tools()) params.addTool(toTool(spec));
        try (var stream = client.messages().createStreaming(params.build(),
                RequestOptions.builder().timeout(Duration.ofMillis(Math.min(request.timeoutMillis(),
                    streamTimeouts.firstEvent().toMillis()))).build());
             var watchdog = new StreamWatchdog(stream, started, request.timeoutMillis(), streamTimeouts);
             var textBuffer = new ModelTextBuffer(onDelta)) {
            MessageAccumulator accumulator = MessageAccumulator.create();
            boolean stopped = false;
            long receivedChars = 0;
            try {
                var iterator = stream.stream().iterator();
                while (iterator.hasNext()) {
                    RawMessageStreamEvent event = iterator.next();
                    watchdog.eventReceived();
                    receivedChars += event.toString().length();
                    if (receivedChars > 4_194_304)
                        throw new ModelException("INVALID_MODEL_RESPONSE", "Model stream output is too large");
                    try { accumulator.accumulate(event); }
                    catch (IllegalArgumentException | IllegalStateException e) {
                        throw new ModelException("INVALID_MODEL_RESPONSE", "Invalid model stream sequence");
                    }
                    event.contentBlockStart().flatMap(e -> e.contentBlock().text())
                        .ifPresent(text -> { if (!text.text().isEmpty()) textBuffer.accept(new ModelGateway.TextDelta(text.text())); });
                    event.contentBlockDelta().flatMap(e -> e.delta().text())
                        .ifPresent(text -> { if (!text.text().isEmpty()) textBuffer.accept(new ModelGateway.TextDelta(text.text())); });
                    if (event.isMessageStop()) { stopped = true; break; }
                }
            } catch (RuntimeException e) {
                watchdog.ensureActive();
                throw e;
            }
            watchdog.ensureActive();
            if (!stopped) throw new ModelException("INVALID_MODEL_RESPONSE", "Model stream ended before message_stop");
            try { return fromSdk(accumulator.message()); }
            catch (IllegalArgumentException | IllegalStateException e) {
                throw new ModelException("INVALID_MODEL_RESPONSE", "Incomplete model stream response");
            }
        } catch (UnauthorizedException | PermissionDeniedException e) {
            throw new ModelException("MODEL_AUTH_ERROR", "Model authentication failed");
        } catch (RateLimitException e) {
            throw new ModelException("MODEL_RATE_LIMITED", "Model rate limit reached", retryAfter(e));
        } catch (AnthropicIoException e) {
            if (Thread.currentThread().isInterrupted()) throw new CancellationException("Model stream cancelled");
            throw new ModelException(hasTimeoutCause(e) ? "MODEL_TIMEOUT" : "MODEL_NETWORK_ERROR", "Model stream connection failed");
        } catch (AnthropicServiceException e) {
            if (e.statusCode() == 408 || e.statusCode() == 504)
                throw new ModelException("MODEL_TIMEOUT", "Model request timed out", retryAfter(e));
            if (e.statusCode() == 402)
                throw new ModelException("MODEL_PAYMENT_REQUIRED", "模型账户余额不足或需要开通付费权限，请检查模型服务账户。");
            throw new ModelException(e.statusCode() >= 500 ? "MODEL_UPSTREAM_ERROR" : "MODEL_ERROR", "Model provider failed with HTTP " + e.statusCode(), retryAfter(e));
        } catch (AnthropicException e) {
            if (Thread.currentThread().isInterrupted()) throw new CancellationException("Model stream cancelled");
            throw new ModelException("MODEL_ERROR", "Model stream SDK failed");
        }
    }

    @Override public Response call(Request request) throws ModelException {
        if (request.timeoutMillis() <= 0) throw new ModelException("REPLY_JOB_TIMEOUT", "No request time remains");
        MessageCreateParams.Builder params = MessageCreateParams.builder()
                .model(request.modelId()).maxTokens(request.maxOutputTokens())
                .system(request.systemPrompt()).messages(toMessages(request.messages()));
        for (ToolSpec spec : request.tools()) params.addTool(toTool(spec));
        try {
            com.anthropic.models.messages.Message reply = client.messages().create(params.build(),
                    RequestOptions.builder().timeout(Duration.ofMillis(request.timeoutMillis())).build());
            return fromSdk(reply);
        } catch (UnauthorizedException | PermissionDeniedException e) {
            throw new ModelException("MODEL_AUTH_ERROR", "Model authentication failed");
        } catch (RateLimitException e) {
            throw new ModelException("MODEL_RATE_LIMITED", "Model rate limit reached", retryAfter(e));
        } catch (AnthropicIoException e) {
            throw new ModelException(hasTimeoutCause(e) ? "MODEL_TIMEOUT" : "MODEL_NETWORK_ERROR", "Model connection failed");
        } catch (BadRequestException e) {
            throw new ModelException("MODEL_ERROR", "Model request was rejected");
        } catch (AnthropicServiceException e) {
            if (e.statusCode() == 408 || e.statusCode() == 504)
                throw new ModelException("MODEL_TIMEOUT", "Model request timed out", retryAfter(e));
            if (e.statusCode() == 402)
                throw new ModelException("MODEL_PAYMENT_REQUIRED", "模型账户余额不足或需要开通付费权限，请检查模型服务账户。");
            throw new ModelException(e.statusCode() >= 500 ? "MODEL_UPSTREAM_ERROR" : "MODEL_ERROR", "Model provider failed with HTTP " + e.statusCode(), retryAfter(e));
        } catch (AnthropicException e) {
            throw new ModelException("MODEL_ERROR", "Model SDK failed");
        }
    }

    private List<MessageParam> toMessages(List<ModelGateway.Message> messages) throws ModelException {
        List<MessageParam> converted = new ArrayList<>();
        for (ModelGateway.Message message : messages) {
            MessageParam.Role role = switch (message.role()) {
                case "user" -> MessageParam.Role.USER;
                case "assistant" -> MessageParam.Role.ASSISTANT;
                default -> throw new ModelException("INVALID_MODEL_RESPONSE", "Unsupported message role");
            };
            List<ContentBlockParam> blocks = new ArrayList<>();
            for (ContentPart part : message.content()) blocks.add(toBlock(part));
            converted.add(MessageParam.builder().role(role).contentOfBlockParams(blocks).build());
        }
        return converted;
    }

    private ContentBlockParam toBlock(ContentPart part) throws ModelException {
        if (part instanceof TextPart text) return ContentBlockParam.ofText(text.text());
        if (part instanceof ToolCall call) {
            if (call.arguments() == null || !call.arguments().isObject())
                throw new ModelException("INVALID_MODEL_RESPONSE", "Provider tool arguments are not an object");
            ToolUseBlockParam.Input.Builder input = ToolUseBlockParam.Input.builder();
            call.arguments().fields().forEachRemaining(entry -> input.putAdditionalProperty(entry.getKey(), JsonValue.fromJsonNode(entry.getValue())));
            return ContentBlockParam.ofToolUse(ToolUseBlockParam.builder()
                    .id(call.id()).name(call.name()).input(input.build()).build());
        }
        if (part instanceof ToolReply reply) {
            boolean error = Boolean.FALSE.equals(reply.result().get("success"));
            return ContentBlockParam.ofToolResult(ToolResultBlockParam.builder()
                    .toolUseId(reply.callId()).content(encode(reply.result())).isError(error).build());
        }
        if (part instanceof OpaquePart opaque) {
            JsonNode block = opaque.providerBlock();
            return switch (block.path("type").asText()) {
                case "thinking" -> ContentBlockParam.ofThinking(ThinkingBlockParam.builder()
                        .thinking(block.path("thinking").asText()).signature(block.path("signature").asText()).build());
                case "redacted_thinking" -> ContentBlockParam.ofRedactedThinking(
                        RedactedThinkingBlockParam.builder().data(block.path("data").asText()).build());
                default -> throw new ModelException("INVALID_MODEL_RESPONSE", "Unsupported provider content block");
            };
        }
        throw new ModelException("INVALID_MODEL_RESPONSE", "Unsupported message content block");
    }

    private static Tool toTool(ToolSpec spec) {
        Map<String, Object> schema = spec.inputSchema();
        Tool.InputSchema.Properties.Builder properties = Tool.InputSchema.Properties.builder();
        Object rawProperties = schema.get("properties");
        if (rawProperties instanceof Map<?, ?> map) {
            for (Map.Entry<?, ?> entry : map.entrySet()) properties.putAdditionalProperty(entry.getKey().toString(), JsonValue.from(entry.getValue()));
        }
        Tool.InputSchema.Builder input = Tool.InputSchema.builder()
                .type(JsonValue.from("object")).properties(properties.build())
                .putAdditionalProperty("additionalProperties", JsonValue.from(false));
        Object rawRequired = schema.get("required");
        if (rawRequired instanceof List<?> required) input.required(required.stream().map(Object::toString).toList());
        return Tool.builder().name(spec.name()).description(spec.description())
                .inputSchema(input.build()).strict(true).build();
    }

    private Response fromSdk(com.anthropic.models.messages.Message reply) throws ModelException {
        List<ContentPart> content = new ArrayList<>();
        for (ContentBlock block : reply.content()) {
            if (block.text().isPresent()) content.add(new TextPart(block.text().orElseThrow().text()));
            else if (block.toolUse().isPresent()) {
                ToolUseBlock call = block.toolUse().orElseThrow();
                content.add(new ToolCall(call.id(), call.name(), call._input().convert(JsonNode.class)));
            } else if (block.thinking().isPresent()) {
                ThinkingBlock thinking = block.thinking().orElseThrow();
                content.add(new OpaquePart(json.createObjectNode().put("type", "thinking")
                        .put("thinking", thinking.thinking()).put("signature", thinking.signature())));
            } else if (block.redactedThinking().isPresent()) {
                RedactedThinkingBlock redacted = block.redactedThinking().orElseThrow();
                content.add(new OpaquePart(json.createObjectNode().put("type", "redacted_thinking")
                        .put("data", redacted.data())));
            } else throw new ModelException("INVALID_MODEL_RESPONSE", "Unsupported provider response block");
        }
        String rawReason = reply.stopReason().map(StopReason::asString).orElse("");
        FinishReason reason = switch (rawReason) {
            case "end_turn", "stop_sequence" -> FinishReason.FINAL;
            case "tool_use" -> FinishReason.TOOL_CALLS;
            case "max_tokens", "model_context_window_exceeded" -> FinishReason.TRUNCATED;
            case "refusal" -> FinishReason.REFUSED;
            default -> FinishReason.OTHER;
        };
        Map<String, Long> usage = Map.of("inputTokens", reply.usage().inputTokens(),
                "outputTokens", reply.usage().outputTokens());
        return new Response(content, reason, reply.id(), rawReason, usage);
    }

    private String encode(Object value) throws ModelException {
        try { return json.writeValueAsString(value); }
        catch (JsonProcessingException e) { throw new ModelException("INVALID_MODEL_RESPONSE", "Cannot serialize tool result"); }
    }
    private static boolean hasTimeoutCause(Throwable error) {
        for (Throwable cause = error; cause != null; cause = cause.getCause()) {
            if (cause instanceof SocketTimeoutException || cause instanceof java.net.http.HttpTimeoutException) return true;
            if (cause instanceof InterruptedIOException && cause.getMessage() != null) {
                String message = cause.getMessage().toLowerCase(Locale.ROOT);
                if (message.contains("timeout") || message.contains("timed out")) return true;
            }
        }
        return false;
    }
    private static long retryAfter(AnthropicServiceException e) {
        return com.mojie.infrastructure.model.RetryAfter.seconds(
            e.headers().values("retry-after").stream().findFirst().orElse(null));
    }

    @Override public void close() { if (ownsClient) client.close(); }
}
