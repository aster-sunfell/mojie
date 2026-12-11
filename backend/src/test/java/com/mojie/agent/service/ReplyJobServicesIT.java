package com.mojie.agent.service;

import com.mojie.support.*;
import com.mojie.agent.service.*;
import com.mojie.agent.model.*;
import com.mojie.support.ReplyJobFixture.*;
import com.mojie.support.ReplyJobFixture.Request;
import com.mojie.agent.service.tool.ToolContentService;
import com.mojie.common.error.*;
import com.mojie.proposal.service.ProposalService;
import com.mojie.proposal.model.*;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.mojie.agent.service.port.ModelGateway;
import com.mojie.agent.service.port.ModelGateway.*;
import com.mojie.infrastructure.model.openai.ChatCompletionsModelGateway;
import com.mojie.agent.service.loop.LoopOutcome;
import com.mojie.agent.service.tool.AgentTool;
import com.mojie.agent.service.tool.ContentTools;
import com.mojie.agent.service.tool.ToolContext;
import com.mojie.support.ContentFixture;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.postgresql.ds.PGSimpleDataSource;
import com.sun.net.httpserver.HttpServer;
import java.sql.*;
import java.time.Clock;
import java.io.PrintWriter;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.logging.Logger;
import javax.sql.DataSource;
import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class ReplyJobServicesIT {
    private static final JsonMapper JSON = JsonMapper.builder().build();

    @Test void fullConsistencyReviewPagesEvidenceAndPublishesOnlyAProposal() throws Exception {
        withDatabase(dataSource -> {
            Flyway.configure().dataSource(dataSource).load().migrate();
            ContentFixture content = new ContentFixture(dataSource);
            String project = (String) content.createProject("林舟演示").get("id");
            String prior = (String) content.createChapter(project, "河边").get("id");
            content.saveChapter(prior, "林舟不会游泳。\n林舟再次说他不会游泳。", 1);
            String target = (String) content.createChapter(project, "深水").get("id");
            String original = "林舟潜入深水，独自游到对岸。";
            content.saveChapter(target, original, 1);
            String firstSetting = (String) content.createSetting(project, "CHARACTER", "林舟", "林舟不会游泳。").get("id");
            String secondSetting = (String) content.createSetting(project, "CHARACTER", "向导", "向导提醒林舟别游泳。").get("id");
            content.createSetting(project, "WORLD", "河流", "雨后水位上涨。");
            int[] turn = {0};
            ModelGateway scripted = request -> {
                int index = ++turn[0];
                if (index == 1) return calls("review-1",
                        tool("read-target", "read_chapter", Map.of("chapterId", target)),
                        tool("list-chapters", "list_chapters", Map.of()),
                        tool("list-settings-first", "list_settings", Map.of("type", "CHARACTER", "limit", 1)));
                if (index == 2) {
                    assertEquals(original, data(request, "read-target").get("content"));
                    assertFalse(data(request, "list-chapters").toString().contains(original));
                    assertFalse(data(request, "list-settings-first").toString().contains("不会游泳"));
                    return calls("review-2",
                            tool("list-settings-next", "list_settings", Map.of("type", "CHARACTER", "limit", 1,
                                    "cursor", data(request, "list-settings-first").get("nextCursor"))),
                            tool("search-settings-first", "search_settings", Map.of("keyword", "游泳", "limit", 1)));
                }
                if (index == 3) {
                    assertEquals(false, data(request, "list-settings-next").get("hasMore"));
                    assertEquals(true, data(request, "search-settings-first").get("hasMore"));
                    assertFalse(((Map<?,?>) ((List<?>) data(request, "search-settings-first").get("items"))
                            .getFirst()).containsKey("content"));
                    return calls("review-3",
                            tool("search-settings-next", "search_settings", Map.of("keyword", "游泳", "limit", 1,
                                    "cursor", data(request, "search-settings-first").get("nextCursor"))),
                            tool("read-settings", "read_settings", Map.of("settingIds", List.of(firstSetting, secondSetting))),
                            tool("search-chapters-first", "search_chapters", Map.of("keyword", "游泳", "limit", 1)));
                }
                if (index == 4) {
                    assertEquals(false, data(request, "search-settings-next").get("hasMore"));
                    assertTrue(data(request, "read-settings").toString().contains("不会游泳"));
                    assertEquals(true, data(request, "search-chapters-first").get("hasMore"));
                    return calls("review-4",
                            tool("search-chapters-next", "search_chapters", Map.of("keyword", "游泳", "limit", 1,
                                    "cursor", data(request, "search-chapters-first").get("nextCursor"))),
                            tool("read-prior", "read_chapter", Map.of("chapterId", prior)),
                            tool("candidate", "propose_chapter_edit", Map.of("chapterId",target,"expectedVersion",2,"proposedContent", "林舟借助绳索渡过深水。",
                                    "reason", "人物设定明确不会游泳，前文也重复说明。")));
                }
                assertEquals(5, index);
                assertFalse(data(request, "search-chapters-next").isEmpty());
                assertTrue(data(request, "read-prior").toString().contains("不会游泳"));
                assertEquals(true, request.messages().getLast().replies().stream()
                        .filter(reply -> reply.callId().equals("candidate")).findFirst().orElseThrow().result().get("success"));
                assertEquals(Map.of("modelCallsUsed", 4, "modelCallsRemaining", 4, "toolCallsUsed", 11,
                        "toolCallsRemaining", 1, "finalResponseRequired", false),
                        request.messages().getLast().replies().getLast().result().get("budget"));
                return new Response("建议补充过河方式，以保持人物设定和前文一致。", List.of(),
                        FinishReason.FINAL, "review-5", "end_turn", null);
            };
            try (RuntimeFixture scheduler = scheduler(dataSource, scripted)) {
                scheduler.start();
                String replyJobId = scheduler.submit(new Request(project, target, 2,
                        "检查第三章与人物设定及前文是否矛盾", UUID.randomUUID().toString())).replyJobId();
                await(() -> "SUCCEEDED".equals(status(dataSource, replyJobId)));
                Map<String,Object> detail = new QueryFixture(dataSource).detail(replyJobId);
                assertEquals(5, detail.get("modelCallCount"));
                assertEquals(11, detail.get("toolCallCount"));
                assertEquals(11, count(dataSource, "SELECT count(*) FROM tb_agent_step s JOIN tb_agent_message m "
                        + "ON m.reply_job_id=s.reply_job_id AND m.tool_execution_id=s.tool_execution_id "
                        + "WHERE s.reply_job_id='" + replyJobId + "' AND m.role='TOOL' AND m.content=s.result "
                        + "AND s.result ? 'budget'"));
                List<?> steps = (List<?>) detail.get("steps");
                assertEquals(List.of("read_chapter", "list_chapters", "list_settings", "list_settings", "search_settings",
                        "search_settings", "read_settings", "search_chapters", "search_chapters",
                        "read_chapter", "propose_chapter_edit"),
                        steps.stream().map(item -> ((Map<?,?>) item).get("toolName")).toList());
                assertNotNull(detail.get("proposalId"));
                Map<String,Object> proposal = new QueryFixture(dataSource).proposal(detail.get("proposalId").toString());
                assertEquals("PENDING", proposal.get("status"));
                assertEquals(original, content.chapter(target).get("content"));
                assertEquals(2, content.chapter(target).get("version"));
                List<?> sources = (List<?>) detail.get("sources");
                assertTrue(sources.stream().anyMatch(item -> "FULL_CHAPTER".equals(((Map<?,?>) item).get("kind"))
                        && target.equals(((Map<?,?>) item).get("chapterId"))));
                assertTrue(sources.stream().anyMatch(item -> "FULL_CHAPTER".equals(((Map<?,?>) item).get("kind"))
                        && prior.equals(((Map<?,?>) item).get("chapterId"))));
                assertEquals(2, sources.stream().filter(item -> "FULL_SETTING".equals(((Map<?,?>) item).get("kind"))).count());
                assertTrue(sources.stream().anyMatch(item -> "SEARCH_SNIPPET".equals(((Map<?,?>) item).get("kind"))));
                assertTrue(sources.stream().allMatch(item -> Boolean.TRUE.equals(((Map<?,?>) item).get("providedToModel"))));
            }
        });
    }

    @Test void editsBetweenReadsAndSearchPagesKeepBaseFirstReadAndViewVersions() throws Exception {
        withDatabase(source -> {
            Flyway.configure().dataSource(source).load().migrate();
            ContentFixture content = new ContentFixture(source);
            String project = (String) content.createProject("version-view").get("id");
            String prior = (String) content.createChapter(project, "prior").get("id");
            String second = (String) content.createChapter(project, "second").get("id");
            String target = (String) content.createChapter(project, "target").get("id");
            String priorOld = "needle prior old", secondOld = "needle second old", targetOld = "needle target old";
            content.saveChapter(prior, priorOld, 1);
            content.saveChapter(second, secondOld, 1);
            content.saveChapter(target, targetOld, 1);
            AtomicInteger turn = new AtomicInteger();
            String[] pinnedView = new String[1];
            ModelGateway scripted = request -> switch (turn.incrementAndGet()) {
                case 1 -> calls("read-before-edit",
                        tool("target-first", "read_chapter", Map.of("chapterId", target)),
                        tool("prior-first", "read_chapter", Map.of("chapterId", prior)));
                case 2 -> {
                    assertEquals(targetOld, data(request, "target-first").get("content"));
                    assertEquals(priorOld, data(request, "prior-first").get("content"));
                    content.saveChapter(target, "changed target", 2);
                    content.saveChapter(prior, "changed prior", 2);
                    yield calls("search-after-edit", tool("page-one", "search_chapters",
                            Map.of("keyword", "needle", "scope", "ALL_CHAPTERS", "limit", 1)));
                }
                case 3 -> {
                    Map<String,Object> firstPage = data(request, "page-one");
                    List<?> matches = (List<?>) firstPage.get("matches");
                    assertEquals(1, matches.size());
                    assertEquals(prior, ((Map<?,?>) matches.getFirst()).get("chapterId"));
                    assertEquals(2, ((Number) ((Map<?,?>) matches.getFirst()).get("version")).intValue());
                    assertEquals(true, firstPage.get("hasMore"));
                    pinnedView[0] = (String) firstPage.get("viewId");
                    assertNotNull(pinnedView[0]);
                    content.saveChapter(second, "changed second", 2);
                    yield calls("page-and-read-after-edit",
                            tool("page-two", "search_chapters", Map.of("keyword", "needle", "scope", "ALL_CHAPTERS",
                                    "limit", 2, "cursor", firstPage.get("nextCursor"))),
                            tool("prior-again", "read_chapter", Map.of("chapterId", prior)),
                            tool("second-after-view", "read_chapter", Map.of("chapterId", second)),
                            tool("target-again", "read_chapter", Map.of("chapterId", target)));
                }
                case 4 -> {
                    Map<String,Object> secondPage = data(request, "page-two");
                    assertEquals(pinnedView[0], secondPage.get("viewId"));
                    List<?> matches = (List<?>) secondPage.get("matches");
                    assertEquals(List.of(second, target), matches.stream()
                            .map(item -> ((Map<?,?>) item).get("chapterId")).toList());
                    assertTrue(matches.stream().allMatch(item ->
                            ((Number) ((Map<?,?>) item).get("version")).intValue() == 2));
                    assertEquals(false, secondPage.get("hasMore"));
                    assertEquals(priorOld, data(request, "prior-again").get("content"));
                    assertEquals(secondOld, data(request, "second-after-view").get("content"));
                    assertEquals(targetOld, data(request, "target-again").get("content"));
                    yield new Response("检查完成。", List.of(), FinishReason.FINAL, "final", "end_turn", null);
                }
                default -> throw new AssertionError("Unexpected model turn");
            };
            try (RuntimeFixture scheduler = scheduler(source, scripted)) {
                scheduler.start();
                String replyJobId = scheduler.submit(new Request(project, target, 2,
                        "check version view", UUID.randomUUID().toString())).replyJobId();
                await(() -> "SUCCEEDED".equals(status(source, replyJobId)));
                assertEquals(4, turn.get());
                Map<String,Object> detail = new QueryFixture(source).detail(replyJobId);
                List<?> sources = (List<?>) detail.get("sources");
                assertTrue(sources.stream().filter(item -> ((Map<?,?>) item).get("chapterId") != null)
                        .allMatch(item -> ((Number) ((Map<?,?>) item).get("chapterVersion")).intValue() == 2));
                assertEquals(3, count(source, "SELECT count(*) FROM tb_reply_job_chapter_view WHERE reply_job_id='"
                        + replyJobId + "' AND version=2"));
                assertEquals("changed target", content.chapter(target).get("content"));
                assertEquals("changed prior", content.chapter(prior).get("content"));
                assertEquals("changed second", content.chapter(second).get("content"));
            }
        });
    }

    @Test void malformedChatToolArgumentsAreReturnedAndCorrectedAcrossHttpAndPostgres() throws Exception {
        withDatabase(source -> {
            Fixture fixture = fixtureAfterMigration(source, "chat-argument-correction");
            AtomicInteger calls = new AtomicInteger();
            HttpServer provider = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            provider.createContext("/v1/chat/completions", exchange -> {
                int index = calls.incrementAndGet();
                JsonMapper mapper = JsonMapper.builder().build();
                var body = mapper.readTree(exchange.getRequestBody().readAllBytes());
                if (index == 2) {
                    var messages = body.path("messages");
                    var reply = messages.get(messages.size() - 1);
                    assertEquals("tool", reply.path("role").asText());
                    assertEquals("bad-arguments", reply.path("tool_call_id").asText());
                    assertEquals("VALIDATION_ERROR", mapper.readTree(reply.path("content").asText())
                            .path("error").path("code").asText());
                    assertEquals("not-json", messages.get(messages.size() - 2).path("tool_calls")
                            .get(0).path("function").path("arguments").asText());
                }
                String response = switch (index) {
                    case 1 -> chatToolResponse("bad-arguments", "not-json");
                    case 2 -> chatToolResponse("corrected-read", "{\"chapterId\":\"" + fixture.chapter() + "\"}");
                    case 3 -> """
                            {"id":"final","choices":[{"message":{"role":"assistant","content":"已读取目标章并完成检查。"},
                             "finish_reason":"stop"}]}
                            """;
                    default -> throw new AssertionError("Unexpected model call " + index);
                };
                byte[] bytes;
                try { bytes = StreamingResponses.chat(response).getBytes(StandardCharsets.UTF_8); }
                catch (Exception e) { throw new java.io.IOException(e); }
                assertTrue(body.path("stream").asBoolean());
                exchange.getResponseHeaders().add("Content-Type", "text/event-stream");
                exchange.sendResponseHeaders(200, bytes.length);
                try (var output = exchange.getResponseBody()) { output.write(bytes); }
            });
            provider.start();
            try (ChatCompletionsModelGateway gateway = new ChatCompletionsModelGateway("local-test-key",
                    "http://127.0.0.1:" + provider.getAddress().getPort());
                 RuntimeFixture scheduler = new RuntimeFixture(source, gateway, Clock.systemUTC(), "system", "scripted", 100,
                         "0123456789abcdef0123456789abcdef".getBytes(), "/v1/chat/completions")) {
                scheduler.start();
                String replyJobId = scheduler.submit(fixture.request("correct malformed arguments")).replyJobId();
                await(() -> "SUCCEEDED".equals(status(source, replyJobId)));
                var detail = new QueryFixture(source).detail(replyJobId);
                assertEquals(3, calls.get());
                assertEquals(3, detail.get("modelCallCount"));
                assertEquals(2, detail.get("toolCallCount"));
                List<?> steps = (List<?>) detail.get("steps");
                assertEquals("VALIDATION_ERROR", ((Map<?, ?>) steps.get(0)).get("errorCode"));
                assertEquals("SUCCEEDED", ((Map<?, ?>) steps.get(1)).get("status"));
                assertNull(detail.get("proposalId"));
            } finally { provider.stop(0); }
        });
    }

    @Test void modelFailuresStayDistinctAndNeverPublishAProposal() throws Exception {
        withDatabase(source -> {
            Flyway.configure().dataSource(source).load().migrate();
            for (String code : List.of("MODEL_AUTH_ERROR", "MODEL_PAYMENT_REQUIRED", "MODEL_NETWORK_ERROR", "MODEL_TIMEOUT")) {
                Fixture fixture = fixture(source, code);
                AtomicInteger attempts = new AtomicInteger();
                ModelGateway failure = request -> {
                    attempts.incrementAndGet();
                    throw new ModelGateway.ModelException(code, "Simulated provider failure");
                };
                try (RuntimeFixture scheduler = scheduler(source, failure)) {
                    scheduler.start();
                    String replyJobId = scheduler.submit(fixture.request("check")).replyJobId();
                    await(() -> "FAILED".equals(status(source, replyJobId)));
                    assertEquals(code, errorCode(source, replyJobId));
                    assertEquals(Set.of("MODEL_NETWORK_ERROR", "MODEL_TIMEOUT").contains(code) ? 3 : 1, attempts.get());
                    assertEquals(0, count(source, "SELECT count(*) FROM tb_edit_proposal WHERE reply_job_id='" + replyJobId + "'"));
                }
            }
            Fixture refusedFixture = fixture(source, "refused");
            AtomicInteger refusedCalls = new AtomicInteger();
            ModelGateway refused = request -> {
                refusedCalls.incrementAndGet();
                return new Response("", List.of(), FinishReason.REFUSED, "refused", "refusal", null);
            };
            try (RuntimeFixture scheduler = scheduler(source, refused)) {
                scheduler.start();
                String replyJobId = scheduler.submit(refusedFixture.request("check")).replyJobId();
                await(() -> "FAILED".equals(status(source, replyJobId)));
                assertEquals("MODEL_REFUSED", errorCode(source, replyJobId));
                assertEquals(1, refusedCalls.get());
                assertEquals(0, count(source, "SELECT count(*) FROM tb_edit_proposal WHERE reply_job_id='" + replyJobId + "'"));
            }
            Fixture blankFixture = fixture(source, "blank-analysis");
            AtomicInteger blankCalls = new AtomicInteger();
            ModelGateway blank = request -> blankCalls.incrementAndGet() == 1
                    ? calls("read", tool("target", "read_chapter", Map.of("chapterId", blankFixture.chapter())))
                    : new Response("  ", List.of(), FinishReason.FINAL, "blank", "end_turn", null);
            try (RuntimeFixture scheduler = scheduler(source, blank)) {
                scheduler.start();
                String replyJobId = scheduler.submit(blankFixture.request("check")).replyJobId();
                await(() -> "FAILED".equals(status(source, replyJobId)));
                assertEquals("INVALID_MODEL_RESPONSE", errorCode(source, replyJobId));
                assertEquals(2, blankCalls.get());
                assertEquals(0, count(source, "SELECT count(*) FROM tb_edit_proposal WHERE reply_job_id='" + replyJobId + "'"));
            }
            Fixture unexpectedFixture = fixture(source, "unexpected-provider-failure");
            ModelGateway unexpected = request -> { throw new IllegalStateException("Bearer sensitive-canary"); };
            try (RuntimeFixture scheduler = scheduler(source, unexpected)) {
                scheduler.start();
                String replyJobId = scheduler.submit(unexpectedFixture.request("check")).replyJobId();
                await(() -> "FAILED".equals(status(source, replyJobId)));
                QueryFixture query = new QueryFixture(source);
                assertEquals("MODEL_ERROR", errorCode(source, replyJobId));
                assertFalse(query.detail(replyJobId).toString().contains("sensitive-canary"));
                assertFalse(query.trace(replyJobId).toString().contains("sensitive-canary"));
                assertFalse(query.events(replyJobId, 0, 100).toString().contains("sensitive-canary"));
            }
        });
    }

    @Test void developerTraceRedactsOpaqueReasoningWhileContinuationKeepsIt() throws Exception {
        withDatabase(source -> {
            Flyway.configure().dataSource(source).load().migrate();
            Fixture fixture = fixture(source, "opaque-trace");
            String hidden = "hidden-phase-detail";
            AtomicInteger turns = new AtomicInteger();
            ModelGateway scripted = request -> {
                if (turns.incrementAndGet() == 1) return new Response(List.of(
                        new OpaquePart(JSON.valueToTree(Map.of("type", "chat_reasoning",
                                "reasoning_content", hidden))),
                        tool("read-target", "read_chapter", Map.of("chapterId", fixture.chapter()))),
                        FinishReason.TOOL_CALLS, "first", "tool_calls", null);
                assertEquals(hidden, ((OpaquePart) request.messages().get(1).content().getFirst())
                        .providerBlock().path("reasoning_content").asText());
                assertEquals("body", data(request, "read-target").get("content"));
                return new Response("检查完成。", List.of(), FinishReason.FINAL, "second", "stop", null);
            };
            try (RuntimeFixture scheduler = scheduler(source, scripted)) {
                scheduler.start();
                String replyJobId = scheduler.submit(fixture.request("check")).replyJobId();
                await(() -> "SUCCEEDED".equals(status(source, replyJobId)));
                assertEquals(2, turns.get());
                assertEquals(1, count(source, "SELECT count(*) FROM tb_agent_message WHERE reply_job_id='" + replyJobId
                        + "' AND content::text LIKE '%" + hidden + "%'"));
                QueryFixture query = new QueryFixture(source);
                try (Connection connection = source.getConnection(); Statement statement = connection.createStatement()) {
                    statement.executeUpdate("UPDATE tb_conversation_reply_job SET config_snapshot=config_snapshot || "
                            + "'{\"apiKey\":\"config-secret-canary\"}'::jsonb WHERE id='" + replyJobId + "'");
                }
                Map<String,Object> trace = query.trace(replyJobId);
                assertFalse(trace.toString().contains(hidden));
                assertEquals("scripted", trace.get("modelId"));
                Map<?,?> modelConfig = (Map<?,?>) trace.get("modelConfig");
                assertEquals(Set.of("apiPath", "maxOutputTokens", "contextWindowTokens"), modelConfig.keySet());
                assertEquals(100, ((com.fasterxml.jackson.databind.JsonNode) modelConfig.get("maxOutputTokens")).asInt());
                assertFalse(trace.toString().contains("config-secret-canary"));
                List<?> messages = (List<?>) trace.get("messages");
                Map<?,?> assistant = (Map<?,?>) messages.get(1);
                var block = ((com.fasterxml.jackson.databind.JsonNode) assistant.get("content")).get(0).path("block");
                assertEquals("chat_reasoning", block.path("type").asText());
                assertTrue(block.path("redacted").asBoolean());
                assertFalse(query.detail(replyJobId).toString().contains(hidden));
                assertFalse(query.events(replyJobId, 0, 100).toString().contains(hidden));
            }
        });
    }

    private static String chatToolResponse(String callId, String arguments) throws java.io.IOException {
        return "{\"id\":\"" + callId + "\",\"choices\":[{\"message\":{\"role\":\"assistant\",\"content\":null,"
                + "\"tool_calls\":[{\"id\":\"" + callId + "\",\"type\":\"function\",\"function\":{"
                + "\"name\":\"read_chapter\",\"arguments\":" + JSON.writeValueAsString(arguments) + "}}]},"
                + "\"finish_reason\":\"tool_calls\"}]}";
    }

    private static Fixture fixtureAfterMigration(PGSimpleDataSource source, String name) throws SQLException {
        Flyway.configure().dataSource(source).load().migrate();
        return fixture(source, name);
    }

    private static ToolCall tool(String id, String name, Map<String,?> args) {
        return new ToolCall(id, name, JSON.valueToTree(args));
    }
    private static Response calls(String id, ToolCall... tools) {
        return new Response("", List.of(tools), FinishReason.TOOL_CALLS, id, "tool_use", null);
    }
    @SuppressWarnings("unchecked")
    private static Map<String,Object> data(ModelGateway.Request request, String callId) {
        ToolReply reply = request.messages().getLast().replies().stream()
                .filter(item -> item.callId().equals(callId)).findFirst().orElseThrow();
        assertEquals(true, reply.result().get("success"), callId + " failed: " + reply.result());
        return (Map<String,Object>) reply.result().get("data");
    }

    @Test void scriptedReplyJobCompletesAndReleasesCapacity() throws Exception {
        withDatabase(dataSource -> {
            ModelGateway scripted = request -> responseFor(request);
            try (RuntimeFixture scheduler = scheduler(dataSource, scripted)) {
                scheduler.start();
                Fixture fixture = fixture(dataSource, "simple");
                Request request = fixture.request("check");
                Receipt receipt = scheduler.submit(request);
                assertTrue(receipt.created());
                assertEquals(receipt.replyJobId(), scheduler.submit(request).replyJobId());
                await(() -> "SUCCEEDED".equals(status(dataSource, receipt.replyJobId())) && scheduler.runningThreads() == 0);
                assertEquals(2, count(dataSource, "SELECT model_call_count FROM tb_conversation_reply_job WHERE id='" + receipt.replyJobId() + "'"));
            }
        });
    }

    @Test void configuredContextWindowFailsBeforeFirstModelRequestAndIsSnapshotted() throws Exception {
        withDatabase(source -> {
            AtomicInteger modelCalls = new AtomicInteger();
            ModelGateway scripted = request -> {
                modelCalls.incrementAndGet();
                return responseFor(request);
            };
            try (RuntimeFixture scheduler = new RuntimeFixture(source, scripted, Clock.systemUTC(), "system", "scripted",
                    100, "0123456789abcdef0123456789abcdef".getBytes(), "/v1/messages", 3_000)) {
                scheduler.start();
                Fixture fixture = fixture(source, "short-model-window");
                String replyJobId = scheduler.submit(fixture.request("check")).replyJobId();
                await(() -> "FAILED".equals(status(source, replyJobId)));
                assertEquals("LIMIT_EXCEEDED", errorCode(source, replyJobId));
                assertEquals(0, modelCalls.get());
                assertEquals(0, count(source, "SELECT model_call_count FROM tb_conversation_reply_job WHERE id='" + replyJobId + "'"));
                assertEquals(3_000, count(source, "SELECT (config_snapshot->>'contextWindowTokens')::int "
                        + "FROM tb_conversation_reply_job WHERE id='" + replyJobId + "'"));
            }
        });
    }

    @Test void competingConsumersClaimOnceAndALateOwnerCannotPublishAfterReclaim() throws Exception {
        withDatabase(source -> {
            Flyway.configure().dataSource(source).load().migrate();
            var fixture = fixture(source, "claim race");
            var db = new com.mojie.common.repository.jdbc.JdbcAccess(source);
            var completion = TestServices.completion(source);
            var lifecycle = TestServices.lifecycle(source, completion);
            var repo = new com.mojie.agent.repository.jdbc.JdbcReplyJobRepository(source);
            try (var producer = scheduler(source, request -> { throw new AssertionError("Producer called model"); });
                 var consumers = Executors.newFixedThreadPool(2)) {
                String job = producer.submit(fixture.request("race")).replyJobId();
                var go = new CountDownLatch(1);
                List<Future<ReplyClaim>> results = new ArrayList<>();
                for (int i = 0; i < 2; i++) results.add(consumers.submit(() -> {
                    go.await();
                    return lifecycle.claim(UUID.randomUUID());
                }));
                go.countDown();
                List<ReplyClaim> claims = new ArrayList<>();
                for (var result : results) {
                    var claim = result.get(3, TimeUnit.SECONDS);
                    if (claim != null) claims.add(claim);
                }
                assertEquals(1, claims.size());
                var old = claims.getFirst();
                assertEquals(job, old.replyJobId());
                assertTrue(repo.renew(old));
                TestServices.trace(source).modelStarted(job, 1, List.of(1L));
                db.update("UPDATE tb_conversation_reply_attempt SET lease_expires_at=now() WHERE id=?", old.attemptId());
                assertFalse(repo.renew(old));
                assertEquals("RETRY_WAIT", completion.recover(fixture.project(), job).status());
                assertEquals(job, repo.activeSlot(fixture.project()));
                db.update("UPDATE tb_conversation_reply_job SET next_attempt_at=now() WHERE id=?::uuid", job);
                var replacement = lifecycle.claim(UUID.randomUUID());
                assertNotEquals(old.attemptId(), replacement.attemptId());
                assertEquals(1, replacement.callOffset());
                var execution = new com.mojie.common.security.UserScope.Execution(0, null, 0, null, () -> repo.fence(old));
                try (var scope = com.mojie.common.security.UserScope.worker(old.userId(), execution).bind()) {
                    assertThrows(java.util.concurrent.CancellationException.class,
                            () -> TestServices.trace(source).modelText(job, 1, "late text"));
                    assertThrows(java.util.concurrent.CancellationException.class,
                            () -> completion.finish(fixture.project(), job, new LoopOutcome.Cancelled()));
                }
                assertEquals("RUNNING", status(source, job));
                assertEquals(0, count(source, "SELECT count(*) FROM tb_agent_output"));
                assertEquals(2, count(source, "SELECT count(*) FROM tb_conversation_reply_attempt"));
                assertEquals("RUNNING", producer.cancel(fixture.project(), job).status());
                assertFalse(repo.renew(replacement));
            }
        });
    }

    @Test void aSecondInstanceStartsWithoutDisturbingTheOwnerAndPreservesPartialOutputOnExpiry() throws Exception {
        withDatabase(source -> {
            Flyway.configure().dataSource(source).load().migrate();
            var fixture = fixture(source, "stream recovery");
            var entered = new CountDownLatch(1);
            var release = new CountDownLatch(1);
            ModelGateway partial = new ModelGateway() {
                public Response call(ModelGateway.Request request) { throw new AssertionError("Expected stream"); }
                public Response call(ModelGateway.Request request, java.util.function.Consumer<TextDelta> sink) {
                    sink.accept(new TextDelta("已收到"));
                    entered.countDown();
                    try { release.await(6, TimeUnit.SECONDS); }
                    catch (InterruptedException ignored) { }
                    return new Response("迟到的结果", List.of(), FinishReason.FINAL, "late", "stop", null);
                }
            };
            try (var producer = scheduler(source, request -> { throw new AssertionError("Unexpected replay"); });
                 var consumer = scheduler(source, partial)) {
                String job = producer.submit(fixture.request("stream")).replyJobId();
                consumer.start();
                assertTrue(entered.await(5, TimeUnit.SECONDS));
                producer.start();
                assertEquals("RUNNING", status(source, job));
                var db = new com.mojie.common.repository.jdbc.JdbcAccess(source);
                db.update("UPDATE tb_conversation_reply_attempt SET lease_expires_at=now() WHERE job_id=?::uuid", job);
                await(() -> "FAILED".equals(status(source, job)));
                release.countDown();
                await(() -> consumer.runningThreads() == 0);
                assertEquals("LEASE_EXPIRED", errorCode(source, job));
                assertEquals("已收到", db.first("SELECT text FROM tb_agent_output WHERE reply_job_id=?::uuid", job).get("text"));
                assertEquals(1, count(source, "SELECT count(*) FROM tb_conversation_reply_attempt"));
                assertEquals(0, count(source, "SELECT count(*) FROM tb_conversation_message WHERE role='ASSISTANT'"));
            } finally { release.countDown(); }
        });
    }

    @Test void cancellationDuringContextPreparationSettlesBeforeLeaseExpiry() throws Exception {
        withDatabase(source -> {
            var preparing = new CountDownLatch(1);
            var release = new CountDownLatch(1);
            var agent = com.mojie.config.AgentConfiguration.create(source, TestServices.transactions(source),
                    com.mojie.common.pagination.PageCursor.configured(), ReplyJobServicesIT::responseFor,
                    Clock.systemUTC(), UUID.randomUUID(), "0123456789abcdef".getBytes(), true);
            agent.replyJobs().conversationRuntime((job, context, tools) -> {
                preparing.countDown();
                try { release.await(10, TimeUnit.SECONDS); }
                catch (InterruptedException e) { Thread.currentThread().interrupt(); }
                throw new java.util.concurrent.CancellationException();
            });
            try (var workers = agent.executor(); var producer = scheduler(source, ReplyJobServicesIT::responseFor)) {
                agent.startup().start();
                var fixture = fixture(source, "prepare cancel");
                String job = producer.submit(fixture.request("cancel")).replyJobId();
                assertTrue(preparing.await(5, TimeUnit.SECONDS));
                agent.replyJobs().cancelProjectReplyJob(fixture.project(), job);
                await(() -> "CANCELLED".equals(status(source, job)));
                assertEquals(1, count(source, "SELECT count(*) FROM tb_conversation_reply_attempt WHERE status='CANCELLED'"));
            } finally { release.countDown(); }
        });
    }

    @Test void anotherInstanceCanCancelDuringProviderBackoff() throws Exception {
        withDatabase(source -> {
            var limited = scheduler(source, request -> {
                throw new ModelException("MODEL_RATE_LIMITED", "Retry later", 40);
            });
            try (limited; var producer = scheduler(source, ReplyJobServicesIT::responseFor)) {
                limited.start();
                var fixture = fixture(source, "remote cancellation");
                String job = producer.submit(fixture.request("backoff")).replyJobId();
                await(() -> "RETRY_WAIT".equals(status(source, job)));
                assertEquals(1, count(source, "SELECT count(*) FROM tb_conversation_reply_job WHERE next_attempt_at > now()+interval '35 seconds'"));
                assertEquals("CANCELLED", producer.cancel(fixture.project(), job).status());
                assertEquals(1, count(source, "SELECT count(*) FROM tb_conversation_reply_attempt WHERE status='FAILED'"));
                assertEquals(0, count(source, "SELECT count(*) FROM tb_project WHERE active_reply_job_id IS NOT NULL"));
            }
        });
    }

    @Test void databaseRecoveryRetriesAnAttemptWithoutCommittedOutput() throws Exception {
        withDatabase(source -> {
            AtomicBoolean unavailable = new AtomicBoolean();
            DataSource controlled = failConnectionsWhen(source, unavailable);
            CountDownLatch modelEntered = new CountDownLatch(1), modelRelease = new CountDownLatch(1);
            AtomicInteger modelCalls = new AtomicInteger();
            ModelGateway blocked = request -> {
                modelCalls.incrementAndGet();
                modelEntered.countDown();
                try { assertTrue(modelRelease.await(5, TimeUnit.SECONDS)); }
                catch (InterruptedException e) { Thread.currentThread().interrupt(); throw new RuntimeException(e); }
                return responseFor(request);
            };
            try (RuntimeFixture scheduler = new RuntimeFixture(controlled, blocked, Clock.systemUTC(), "system", "scripted",
                    100, "0123456789abcdef0123456789abcdef".getBytes())) {
                scheduler.start();
                Fixture fixture = fixture(source, "recovery");
                String replyJobId = scheduler.submit(fixture.request("recover")).replyJobId();
                assertTrue(modelEntered.await(5, TimeUnit.SECONDS));
                unavailable.set(true);
                modelRelease.countDown();
                await(() -> scheduler.runningThreads() == 0);
                assertEquals("RUNNING", status(source, replyJobId));
                try (var c = source.getConnection(); var sql = c.createStatement()) {
                    sql.executeUpdate("UPDATE tb_conversation_reply_attempt SET lease_expires_at=now() WHERE job_id='" + replyJobId + "'");
                }

                unavailable.set(false);
                await(() -> "SUCCEEDED".equals(status(source, replyJobId)));
                assertEquals(1, count(source, "SELECT count(*) FROM tb_conversation_reply_attempt WHERE job_id='" + replyJobId + "' AND status='INTERRUPTED'"));
                assertEquals(3, modelCalls.get());
                assertEquals(0, count(source, "SELECT count(*) FROM tb_edit_proposal WHERE reply_job_id='" + replyJobId + "'"));
                assertEquals(0, count(source, "SELECT count(*) FROM tb_project WHERE id='" + fixture.project()
                        + "' AND active_reply_job_id IS NOT NULL"));
                assertEquals(1, count(source, "SELECT count(*) FROM tb_agent_event WHERE reply_job_id='" + replyJobId
                        + "' AND type='reply_job.succeeded'"));
            } finally { modelRelease.countDown(); unavailable.set(false); }
        });
    }

    @Test void toolFinishEventFailureRollsBackStepReplyAndEvidence() throws Exception {
        withDatabase(source -> {
            Flyway.configure().dataSource(source).load().migrate();
            Fixture fixture = fixture(source, "tool-transaction-failure");
            failAgentEventInsert(source, "tool.finished");
            AtomicInteger modelCalls = new AtomicInteger();
            ModelGateway scripted = request -> {
                modelCalls.incrementAndGet();
                return calls("read-turn", tool("read-target", "read_chapter",
                        Map.of("chapterId", fixture.chapter())));
            };
            try (RuntimeFixture scheduler = scheduler(source, scripted)) {
                scheduler.start();
                String replyJobId = scheduler.submit(fixture.request("read")).replyJobId();
                await(() -> "FAILED".equals(status(source, replyJobId)));
                assertEquals("PERSISTENCE_ERROR", errorCode(source, replyJobId));
                assertEquals(1, modelCalls.get());
                assertEquals(1, count(source, "SELECT count(*) FROM tb_agent_step WHERE reply_job_id='" + replyJobId
                        + "' AND status='ABORTED'"));
                assertEquals(0, count(source, "SELECT count(*) FROM tb_agent_step WHERE reply_job_id='" + replyJobId
                        + "' AND status='SUCCEEDED'"));
                assertEquals(0, count(source, "SELECT count(*) FROM tb_agent_message WHERE reply_job_id='" + replyJobId
                        + "' AND role='TOOL'"));
                assertEquals(0, count(source, "SELECT count(*) FROM tb_agent_context_item WHERE reply_job_id='" + replyJobId + "'"));
                assertEquals(0, count(source, "SELECT count(*) FROM tb_agent_event WHERE reply_job_id='" + replyJobId
                        + "' AND type='tool.finished'"));
                assertEquals(0, count(source, "SELECT tool_text_codepoints FROM tb_conversation_reply_job WHERE id='" + replyJobId + "'"));
                assertEquals(0, count(source, "SELECT count(*) FROM tb_project WHERE id='" + fixture.project()
                        + "' AND active_reply_job_id IS NOT NULL"));
            }
        });
    }

    @Test void successEventFailureRollsBackProposalStatusAndActivitySlot() throws Exception {
        withDatabase(source -> {
            Flyway.configure().dataSource(source).load().migrate();
            Fixture fixture = fixture(source, "success-transaction-failure");
            failAgentEventInsert(source, "reply_job.succeeded");
            AtomicInteger modelCalls = new AtomicInteger();
            ModelGateway scripted = request -> {
                int index = modelCalls.incrementAndGet();
                if (index == 1) return calls("read",tool("read-target", "read_chapter", Map.of("chapterId", fixture.chapter())));
                if (index == 2) return calls("proposal-turn",tool("candidate", "propose_chapter_edit", Map.of("chapterId",fixture.chapter(),"expectedVersion",1,"proposedContent", "revised body", "reason", "fix")));
                return new Response("建议修改正文。", List.of(), FinishReason.FINAL, "final-turn", "end_turn", null);
            };
            try (RuntimeFixture scheduler = scheduler(source, scripted)) {
                scheduler.start();
                String replyJobId = scheduler.submit(fixture.request("propose")).replyJobId();
                await(() -> "FAILED".equals(status(source, replyJobId)));
                assertEquals("PERSISTENCE_ERROR", errorCode(source, replyJobId));
                assertEquals(3, modelCalls.get());
                assertEquals(2, count(source, "SELECT count(*) FROM tb_agent_step WHERE reply_job_id='" + replyJobId
                        + "' AND status='SUCCEEDED'"));
                assertEquals(0, count(source, "SELECT count(*) FROM tb_edit_proposal WHERE reply_job_id='" + replyJobId + "'"));
                assertEquals(0, count(source, "SELECT count(*) FROM tb_agent_event WHERE reply_job_id='" + replyJobId
                        + "' AND type='reply_job.succeeded'"));
                assertEquals(1, count(source, "SELECT count(*) FROM tb_agent_event WHERE reply_job_id='" + replyJobId
                        + "' AND type='reply_job.failed'"));
                assertEquals(0, count(source, "SELECT count(*) FROM tb_project WHERE id='" + fixture.project()
                        + "' AND active_reply_job_id IS NOT NULL"));
            }
        });
    }

    @Test void cancelledAfterToolReplyPersistsExecutionButMarksSourceUnsent() throws Exception {
        withDatabase(source -> {
            Flyway.configure().dataSource(source).load().migrate();
            Fixture fixture = fixture(source, "unsent-source");
            Clock clock = Clock.systemUTC();
            ReplyJobCompletionService terminal = TestServices.completion(source);
            ReplyJobLifecycleService lifecycle = TestServices.lifecycle(source, terminal);
            UUID processId = UUID.randomUUID();
            ReplyJobFixture admission = TestServices.admission(source);
            String replyJobId = admission.create(fixture.request("read then cancel"),
                    new Config("system", "{\"tools\":[]}", "scripted", Map.of("maxOutputTokens", 100)))
                    .replyJobId();
            assertNotNull(lifecycle.claim(processId));

            ReplyJobTraceService trace = TestServices.trace(source);
            ToolCall call = tool("read-target", "read_chapter", Map.of("chapterId", fixture.chapter()));
            trace.modelStarted(replyJobId, 1, List.of(1L));
            long assistantSeq = trace.modelFinished(replyJobId, 1, new Response(
                    List.of(new OpaquePart(JSON.readTree("{\"type\":\"thinking\",\"thinking\":\"private reasoning\"}")),
                            new TextPart("我先阅读本章，再核对人物动机。"), call),
                    FinishReason.TOOL_CALLS, "tool-turn", "tool_use", Map.of()));
            assertEquals(2L, assistantSeq);
            String executionId = trace.toolStarted(replyJobId, 1, call);
            Map<String,Object> running = new QueryFixture(source).detail(replyJobId);
            assertEquals("RUNNING", running.get("status"));
            List<?> activities = (List<?>) running.get("activities");
            assertEquals(1, activities.size());
            assertEquals("我先阅读本章，再核对人物动机。", ((Map<?,?>) activities.getFirst()).get("text"));
            assertFalse(activities.toString().contains("private reasoning"));
            ToolContext context = new ToolContext(replyJobId, fixture.project());
            AgentTool read = ContentTools.all(TestServices.toolContent(source), "0123456789abcdef".getBytes())
                    .stream().filter(item -> item.spec().name().equals("read_chapter")).findFirst().orElseThrow();
            AgentTool.ToolResult result = read.execute(call.arguments(), context);
            assertTrue(result.success());
            String wire = JSON.writeValueAsString(result.wire());
            long replySeq = trace.toolFinished(replyJobId, 1, call, executionId, result, wire,
                    wire.codePointCount(0, wire.length()), true);
            assertEquals(3L, replySeq);

            assertEquals(new CancelResult("RUNNING", true),
                    lifecycle.requestCancel(fixture.project(), replyJobId));
            assertEquals("CANCELLED", terminal.finish(fixture.project(), replyJobId, new LoopOutcome.Cancelled()).status());
            Map<String,Object> detail = new QueryFixture(source).detail(replyJobId);
            assertEquals("CANCELLED", detail.get("status"));
            assertEquals(activities, detail.get("activities"));
            assertEquals(1, count(source, "SELECT count(*) FROM tb_agent_step WHERE reply_job_id='" + replyJobId
                    + "' AND status='SUCCEEDED'"));
            assertEquals(1, count(source, "SELECT count(*) FROM tb_agent_message WHERE reply_job_id='" + replyJobId
                    + "' AND role='TOOL'"));
            List<?> sources = (List<?>) detail.get("sources");
            assertEquals(1, sources.size());
            assertEquals(false, ((Map<?,?>) sources.getFirst()).get("providedToModel"));
            assertNull(detail.get("proposalId"));
        });
    }

    @Test void queuedCancellationLeavesBothConsumersBusyUntilTheyExit() throws Exception {
        withDatabase(dataSource -> {
            CountDownLatch entered = new CountDownLatch(2);
            CountDownLatch release = new CountDownLatch(1);
            ModelGateway blocked = request -> {
                if (request.messages().size() == 1) {
                    entered.countDown();
                    long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
                    while (release.getCount() > 0 && System.nanoTime() < end) {
                        try { release.await(100, TimeUnit.MILLISECONDS); }
                        catch (InterruptedException ignored) { /* Simulate a provider call that has not exited yet. */ }
                    }
                }
                return responseFor(request);
            };
            try (RuntimeFixture scheduler = scheduler(dataSource, blocked)) {
                scheduler.start();
                Fixture first = fixture(dataSource, "one");
                Fixture second = fixture(dataSource, "two");
                Fixture third = fixture(dataSource, "three");
                String firstReplyJob = scheduler.submit(first.request("check 1")).replyJobId();
                String secondReplyJob = scheduler.submit(second.request("check 2")).replyJobId();
                assertTrue(entered.await(5, TimeUnit.SECONDS));
                String queuedReplyJob = scheduler.submit(third.request("check 3")).replyJobId();
                assertEquals("QUEUED", status(dataSource, queuedReplyJob));
                assertEquals(2, scheduler.runningThreads());
                assertEquals("CANCELLED", scheduler.cancel(third.project(), queuedReplyJob).status());
                await(() -> scheduler.runningThreads() == 2);
                assertEquals("RUNNING", scheduler.cancel(first.project(), firstReplyJob).status());
                assertEquals(2, scheduler.runningThreads());
                release.countDown();
                await(() -> "CANCELLED".equals(status(dataSource, firstReplyJob))
                        && "SUCCEEDED".equals(status(dataSource, secondReplyJob)) && scheduler.runningThreads() == 0);
                assertEquals("CANCELLED", status(dataSource, queuedReplyJob));
            } finally { release.countDown(); }
        });
    }

    @Test void databaseQueuesFurtherRequestsWhileBothConsumersAreOccupied() throws Exception {
        withDatabase(dataSource -> {
            CountDownLatch running = new CountDownLatch(2);
            CountDownLatch release = new CountDownLatch(1);
            ModelGateway blocked = request -> {
                if (request.messages().size() == 1) {
                    running.countDown();
                    long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
                    while (release.getCount() > 0 && System.nanoTime() < end) {
                        try { release.await(100, TimeUnit.MILLISECONDS); }
                        catch (InterruptedException ignored) { /* Keep the physical workers occupied. */ }
                    }
                }
                return responseFor(request);
            };
            try (RuntimeFixture scheduler = scheduler(dataSource, blocked)) {
                scheduler.start();
                List<Fixture> fixtures = new ArrayList<>();
                for (int i = 0; i < 11; i++) fixtures.add(fixture(dataSource, "capacity-" + i));
                List<String> accepted = new ArrayList<>();
                accepted.add(scheduler.submit(fixtures.get(0).request("check 0")).replyJobId());
                accepted.add(scheduler.submit(fixtures.get(1).request("check 1")).replyJobId());
                assertTrue(running.await(5, TimeUnit.SECONDS));
                for (int i = 2; i < 10; i++)
                    accepted.add(scheduler.submit(fixtures.get(i).request("check " + i)).replyJobId());
                String replacement = scheduler.submit(fixtures.get(10).request("overflow")).replyJobId();
                assertEquals("QUEUED", status(dataSource, replacement));
                assertEquals(11, count(dataSource, "SELECT count(*) FROM tb_conversation_reply_job"));
                BusinessException busy = assertThrows(BusinessException.class,
                        () -> new ContentFixture(dataSource).deleteProject(fixtures.get(2).project()));
                assertEquals("RESOURCE_BUSY", busy.code());
                assertEquals(2, scheduler.runningThreads());

                String cancelled = accepted.get(9);
                assertEquals("CANCELLED", scheduler.cancel(fixtures.get(9).project(), cancelled).status());
                assertEquals(0, count(dataSource, "SELECT count(*) FROM tb_conversation_reply_attempt WHERE job_id='" + cancelled + "'"));
                assertEquals("QUEUED", status(dataSource, replacement));
                assertEquals(2, scheduler.runningThreads());
                release.countDown();
                await(() -> accepted.subList(0, 9).stream().allMatch(id -> "SUCCEEDED".equals(status(dataSource, id)))
                        && "SUCCEEDED".equals(status(dataSource, replacement))
                        && scheduler.runningThreads() == 0);
                assertEquals("CANCELLED", status(dataSource, cancelled));
            } finally { release.countDown(); }
        });
    }

    @Test void concurrentSubmissionsForOneProjectAdmitOnlyOneReplyJob() throws Exception {
        withDatabase(dataSource -> {
            CountDownLatch release = new CountDownLatch(1);
            ModelGateway blocked = request -> {
                if (request.messages().size() == 1) {
                    try { release.await(10, TimeUnit.SECONDS); }
                    catch (InterruptedException e) { Thread.currentThread().interrupt(); }
                }
                return responseFor(request);
            };
            try (RuntimeFixture scheduler = scheduler(dataSource, blocked)) {
                scheduler.start();
                Fixture fixture = fixture(dataSource, "one-project");
                CountDownLatch start = new CountDownLatch(1);
                ExecutorService submitters = Executors.newFixedThreadPool(2);
                try {
                    List<Future<Object>> results = new ArrayList<>();
                    for (int i = 0; i < 2; i++) {
                        int number = i;
                        results.add(submitters.submit(() -> {
                            start.await();
                            try { return scheduler.submit(fixture.request("concurrent " + number)); }
                            catch (BusinessException rejected) { return rejected.code(); }
                        }));
                    }
                    start.countDown();
                    List<Object> outcomes = new ArrayList<>();
                    for (Future<Object> result : results) outcomes.add(result.get(5, TimeUnit.SECONDS));
                    List<Receipt> accepted = outcomes.stream()
                            .filter(Receipt.class::isInstance)
                            .map(Receipt.class::cast).toList();
                    assertEquals(1, accepted.size());
                    assertTrue(accepted.getFirst().created());
                    assertEquals(1, outcomes.stream().filter("RESOURCE_BUSY"::equals).count());
                    assertEquals(1, count(dataSource, "SELECT count(*) FROM tb_conversation_reply_job"));
                    await(() -> scheduler.runningThreads() == 1);
                    release.countDown();
                    await(() -> "SUCCEEDED".equals(status(dataSource, accepted.getFirst().replyJobId()))
                            && scheduler.runningThreads() == 0);
                } finally { release.countDown(); submitters.shutdownNow(); }
            } finally { release.countDown(); }
        });
    }

    @Test void timeoutSweepEndsDatabaseReplyJobWhileBlockedWorkerStillOwnsCapacity() throws Exception {
        withDatabase(dataSource -> {
            CountDownLatch entered = new CountDownLatch(1);
            CountDownLatch release = new CountDownLatch(1);
            ModelGateway blocked = request -> {
                if (request.messages().size() == 1) {
                    entered.countDown();
                    long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
                    while (release.getCount() > 0 && System.nanoTime() < end) {
                        try { release.await(100, TimeUnit.MILLISECONDS); }
                        catch (InterruptedException ignored) { }
                    }
                }
                return responseFor(request);
            };
            try (RuntimeFixture scheduler = scheduler(dataSource, blocked)) {
                scheduler.start();
                Fixture fixture = fixture(dataSource, "timeout");
                String job = scheduler.submit(fixture.request("check")).replyJobId();
                assertTrue(entered.await(5, TimeUnit.SECONDS));
                try (Connection connection = dataSource.getConnection(); Statement sql = connection.createStatement()) {
                    sql.execute("UPDATE tb_conversation_reply_job SET job_deadline_at = now() - interval '1 second' WHERE id='" + job + "'");
                }
                await(() -> "FAILED".equals(status(dataSource, job)));
                assertEquals(1, scheduler.runningThreads());
                release.countDown();
                await(() -> scheduler.runningThreads() == 0);
                assertEquals("REPLY_JOB_TIMEOUT", errorCode(dataSource, job));
            } finally { release.countDown(); }
        });
    }

    @Test void lateCancelledWorkerCannotClearNextReplyJobForSameProject() throws Exception {
        withDatabase(dataSource -> {
            Flyway.configure().dataSource(dataSource).load().migrate();
            CountDownLatch enteredA = new CountDownLatch(1);
            CountDownLatch enteredB = new CountDownLatch(1);
            CountDownLatch releaseA = new CountDownLatch(1);
            CountDownLatch releaseB = new CountDownLatch(1);
            Fixture fixture = fixture(dataSource, "same-project");
            String nextChapter = (String) new ContentFixture(dataSource)
                    .createChapter(fixture.project(), "下一章").get("id");
            ModelGateway delayed = request -> {
                if (request.messages().size() == 1) {
                    String instruction = request.messages().getFirst().content().stream()
                            .filter(TextPart.class::isInstance).map(TextPart.class::cast)
                            .findFirst().orElseThrow().text();
                    boolean oldReplyJob = instruction.endsWith(fixture.chapter());
                    (oldReplyJob ? enteredA : enteredB).countDown();
                    CountDownLatch gate = oldReplyJob ? releaseA : releaseB;
                    long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
                    while (gate.getCount() > 0 && System.nanoTime() < end) {
                        try { gate.await(100, TimeUnit.MILLISECONDS); }
                        catch (InterruptedException ignored) { /* Provider does not promptly exit. */ }
                    }
                }
                return responseFor(request);
            };
            try (RuntimeFixture scheduler = scheduler(dataSource, delayed)) {
                scheduler.start();
                String replyJobA = scheduler.submit(fixture.request("check A")).replyJobId();
                assertTrue(enteredA.await(5, TimeUnit.SECONDS));
                assertEquals("RUNNING", scheduler.cancel(fixture.project(), replyJobA).status());
                try (Connection connection = dataSource.getConnection(); PreparedStatement sql = connection.prepareStatement(
                        "UPDATE tb_conversation_reply_job SET job_deadline_at = now() - interval '1 second' WHERE id = ?::uuid")) {
                    sql.setString(1, replyJobA); sql.executeUpdate();
                }
                await(() -> "CANCELLED".equals(status(dataSource, replyJobA)));
                assertEquals(1, scheduler.runningThreads());

                String replyJobB = scheduler.submit(new Request(fixture.project(), nextChapter, 1,
                        "check B " + nextChapter, UUID.randomUUID().toString())).replyJobId();
                assertTrue(enteredB.await(5, TimeUnit.SECONDS));
                assertEquals(2, scheduler.runningThreads());
                assertEquals(1, count(dataSource, "SELECT count(*) FROM tb_project WHERE id='" + fixture.project()
                        + "' AND active_reply_job_id='" + replyJobB + "'"));

                assertEquals("CANCELLED", scheduler.cancel(fixture.project(), replyJobA).status());
                releaseA.countDown();
                await(() -> scheduler.runningThreads() == 1);
                assertEquals("CANCELLED", status(dataSource, replyJobA));
                assertEquals("RUNNING", status(dataSource, replyJobB));
                assertEquals(1, count(dataSource, "SELECT count(*) FROM tb_project WHERE id='" + fixture.project()
                        + "' AND active_reply_job_id='" + replyJobB + "'"));
                releaseB.countDown();
                await(() -> "SUCCEEDED".equals(status(dataSource, replyJobB)) && scheduler.runningThreads() == 0);
                assertEquals(0, count(dataSource, "SELECT count(*) FROM tb_project WHERE id='" + fixture.project()
                        + "' AND active_reply_job_id IS NOT NULL"));
            } finally { releaseA.countDown(); releaseB.countDown(); }
        });
    }

    @Test void concurrentReplyJobsMayReuseProviderAndToolCallIdsWithoutMixingResults() throws Exception {
        withDatabase(dataSource -> {
            Flyway.configure().dataSource(dataSource).load().migrate();
            ContentFixture content = new ContentFixture(dataSource);
            Fixture a = fixture(dataSource, "first-project");
            Fixture b = fixture(dataSource, "second-project");
            String firstBody = "甲项目独有的河岸线索";
            String secondBody = "乙项目独有的山谷线索";
            content.saveChapter(a.chapter(), firstBody, 1);
            content.saveChapter(b.chapter(), secondBody, 1);
            CountDownLatch bothStarted = new CountDownLatch(2);
            ModelGateway sharedIds = request -> {
                String instruction = request.messages().getFirst().content().stream()
                        .filter(TextPart.class::isInstance).map(TextPart.class::cast)
                        .findFirst().orElseThrow().text();
                boolean firstReplyJob = instruction.endsWith(a.chapter());
                String chapterId = firstReplyJob ? a.chapter() : b.chapter();
                String ownBody = firstReplyJob ? firstBody : secondBody;
                String otherBody = firstReplyJob ? secondBody : firstBody;
                if (request.messages().size() == 1) {
                    bothStarted.countDown();
                    try {
                        if (!bothStarted.await(5, TimeUnit.SECONDS)) throw new IllegalStateException("Reply jobs did not overlap");
                    } catch (InterruptedException e) { throw new IllegalStateException(e); }
                    return new Response("", List.of(tool("shared-tool-call", "read_chapter",
                            Map.of("chapterId", chapterId))), FinishReason.TOOL_CALLS,
                            "shared-provider-request", "tool_use", null);
                }
                String result = data(request, "shared-tool-call").toString();
                if (!result.contains(ownBody) || result.contains(otherBody))
                    throw new IllegalStateException("A tool result crossed job boundaries");
                return new Response("已按本作品正文完成分析", List.of(), FinishReason.FINAL,
                        "shared-provider-final", "end_turn", null);
            };
            try (RuntimeFixture scheduler = scheduler(dataSource, sharedIds)) {
                scheduler.start();
                String replyJobA = scheduler.submit(new Request(a.project(), a.chapter(), 2,
                        "check A " + a.chapter(), UUID.randomUUID().toString())).replyJobId();
                String replyJobB = scheduler.submit(new Request(b.project(), b.chapter(), 2,
                        "check B " + b.chapter(), UUID.randomUUID().toString())).replyJobId();
                await(() -> "SUCCEEDED".equals(status(dataSource, replyJobA))
                        && "SUCCEEDED".equals(status(dataSource, replyJobB)) && scheduler.runningThreads() == 0);
                QueryFixture query = new QueryFixture(dataSource);
                for (String replyJobId : List.of(replyJobA, replyJobB)) {
                    boolean firstReplyJob = replyJobId.equals(replyJobA);
                    String ownBody = firstReplyJob ? firstBody : secondBody;
                    String otherBody = firstReplyJob ? secondBody : firstBody;
                    String chapterId = firstReplyJob ? a.chapter() : b.chapter();
                    Map<String,Object> trace = query.trace(replyJobId);
                    List<?> calls = (List<?>) trace.get("modelCalls");
                    assertEquals(List.of("shared-provider-request", "shared-provider-final"), calls.stream()
                            .map(item -> ((Map<?,?>) item).get("providerRequestId")).toList());
                    assertEquals(((Map<?,?>) calls.getLast()).get("startedAt"),
                            query.detail(replyJobId).get("finalAnswerStartedAt"));
                    List<?> steps = (List<?>) trace.get("steps");
                    assertEquals(1, steps.size());
                    Map<?,?> step = (Map<?,?>) steps.getFirst();
                    assertEquals("shared-tool-call", step.get("toolCallId"));
                    assertTrue(step.get("result").toString().contains(ownBody));
                    assertFalse(step.get("result").toString().contains(otherBody));
                    List<?> sources = (List<?>) trace.get("sources");
                    assertEquals(1, sources.size());
                    assertEquals(chapterId, ((Map<?,?>) sources.getFirst()).get("chapterId"));
                }
            }
        });
    }

    @Test void oversizedChapterScopeFailsWithoutPartialSearchAndCanFallBackToRead() throws Exception {
        withDatabase(dataSource -> {
            Flyway.configure().dataSource(dataSource).load().migrate();
            Fixture fixture = fixture(dataSource, "over-thousand-chapters");
            try (Connection connection = dataSource.getConnection(); PreparedStatement chapters = connection.prepareStatement("""
                    INSERT INTO tb_chapter(project_id, chapter_order, title, content)
                    SELECT ?::uuid, n, 'chapter ' || n, '游泳' FROM generate_series(2, 1001) AS n
                    """); PreparedStatement project = connection.prepareStatement(
                    "UPDATE tb_project SET next_chapter_order = 1002 WHERE id = ?::uuid")) {
                chapters.setString(1, fixture.project());
                assertEquals(1000, chapters.executeUpdate());
                project.setString(1, fixture.project()); project.executeUpdate();
            }
            ModelGateway fallback = request -> {
                if (request.messages().size() == 1) return calls("scope-1",
                        tool("search", "search_chapters", Map.of("keyword", "游泳", "scope", "ALL_CHAPTERS")),
                        tool("read", "read_chapter", Map.of("chapterId", fixture.chapter())));
                ToolReply search = request.messages().getLast().replies().stream()
                        .filter(reply -> reply.callId().equals("search")).findFirst().orElseThrow();
                assertEquals(false, search.result().get("success"));
                assertEquals("SEARCH_SCOPE_TOO_LARGE", ((Map<?,?>) search.result().get("error")).get("code"));
                assertEquals("body", data(request, "read").get("content"));
                return new Response("字面搜索范围超过上限；已读取目标章，其他章节未核查。", List.of(),
                        FinishReason.FINAL, "scope-2", "end_turn", null);
            };
            try (RuntimeFixture scheduler = scheduler(dataSource, fallback)) {
                scheduler.start();
                String replyJobId = scheduler.submit(fixture.request("scope check")).replyJobId();
                await(() -> "SUCCEEDED".equals(status(dataSource, replyJobId)));
                Map<String,Object> detail = new QueryFixture(dataSource).detail(replyJobId);
                assertEquals(2, detail.get("toolCallCount"));
                List<?> steps = (List<?>) detail.get("steps");
                assertEquals("SEARCH_SCOPE_TOO_LARGE", ((Map<?,?>) steps.getFirst()).get("errorCode"));
                List<?> sources = (List<?>) detail.get("sources");
                assertEquals(1, sources.size());
                assertEquals("FULL_CHAPTER", ((Map<?,?>) sources.getFirst()).get("kind"));
                assertEquals(0, count(dataSource, "SELECT count(*) FROM tb_reply_job_chapter_view WHERE reply_job_id='" + replyJobId + "'"));
            }
        });
    }

    @Test void thousandLongChaptersCanBeSearchedWithoutPartialResultsOrTimeout() throws Exception {
        withDatabase(dataSource -> {
            Flyway.configure().dataSource(dataSource).load().migrate();
            Fixture fixture = fixture(dataSource, "thousand-long-chapters");
            try (Connection connection = dataSource.getConnection();
                 PreparedStatement chapters = connection.prepareStatement("""
                         INSERT INTO tb_chapter(project_id, chapter_order, title, content)
                         SELECT ?::uuid, n, 'chapter ' || n, repeat('甲', 5998)
                           FROM generate_series(2, 1000) AS n
                         """);
                 PreparedStatement revisions = connection.prepareStatement("""
                         INSERT INTO tb_chapter_revision(chapter_id, version, content, source)
                         SELECT id, version, content, 'CREATE' FROM tb_chapter
                          WHERE project_id = ?::uuid AND chapter_order >= 2
                         """);
                 PreparedStatement project = connection.prepareStatement(
                         "UPDATE tb_project SET next_chapter_order = 1001 WHERE id = ?::uuid")) {
                chapters.setString(1, fixture.project());
                assertEquals(999, chapters.executeUpdate());
                revisions.setString(1, fixture.project());
                assertEquals(999, revisions.executeUpdate());
                project.setString(1, fixture.project()); project.executeUpdate();
            }
            ModelGateway model = request -> {
                if (request.messages().size() == 1) return calls("pressure-1",
                        tool("search", "search_chapters", Map.of("keyword", "不存在", "scope", "ALL_CHAPTERS")),
                        tool("read", "read_chapter", Map.of("chapterId", fixture.chapter())));
                ToolReply search = request.messages().getLast().replies().stream()
                        .filter(reply -> reply.callId().equals("search")).findFirst().orElseThrow();
                assertEquals(true, search.result().get("success"));
                assertEquals(List.of(), ((Map<?,?>) search.result().get("data")).get("matches"));
                assertEquals(false, ((Map<?,?>) search.result().get("data")).get("hasMore"));
                return new Response("本次字面搜索未命中；目标章已完整读取。", List.of(), FinishReason.FINAL,
                        "pressure-2", "end_turn", null);
            };
            try (RuntimeFixture scheduler = scheduler(dataSource, model)) {
                scheduler.start();
                String replyJobId = scheduler.submit(fixture.request("large scope check")).replyJobId();
                await(() -> "SUCCEEDED".equals(status(dataSource, replyJobId)));
                assertEquals(1000, count(dataSource,
                        "SELECT count(*) FROM tb_reply_job_chapter_view WHERE reply_job_id='" + replyJobId + "'"));
                Map<String,Object> detail = new QueryFixture(dataSource).detail(replyJobId);
                assertEquals(2, detail.get("toolCallCount"));
                assertEquals(1, ((List<?>) detail.get("sources")).size());
                try (Connection connection = dataSource.getConnection(); Statement sql = connection.createStatement();
                     ResultSet rows = sql.executeQuery("SELECT EXTRACT(EPOCH FROM (finished_at - started_at)) * 1000 " +
                             "FROM tb_agent_step WHERE reply_job_id='" + replyJobId + "' AND tool_name='search_chapters'")) {
                    assertTrue(rows.next());
                    assertTrue(rows.getDouble(1) < 5_500, "Search step exceeded its five-second budget");
                }
            }
        });
    }

    @Test void cancellingAQueryBlockedInPostgresEndsTheReplyJobWithoutPartialEvidence() throws Exception {
        withDatabase(dataSource -> {
            Flyway.configure().dataSource(dataSource).load().migrate();
            Fixture fixture = fixture(dataSource, "blocked-search-cancel");
            CountDownLatch modelEntered = new CountDownLatch(1);
            CountDownLatch releaseModel = new CountDownLatch(1);
            ModelGateway model = request -> {
                modelEntered.countDown();
                try { assertTrue(releaseModel.await(10, TimeUnit.SECONDS)); }
                catch (InterruptedException e) { Thread.currentThread().interrupt(); throw new IllegalStateException(e); }
                return calls("blocked-search", tool("search", "search_settings", Map.of("keyword", "missing")));
            };
            try (RuntimeFixture scheduler = scheduler(dataSource, model);
                 Connection blocker = dataSource.getConnection(); Statement lock = blocker.createStatement()) {
                scheduler.start();
                String replyJobId = scheduler.submit(fixture.request("cancel blocked search")).replyJobId();
                assertTrue(modelEntered.await(5, TimeUnit.SECONDS));
                blocker.setAutoCommit(false);
                lock.execute("LOCK TABLE tb_setting IN ACCESS EXCLUSIVE MODE");
                releaseModel.countDown();
                await(() -> {
                    try { return count(dataSource, "SELECT count(*) FROM tb_agent_step WHERE reply_job_id='" + replyJobId +
                            "' AND status='STARTED'") == 1; }
                    catch (SQLException e) { throw new IllegalStateException(e); }
                });
                await(() -> {
                    try { return count(dataSource, "SELECT count(*) FROM pg_stat_activity WHERE wait_event_type='Lock' " +
                            "AND query LIKE '%SELECT s.id, s.type, s.title, s.content%'") > 0; }
                    catch (SQLException e) { throw new IllegalStateException(e); }
                });
                long cancelledAt = System.nanoTime();
                assertTrue(Set.of("RUNNING", "CANCELLED").contains(scheduler.cancel(fixture.project(), replyJobId).status()));
                boolean stoppedQuickly = false;
                while (System.nanoTime() - cancelledAt < TimeUnit.SECONDS.toNanos(2)) {
                    if ("CANCELLED".equals(status(dataSource, replyJobId)) && scheduler.runningThreads() == 0) {
                        stoppedQuickly = true; break;
                    }
                    Thread.sleep(20);
                }
                blocker.rollback();
                assertTrue(stoppedQuickly, "A cancelled database search should release its worker within two seconds");
                assertEquals(0, count(dataSource, "SELECT count(*) FROM tb_agent_context_item WHERE reply_job_id='" + replyJobId + "'"));
                assertEquals(0, count(dataSource, "SELECT count(*) FROM tb_reply_job_chapter_view WHERE reply_job_id='" + replyJobId + "'"));
                assertEquals(1, count(dataSource, "SELECT count(*) FROM tb_agent_step WHERE reply_job_id='" + replyJobId +
                        "' AND status='ABORTED'"));
            } finally { releaseModel.countDown(); }
        });
    }

    @Test void cancellingBlockedViewTransactionRespectsLockTimeout() throws Exception {
        withDatabase(dataSource -> {
            Flyway.configure().dataSource(dataSource).load().migrate();
            Fixture fixture = fixture(dataSource, "blocked-view-cancel");
            CountDownLatch modelEntered = new CountDownLatch(1);
            CountDownLatch releaseModel = new CountDownLatch(1);
            ModelGateway model = request -> {
                modelEntered.countDown();
                try { assertTrue(releaseModel.await(10, TimeUnit.SECONDS)); }
                catch (InterruptedException e) { Thread.currentThread().interrupt(); throw new IllegalStateException(e); }
                return calls("blocked-view", tool("search", "search_chapters",
                        Map.of("keyword", "body", "scope", "ALL_CHAPTERS")));
            };
            try (RuntimeFixture scheduler = scheduler(dataSource, model);
                 Connection blocker = dataSource.getConnection(); Statement lock = blocker.createStatement()) {
                scheduler.start();
                String replyJobId = scheduler.submit(fixture.request("cancel blocked view")).replyJobId();
                assertTrue(modelEntered.await(5, TimeUnit.SECONDS));
                blocker.setAutoCommit(false);
                lock.execute("LOCK TABLE tb_reply_job_chapter_view IN ACCESS EXCLUSIVE MODE");
                releaseModel.countDown();
                await(() -> {
                    try { return count(dataSource, "SELECT count(*) FROM pg_stat_activity WHERE wait_event_type='Lock' " +
                            "AND query LIKE '%SELECT chapter_id, version, view_id FROM tb_reply_job_chapter_view%'") > 0; }
                    catch (SQLException e) { throw new IllegalStateException(e); }
                });
                long cancelledAt = System.nanoTime();
                assertTrue(Set.of("RUNNING", "CANCELLED").contains(scheduler.cancel(fixture.project(), replyJobId).status()));
                boolean stoppedQuickly = false;
                while (System.nanoTime() - cancelledAt < TimeUnit.SECONDS.toNanos(2)) {
                    if ("CANCELLED".equals(status(dataSource, replyJobId)) && scheduler.runningThreads() == 0) {
                        stoppedQuickly = true; break;
                    }
                    Thread.sleep(20);
                }
                blocker.rollback();
                assertTrue(stoppedQuickly, "Cancellation must interrupt a blocked view write before waiting for its job lock");
                assertEquals(0, count(dataSource, "SELECT count(*) FROM tb_reply_job_chapter_view WHERE reply_job_id='" + replyJobId + "'"));
                assertEquals(0, count(dataSource, "SELECT count(*) FROM tb_agent_context_item WHERE reply_job_id='" + replyJobId + "'"));
                assertEquals(1, count(dataSource, "SELECT count(*) FROM tb_agent_step WHERE reply_job_id='" + replyJobId +
                        "' AND status='ABORTED'"));
            } finally { releaseModel.countDown(); }
        });
    }

    @Test void failedOrCancelledCandidateCannotBeAccepted() throws Exception {
        withDatabase(dataSource -> {
            CountDownLatch secondCallEntered = new CountDownLatch(1);
            CountDownLatch releaseSecondCall = new CountDownLatch(1);
            ModelGateway model = request -> {
                String instruction = request.messages().getFirst().content().stream()
                        .filter(TextPart.class::isInstance).map(TextPart.class::cast)
                        .findFirst().orElseThrow().text();
                String target = instruction.substring(instruction.lastIndexOf(' ') + 1);
                if (request.messages().size() == 1) return calls("candidate-first",
                        tool("read", "read_chapter", Map.of("chapterId", target)));
                if (request.messages().size() == 3) return calls("propose",tool("candidate", "propose_chapter_edit", Map.of(
                                "chapterId",target,"expectedVersion",1,"proposedContent", "replacement", "reason", "consistency")));
                if (instruction.contains("truncation"))
                    return new Response("", List.of(), FinishReason.TRUNCATED, "candidate-truncated", "max_tokens", null);
                secondCallEntered.countDown();
                long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
                while (releaseSecondCall.getCount() > 0 && System.nanoTime() < end) {
                    try { releaseSecondCall.await(100, TimeUnit.MILLISECONDS); }
                    catch (InterruptedException ignored) { /* Late provider response after cancellation. */ }
                }
                return new Response("analysis", List.of(), FinishReason.FINAL,
                        "candidate-late", "end_turn", null);
            };
            try (RuntimeFixture scheduler = scheduler(dataSource, model)) {
                scheduler.start();
                Fixture truncated = fixture(dataSource, "truncation");
                String failedReplyJob = scheduler.submit(truncated.request("truncation")).replyJobId();
                await(() -> "FAILED".equals(status(dataSource, failedReplyJob)));
                assertEquals("LIMIT_EXCEEDED", errorCode(dataSource, failedReplyJob));
                assertCandidateWasNotPublished(dataSource, truncated, failedReplyJob);

                Fixture cancelled = fixture(dataSource, "cancellation");
                String cancelledReplyJob = scheduler.submit(cancelled.request("cancellation")).replyJobId();
                assertTrue(secondCallEntered.await(5, TimeUnit.SECONDS));
                assertEquals("RUNNING", scheduler.cancel(cancelled.project(), cancelledReplyJob).status());
                releaseSecondCall.countDown();
                await(() -> "CANCELLED".equals(status(dataSource, cancelledReplyJob))
                        && scheduler.runningThreads() == 0);
                assertCandidateWasNotPublished(dataSource, cancelled, cancelledReplyJob);
                assertEquals(0, count(dataSource, "SELECT count(*) FROM tb_edit_proposal"));
            } finally { releaseSecondCall.countDown(); }
        });
    }

    private static void assertCandidateWasNotPublished(PGSimpleDataSource dataSource, Fixture fixture, String replyJobId)
            throws SQLException {
        Map<String,Object> detail = new QueryFixture(dataSource).detail(replyJobId);
        assertNull(detail.get("proposalId"));
        assertTrue(((List<?>) detail.get("steps")).stream().anyMatch(item -> {
            Map<?,?> step = (Map<?,?>) item;
            return "propose_chapter_edit".equals(step.get("toolName")) && "SUCCEEDED".equals(step.get("status"));
        }));
        assertEquals("body", new ContentFixture(dataSource).chapter(fixture.chapter()).get("content"));
        assertEquals(1, new ContentFixture(dataSource).chapter(fixture.chapter()).get("version"));
        BusinessException missing = assertThrows(
                BusinessException.class,
                () -> TestServices.proposals(dataSource).accept(replyJobId));
        assertEquals("RESOURCE_NOT_FOUND", missing.code());
    }

    private static Response responseFor(ModelGateway.Request request) {
        if (request.messages().size() == 1) {
            String chapter = request.messages().getFirst().content().stream()
                    .filter(TextPart.class::isInstance).map(TextPart.class::cast).findFirst()
                    .map(TextPart::text).orElseThrow();
            // The test instruction carries its target chapter ID as a suffix.
            String id = chapter.substring(chapter.lastIndexOf(' ') + 1);
            return new Response("", List.of(new ToolCall("read", "read_chapter",
                    JsonMapper.builder().build().createObjectNode().put("chapterId", id))),
                    FinishReason.TOOL_CALLS, "script-1", "tool_use", null);
        }
        return new Response("分析完成", List.of(), FinishReason.FINAL, "script-2", "end_turn", null);
    }

    private static RuntimeFixture scheduler(PGSimpleDataSource source, ModelGateway model) {
        return new RuntimeFixture(source, model, Clock.systemUTC(), "system", "scripted", 100,
                "0123456789abcdef0123456789abcdef".getBytes());
    }
    private static DataSource failConnectionsWhen(PGSimpleDataSource source, AtomicBoolean unavailable) {
        return new DataSource() {
            private void check() throws SQLException {
                if (unavailable.get()) throw new SQLException("Simulated database outage");
            }
            public Connection getConnection() throws SQLException { check(); return source.getConnection(); }
            public Connection getConnection(String user, String password) throws SQLException {
                check(); return source.getConnection(user, password);
            }
            public PrintWriter getLogWriter() throws SQLException { return source.getLogWriter(); }
            public void setLogWriter(PrintWriter writer) throws SQLException { source.setLogWriter(writer); }
            public void setLoginTimeout(int seconds) throws SQLException { source.setLoginTimeout(seconds); }
            public int getLoginTimeout() throws SQLException { return source.getLoginTimeout(); }
            public Logger getParentLogger() { return source.getParentLogger(); }
            public <T> T unwrap(Class<T> type) throws SQLException { return source.unwrap(type); }
            public boolean isWrapperFor(Class<?> type) throws SQLException { return source.isWrapperFor(type); }
        };
    }
    private static void failAgentEventInsert(PGSimpleDataSource source, String eventType) throws SQLException {
        try (Connection connection = source.getConnection(); Statement sql = connection.createStatement()) {
            sql.execute("""
                    CREATE FUNCTION fail_selected_agent_event() RETURNS trigger LANGUAGE plpgsql AS $$
                    BEGIN
                      IF NEW.type = '%s' THEN
                        RAISE EXCEPTION 'Injected event insert failure';
                      END IF;
                      RETURN NEW;
                    END
                    $$
                    """.formatted(eventType));
            sql.execute("""
                    CREATE TRIGGER fail_selected_agent_event BEFORE INSERT ON tb_agent_event
                    FOR EACH ROW EXECUTE FUNCTION fail_selected_agent_event()
                    """);
        }
    }
    private record Fixture(String project, String chapter) {
        Request request(String label) {
            return new Request(project, chapter, 1,
                    label + " " + chapter, UUID.randomUUID().toString());
        }
    }
    private static Fixture fixture(PGSimpleDataSource source, String name) throws SQLException {
        String project = UUID.randomUUID().toString(), chapter = UUID.randomUUID().toString();
        try (Connection connection = source.getConnection(); Statement sql = connection.createStatement()) {
            sql.execute("INSERT INTO tb_project(id, name, next_chapter_order) VALUES ('" + project
                    + "','" + name + "',2)");
            sql.execute("INSERT INTO tb_chapter(id, project_id, chapter_order, title, content) VALUES " +
                    "('" + chapter + "','" + project + "',1,'chapter','body')");
            sql.execute("INSERT INTO tb_chapter_revision(chapter_id, version, content, source) VALUES " +
                    "('" + chapter + "',1,'body','CREATE')");
        }
        return new Fixture(project, chapter);
    }
    private static int count(PGSimpleDataSource source, String sql) throws SQLException {
        try (Connection connection = source.getConnection(); Statement statement = connection.createStatement();
             ResultSet rows = statement.executeQuery(sql)) { rows.next(); return rows.getInt(1); }
    }
    private static String status(PGSimpleDataSource source, String replyJobId) {
        try (Connection connection = source.getConnection(); Statement statement = connection.createStatement();
             ResultSet rows = statement.executeQuery("SELECT status FROM tb_conversation_reply_job WHERE id='" + replyJobId + "'")) {
            return rows.next() ? rows.getString(1) : "MISSING";
        } catch (SQLException e) { throw new IllegalStateException(e); }
    }
    private static String errorCode(PGSimpleDataSource source, String replyJobId) {
        try (Connection connection = source.getConnection(); Statement statement = connection.createStatement();
             ResultSet rows = statement.executeQuery("SELECT error_code FROM tb_conversation_reply_job WHERE id='" + replyJobId + "'")) {
            return rows.next() ? rows.getString(1) : null;
        } catch (SQLException e) { throw new IllegalStateException(e); }
    }
    private static void await(java.util.function.BooleanSupplier condition) throws InterruptedException {
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(8);
        while (System.nanoTime() < end) {
            if (condition.getAsBoolean()) return;
            Thread.sleep(20);
        }
        fail("Timed out waiting for job state");
    }
    private interface DatabaseWork { void run(PGSimpleDataSource source) throws Exception; }
    private static void withDatabase(DatabaseWork work) throws Exception {
        String baseUrl = System.getenv("MOJIE_TEST_JDBC_URL");
        assumeTrue(baseUrl != null && !baseUrl.isBlank());
        String user = System.getenv().getOrDefault("MOJIE_TEST_DB_USER", "postgres");
        String password = System.getenv().getOrDefault("MOJIE_TEST_DB_PASSWORD", "");
        String schema = "mojie_it_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        try (Connection admin = DriverManager.getConnection(baseUrl, user, password);
             Statement sql = admin.createStatement()) { sql.execute("CREATE SCHEMA " + schema); }
        try {
            PGSimpleDataSource source = new PGSimpleDataSource();
            source.setURL(baseUrl + (baseUrl.contains("?") ? "&" : "?") + "currentSchema=" + schema);
            source.setUser(user); source.setPassword(password);
            work.run(source);
        } finally {
            try (Connection admin = DriverManager.getConnection(baseUrl, user, password);
                 Statement sql = admin.createStatement()) { sql.execute("DROP SCHEMA " + schema + " CASCADE"); }
        }
    }
}
