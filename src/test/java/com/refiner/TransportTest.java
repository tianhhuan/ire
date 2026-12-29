package com.refiner;

import com.refiner.config.ModelProfile;
import com.refiner.model.*;
import com.refiner.transport.*;
import io.vertx.core.Vertx;
import io.vertx.core.json.*;
import io.vertx.junit5.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import java.util.*;
import java.util.concurrent.CopyOnWriteArrayList;
import static org.junit.jupiter.api.Assertions.*;

@ExtendWith(VertxExtension.class)
class TransportTest {
    @Test void retriesGatewayFailureAndReadsStream(Vertx vertx, VertxTestContext tc) {
        var calls = new java.util.concurrent.atomic.AtomicInteger();
        vertx.createHttpServer().requestHandler(req -> req.body().onSuccess(body -> {
            if (!body.toJsonObject().getBoolean("stream", false)) { req.response().setStatusCode(400).end(); return; }
            if (calls.incrementAndGet() == 1) { req.response().setStatusCode(502).end(); return; }
            req.response().putHeader("Content-Type", "text/event-stream").end("""
                    : ping

                    data: {"choices":[{"delta":{"content":"你"}}],"usage":null}

                    data: {"choices":[{"delta":{"content":"好"}}]}

                    data: {"choices":[],"usage":{"prompt_tokens":100,"completion_tokens":20}}

                    data: [DONE]

                    """);
        })).listen(0, "127.0.0.1").onSuccess(server -> {
            var profile = new ModelProfile("http://127.0.0.1:" + server.actualPort() + "/v1/chat/completions",
                    "local", "draft-model", 3000, true);
            try {
                var transport = new VertxWebClientTransport(vertx, Map.of(AgentRole.PROPOSER, profile));
                transport.send(AgentRole.PROPOSER, new AgentTransport.Draft("idea", List.of()), null)
                        .onFailure(tc::failNow).onSuccess(reply -> tc.verify(() -> {
                            transport.close();
                            assertEquals(2, calls.get());
                            assertEquals("你好", reply.content());
                            assertEquals(120, reply.usage().total());
                            tc.completeNow();
                        }));
            } catch (Exception e) { tc.failNow(e); }
        }).onFailure(tc::failNow);
    }

    @Test void gatewayErrorsExposeStatusWithoutBody(Vertx vertx, VertxTestContext tc) {
        vertx.createHttpServer().requestHandler(req -> req.response().setStatusCode(401).end("private details"))
                .listen(0, "127.0.0.1").onSuccess(server -> {
                    var profile = new ModelProfile("http://127.0.0.1:" + server.actualPort() + "/v1/chat/completions",
                            "local", "draft-model", 3000);
                    try {
                        var transport = new VertxWebClientTransport(vertx, Map.of(AgentRole.PROPOSER, profile));
                        new AgentClient(transport).call(AgentRole.PROPOSER, new AgentTransport.Draft("idea", List.of()))
                                .onFailure(tc::failNow).onSuccess(result -> tc.verify(() -> {
                                    transport.close();
                                    assertTrue(result.error().contains("HTTP 401"));
                                    assertFalse(result.error().contains("private details"));
                                    tc.completeNow();
                                }));
                    } catch (Exception e) { tc.failNow(e); }
                }).onFailure(tc::failNow);
    }

    @Test void forwardsConversationSessionHeader(Vertx vertx, VertxTestContext tc) {
        var sessionHeaders = new CopyOnWriteArrayList<String>();
        vertx.createHttpServer().requestHandler(req -> {
            sessionHeaders.add(req.getHeader("CommandCode-Session-Id"));
            req.response().putHeader("Content-Type", "application/json").end(new JsonObject()
                    .put("choices", new JsonArray().add(new JsonObject().put("message",
                            new JsonObject().put("content", "ok"))))
                    .encode());
        }).listen(0, "127.0.0.1").onSuccess(server -> {
            var profile = new ModelProfile("http://127.0.0.1:" + server.actualPort() + "/v1/chat/completions",
                    "local", "draft-model", 3000);
            try {
                var transport = new VertxWebClientTransport(vertx, Map.of(AgentRole.PROPOSER, profile));
                transport.send(AgentRole.PROPOSER, new AgentTransport.Draft("idea", List.of()), null, "session-123")
                        .onFailure(tc::failNow).onSuccess(reply -> tc.verify(() -> {
                            transport.close();
                            assertEquals("ok", reply.content());
                            assertEquals(List.of("session-123"), sessionHeaders);
                            tc.completeNow();
                        }));
            } catch (Exception e) { tc.failNow(e); }
        }).onFailure(tc::failNow);
    }

    @Test void openAiChatCompletions(Vertx vertx, VertxTestContext tc) {
        var requests = new CopyOnWriteArrayList<JsonObject>();
        var doc = new ProposalDoc(1, "标题", "要点", "用户", List.of("甲", "乙", "丙"), List.of("设计"),
                List.of("范围"), List.of(new RiskMitigation("风险", "措施")));
        vertx.createHttpServer().requestHandler(req -> req.body().onSuccess(body -> {
            if (!req.path().equals("/v1/chat/completions") || !"Bearer local".equals(req.getHeader("Authorization"))) {
                req.response().setStatusCode(401).end();
                return;
            }
            requests.add(body.toJsonObject());
            var message = new JsonObject().put("content", requests.size() == 1 ? "{}" : Json.encode(doc));
            req.response().end(new JsonObject().put("choices", new JsonArray().add(new JsonObject().put("message", message)))
                    .put("usage", new JsonObject().put("prompt_tokens", 12).put("completion_tokens", 5)).encode());
        })).listen(0, "127.0.0.1").onSuccess(server -> {
            var profile = new ModelProfile("http://127.0.0.1:" + server.actualPort() + "/v1/chat/completions", "local", "draft-model", 3000);
            try {
                var transport = new VertxWebClientTransport(vertx, Map.of(AgentRole.PROPOSER, profile));
                new AgentClient(transport).call(AgentRole.PROPOSER, new AgentTransport.Draft("idea", List.of()))
                        .onComplete(result -> {
                            transport.close();
                            tc.verify(() -> {
                                assertTrue(result.succeeded());
                                assertEquals(new JsonResponseValidator.Proposal(doc), result.result().output());
                                assertEquals(34, result.result().usage().total());
                                assertEquals(2, requests.size());
                                assertEquals("draft-model", requests.getFirst().getString("model"));
                                var messages = requests.getLast().getJsonArray("messages");
                                assertTrue(messages.getJsonObject(0).getString("content").contains("务实架构师"));
                                assertTrue(messages.getJsonObject(2).getString("content").contains("校验失败"));
                                tc.completeNow();
                            });
                        });
            } catch (Exception e) { tc.failNow(e); }
        }).onFailure(tc::failNow);
    }
}
