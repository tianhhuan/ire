package com.refiner;

import com.refiner.model.*;
import com.refiner.store.*;
import com.refiner.transport.AgentTransport.Review;
import com.refiner.verticle.*;
import io.vertx.core.*;
import io.vertx.core.buffer.Buffer;
import io.vertx.core.http.*;
import io.vertx.core.json.*;
import io.vertx.ext.web.client.*;
import io.vertx.junit5.VertxExtension;
import io.vertx.junit5.VertxTestContext;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Path;
import java.util.*;
import static com.refiner.MockAgentTransport.Scenario.*;
import static com.refiner.model.AgentRole.*;
import static org.junit.jupiter.api.Assertions.*;

@ExtendWith(VertxExtension.class)
@Timeout(15)
class EngineTest {
    @TempDir Path dir;
    private static final String ROOT = "/api/v1/sessions";
    private static final String HOST = "127.0.0.1";
    private MockAgentTransport mock;
    private WebClient client;
    private int port;
    private String path;
    private String events;
    private HttpClientResponse stream;
    private Future<Buffer> frames;
    private final Promise<Void> paused = Promise.promise();
    private String config = "{}";

    @FunctionalInterface interface Check { void verify(RefinementSession s) throws Exception; }

    private void run(Vertx v, VertxTestContext tc, MockAgentTransport.Scenario mode, Check check) {
        mock = new MockAgentTransport(mode);
        var store = new FileSessionStore(v.fileSystem(), dir.toString());
        var api = new HttpApiVerticle(store, 0);
        var virtual = new DeploymentOptions().setThreadingModel(ThreadingModel.VIRTUAL_THREAD);
        v.deployVerticle(new RefinementVerticle(store, mock), virtual)
                .compose(id -> v.deployVerticle(api))
                .compose(id -> v.deployVerticle(new VerticleBase() {
                    @Override public Future<?> start() {
                        context.runOnContext(ignore -> {
                            try {
                                client = WebClient.create(v);
                                port = api.actualPort();
                                var created = client.post(port, HOST, ROOT).sendJsonObject(new JsonObject()
                                        .put("rawIdea", "试点").put("config", new JsonObject(config))).await();
                                assertEquals(202, created.statusCode());
                                assertEquals("INIT", created.bodyAsJsonObject().getString("status"));
                                String id = created.bodyAsJsonObject().getString("sessionId");
                                path = ROOT + "/" + id;
                                var listener = v.eventBus().<String>localConsumer("refiner.events." + id, m -> {
                                    if (m.body().contains("HUMAN_INPUT_REQUIRED")) paused.tryComplete();
                                });
                                listener.completion().await();
                                stream = v.createHttpClient().request(HttpMethod.GET, port, HOST, path + "/events")
                                        .compose(HttpClientRequest::send).await();
                                assertEquals(200, stream.statusCode());
                                frames = stream.body();
                                mock.draftReady.complete();
                                if (mode == STALL || mode == TRADEOFF) paused.future().await();
                                else events = frames.await().toString();
                                check.verify(get());
                                listener.unregister().await();
                                client.close();
                                tc.completeNow();
                            } catch (Throwable e) { tc.failNow(e); }
                        });
                        return Future.succeededFuture();
                    }
                }, virtual)).onFailure(tc::failNow);
    }

    private RefinementSession get() throws Exception {
        var response = client.get(port, HOST, path).send().await();
        assertEquals(200, response.statusCode());
        return Json.MAPPER.readValue(response.bodyAsString(), RefinementSession.class);
    }

    private Future<HttpResponse<Buffer>> resume(boolean finish) {
        return client.post(port, HOST, path + "/resume").sendJsonObject(new JsonObject()
                .put("newConstraints", new JsonArray().add("预算一万")).put("finalizeNow", finish));
    }

    @Test void historyOrderAndTitleFallback(Vertx v, VertxTestContext tc) throws Exception {
        var store = new FileSessionStore(v.fileSystem(), dir.toString());
        var older = RefinementSession.create("早期会话", List.of(), EngineConfig.DEFAULT);
        var newer = RefinementSession.create("想".repeat(39) + "💡省略", List.of(), EngineConfig.DEFAULT);
        // Set deterministic timestamps on the JUnit thread, independent of filesystem clock precision.
        for (var session : List.of(newer, older)) {
            var file = java.nio.file.Files.writeString(dir.resolve(session.id() + ".json"), Json.encode(session));
            java.nio.file.Files.setLastModifiedTime(file, java.nio.file.attribute.FileTime.fromMillis(
                    session == older ? 100000L : 200000L));
        }
        store.list().onFailure(tc::failNow).onSuccess(items -> tc.verify(() -> {
            assertEquals(List.of(newer.id(), older.id()), items.stream().map(SessionSummary::id).toList());
            assertEquals("想".repeat(39) + "💡", items.getFirst().title());
            assertEquals(0, items.getFirst().totalTokens());
            tc.completeNow();
        }));
    }

    @Test void converges(Vertx v, VertxTestContext tc) {
        run(v, tc, NORMAL, s -> {
            assertEquals(SessionStatus.FINALIZED, s.status());
            assertEquals("SEVERITY_CONVERGED", s.terminationReason());
            assertEquals(2, s.round());
            assertEquals(3, s.currentProposal().version());
            assertEquals(70, s.usage().total());
        });
    }

    @Test void tombstones(Vertx v, VertxTestContext tc) {
        run(v, tc, REJECTED, s -> {
            assertEquals("成本超限01", s.rejectedLedger().getFirst().rejectedClaim());
            var roles = new ArrayList<AgentRole>();
            for (var call : mock.calls) if (call.request() instanceof Review r && r.currentProposal().version() == 2) {
                assertEquals(s.rejectedLedger(), r.rejectedLedger());
                assertFalse(Json.encode(r).contains("history"));
                roles.add(call.role());
            }
            assertEquals(List.of(CRITIC, EXPANDER), roles);
        });
    }

    @Test void lowDiff(Vertx v, VertxTestContext tc) {
        run(v, tc, SMALL, s -> {
            assertEquals("LOW_DIFF", s.terminationReason());
            assertEquals(0, s.history().getFirst().diffRatio());
        });
    }

    @Test void oscillation(Vertx v, VertxTestContext tc) {
        run(v, tc, OSCILLATE, s -> {
            assertEquals("OSCILLATION", s.terminationReason());
            assertEquals(2, s.round());
        });
    }

    @Test void budget(Vertx v, VertxTestContext tc) {
        config = "{\"maxTotalTokens\":39}";
        run(v, tc, SMALL, s -> {
            assertEquals("TOKEN_LIMIT", s.terminationReason());
            assertEquals(40, s.usage().total());
        });
    }

    @Test void resumeStalemate(Vertx v, VertxTestContext tc) {
        run(v, tc, STALL, s -> {
            assertEquals(SessionStatus.AWAITING_HUMAN, s.status());
            assertEquals("REPEATED_DEFER", s.terminationReason());
            assertEquals(2, s.round());
            var a = resume(false);
            var b = resume(false);
            assertEquals(Set.of(202, 409), Set.of(a.await().statusCode(), b.await().statusCode()));
            assertTrue(frames.await().toString().contains("event: HUMAN_INPUT_REQUIRED"));
            var end = get();
            assertEquals(SessionStatus.FINALIZED, end.status());
            assertEquals("MAX_ROUNDS", end.terminationReason());
            assertEquals(List.of("预算一万"), end.humanConstraints());
            assertTrue(mock.calls.stream().anyMatch(c -> c.request() instanceof Review r && r.currentProposal().version() == 3
                    && r.humanConstraints().equals(end.humanConstraints())));
        });
    }

    @Test void retryAndDegrade(Vertx v, VertxTestContext tc) {
        run(v, tc, INVALID, s -> {
            assertEquals(SessionStatus.FINALIZED, s.status());
            assertEquals(70, s.usage().total());
            assertEquals(3, mock.calls.stream().filter(c -> c.role() == CRITIC).count());
            assertEquals(3, mock.calls.stream().filter(c -> c.correction() != null && !c.correction().isBlank()).count());
            assertTrue(s.history().getFirst().reviews().isEmpty());
        });
    }

    @Test void httpAndSse(Vertx v, VertxTestContext tc) {
        run(v, tc, NORMAL, s -> {
            var home = client.get(port, HOST, "/").send().await();
            assertEquals(200, home.statusCode());
            assertTrue(home.getHeader("Content-Type").contains("text/html"));
            assertTrue(home.bodyAsString().contains("<html"));
            for (String asset : List.of("/style.css", "/app.js")) {
                assertEquals(200, client.get(port, HOST, asset).send().await().statusCode());
            }
            var index = client.get(port, HOST, ROOT).send().await();
            assertEquals(200, index.statusCode());
            assertEquals(1, index.bodyAsJsonArray().size());
            var summary = index.bodyAsJsonArray().getJsonObject(0);
            assertEquals(s.id(), summary.getString("id"));
            assertEquals(s.currentProposal().title(), summary.getString("title"));
            assertEquals(s.status().name(), summary.getString("status"));
            assertEquals(s.round(), summary.getInteger("round"));
            assertEquals(s.usage().total(), summary.getLong("totalTokens"));
            assertEquals(s.terminationReason(), summary.getString("terminationReason"));
            assertTrue(summary.getLong("updatedAt") > 0);
            assertFalse(summary.containsKey("history"));
            assertEquals("text/event-stream; charset=utf-8", stream.getHeader("Content-Type"));
            assertEquals("no-cache", stream.getHeader("Cache-Control"));
            int pos = -1;
            for (String name : List.of("STAGE_CHANGED", "REVIEWS_READY", "ROUND_SYNTHESIZED", "SESSION_FINALIZED")) {
                int next = events.indexOf("event: " + name + "\ndata: ");
                assertTrue(next > pos, events);
                pos = next;
            }
            assertTrue(events.endsWith("\n\n"));
            assertEquals(409, resume(false).await().statusCode());
            assertEquals(404, client.get(port, HOST, ROOT + "/unknown").send().await().statusCode());
            assertEquals(400, client.post(port, HOST, ROOT).sendJsonObject(new JsonObject()).await().statusCode());
        });
    }

    @Test void humanFinal(Vertx v, VertxTestContext tc) {
        run(v, tc, TRADEOFF, s -> {
            assertEquals("VALUE_TRADEOFF", s.terminationReason());
            assertEquals(202, resume(true).await().statusCode());
            assertTrue(frames.await().toString().contains("event: SESSION_FINALIZED"));
            assertEquals("HUMAN_FINALIZED", get().terminationReason());
            assertEquals(4, mock.calls.size());
        });
    }

    @Test void proposerAborts(Vertx v, VertxTestContext tc) {
        run(v, tc, FATAL, s -> {
            assertEquals(SessionStatus.ABORTED, s.status());
            assertEquals(30, s.usage().total());
            assertTrue(events.contains("event: SESSION_FAILED"));
        });
    }

    @Test void missingDecisionsAbort(Vertx v, VertxTestContext tc) {
        run(v, tc, BAD_DECISIONS, s -> {
            assertEquals(SessionStatus.ABORTED, s.status());
            assertTrue(s.terminationReason().contains("missing decisions"));
            assertEquals(60, s.usage().total());
        });
    }
}
