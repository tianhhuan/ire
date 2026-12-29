package com.refiner.verticle;

import com.fasterxml.jackson.databind.JsonNode;
import com.refiner.Json;
import com.refiner.auth.AuthMiddleware;
import com.refiner.auth.AuthService;
import com.refiner.model.*;
import com.refiner.store.SessionStore;
import io.vertx.core.*;
import io.vertx.core.eventbus.ReplyException;
import io.vertx.core.http.*;
import io.vertx.core.json.*;
import io.vertx.ext.web.*;
import io.vertx.ext.web.handler.BodyHandler;
import io.vertx.ext.web.handler.StaticHandler;
import java.util.*;
import static com.refiner.verticle.RefinementVerticle.*;

public final class HttpApiVerticle extends VerticleBase {
    private static final String ROOT = "/api/v1/sessions";
    private static final String AUTH_ROOT = "/api/v1/auth";
    private final SessionStore store;
    private final int port;
    private final AuthService auth;
    private HttpServer server;

    public HttpApiVerticle(SessionStore store, int port) {
        this(store, port, AuthService.disabled());
    }

    public HttpApiVerticle(SessionStore store, int port, String authToken, long authCookieTtlSeconds) {
        this(store, port, new AuthService(authToken, authCookieTtlSeconds));
    }

    public HttpApiVerticle(SessionStore store, int port, AuthService auth) {
        this.store = store;
        this.port = port;
        this.auth = auth;
    }

    public int actualPort() { return server.actualPort(); }

    @Override public Future<?> start() {
        Router router = Router.router(vertx);
        router.post().handler(BodyHandler.create().setHandleFileUploads(false).setBodyLimit(65536));
        var authHandler = new AuthMiddleware(auth);
        // Public authentication endpoints must be registered before the protected business routes.
        router.get(AUTH_ROOT + "/status").handler(authHandler::status);
        router.post(AUTH_ROOT + "/login").handler(authHandler::login);
        router.post(AUTH_ROOT + "/logout").handler(authHandler::logout);
        // Protect every session business route, including nested /events and /resume paths.
        router.route(ROOT).handler(authHandler);
        router.route(ROOT + "/*").handler(authHandler);
        router.get(ROOT).handler(ctx -> store.list().onSuccess(items -> reply(ctx, 200, items))
                .onFailure(e -> error(ctx, 500)));
        router.post(ROOT).handler(ctx -> submit(ctx, false));
        router.post(ROOT + "/:id/resume").handler(ctx -> submit(ctx, true));
        router.get(ROOT + "/:id").handler(ctx -> store.find(ctx.pathParam("id"))
                .onSuccess(result -> result.ifPresentOrElse(s -> reply(ctx, 200, s), () -> error(ctx, 404)))
                .onFailure(e -> error(ctx, 500)));
        router.get(ROOT + "/:id/events").handler(this::subscribe);
        router.route("/*").handler(StaticHandler.create("webroot"));
        server = vertx.createHttpServer().requestHandler(router);
        return server.listen(port);
    }

    private void submit(RoutingContext ctx, boolean resume) {
        try {
            JsonNode body = Json.MAPPER.readTree(ctx.body().asString());
            if (!body.isObject()) throw new IllegalArgumentException();
            if (resume) {
                var constraints = strings(body.path("newConstraints"));
                if (body.has("finalizeNow") && !body.get("finalizeNow").isBoolean()) throw new IllegalArgumentException();
                var command = new JsonObject().put("id", ctx.pathParam("id"))
                        .put("newConstraints", new JsonArray(constraints)).put("finalizeNow", body.path("finalizeNow").asBoolean());
                vertx.eventBus().<JsonObject>request(COMMAND, command)
                        .onSuccess(m -> reply(ctx, 202, m.body().getMap()))
                        .onFailure(e -> error(ctx, e instanceof ReplyException r && r.failureCode() > 0 ? r.failureCode() : 500));
                return;
            }
            String idea = body.path("rawIdea").textValue();
            if (idea == null || idea.isBlank()) throw new IllegalArgumentException();
            var config = (com.fasterxml.jackson.databind.node.ObjectNode) Json.MAPPER.valueToTree(EngineConfig.DEFAULT);
            if (body.has("config")) config.setAll((com.fasterxml.jackson.databind.node.ObjectNode) body.get("config"));
            var s = RefinementSession.create(idea, strings(body.path("humanConstraints")),
                    Json.MAPPER.treeToValue(config, EngineConfig.class));
            store.save(s).onSuccess(v -> {
                reply(ctx, 202, Map.of("sessionId", s.id(), "status", s.status()));
                vertx.eventBus().send(COMMAND, new JsonObject().put("id", s.id()));
            }).onFailure(e -> error(ctx, 500));
        } catch (Exception e) { error(ctx, 400); }
    }

    private List<String> strings(JsonNode node) {
        if (node.isMissingNode()) return List.of();
        if (!node.isArray()) throw new IllegalArgumentException();
        var result = new ArrayList<String>();
        for (var item : node) {
            if (!item.isTextual() || item.textValue().isBlank()) throw new IllegalArgumentException();
            result.add(item.textValue());
        }
        return List.copyOf(result);
    }

    private void reply(RoutingContext ctx, int status, Object value) {
        ctx.response().setStatusCode(status).putHeader("Content-Type", "application/json; charset=utf-8").end(Json.encode(value));
    }

    private void error(RoutingContext ctx, int status) { reply(ctx, status, Map.of("error", status)); }

    private void subscribe(RoutingContext ctx) {
        String id = ctx.pathParam("id");
        var response = ctx.response();
        var consumer = vertx.eventBus().<String>localConsumer(EVENTS + id);
        class Stream {
            long timer = -1;
            boolean closed;
            void close() {
                if (closed) return;
                closed = true;
                if (timer != -1) vertx.cancelTimer(timer);
                consumer.unregister();
            }
            void write(String text) {
                if (closed) return;
                if (response.writeQueueFull()) { close(); response.reset(); return; }
                response.write(text).onFailure(e -> close());
            }
            void push(String data) {
                var type = new JsonObject(data).getString("type");
                write("event: " + type + "\ndata: " + data + "\n\n");
                if (type.equals("SESSION_FINALIZED") || type.equals("SESSION_FAILED")) {
                    close();
                    response.end();
                }
            }
        }
        var stream = new Stream();
        response.closeHandler(v -> stream.close()).endHandler(v -> stream.close()).exceptionHandler(e -> stream.close());
        consumer.pause().handler(m -> stream.push(m.body()));
        consumer.completion().compose(v -> store.find(id)).onSuccess(result -> {
            if (stream.closed) return;
            if (result.isEmpty()) { stream.close(); error(ctx, 404); return; }
            response.setChunked(true).putHeader("Content-Type", "text/event-stream; charset=utf-8")
                    .putHeader("Cache-Control", "no-cache").putHeader("X-Accel-Buffering", "no");
            var s = result.get();
            var type = switch (s.status()) {
                case FINALIZED -> EventType.SESSION_FINALIZED;
                case ABORTED -> EventType.SESSION_FAILED;
                case AWAITING_HUMAN -> EventType.HUMAN_INPUT_REQUIRED;
                default -> EventType.STAGE_CHANGED;
            };
            Object payload = switch (type) {
                case HUMAN_INPUT_REQUIRED -> s.deferredItems();
                case SESSION_FAILED -> s.terminationReason();
                default -> s.currentProposal();
            };
            stream.push(Json.encode(new ProgressEvent(type, id, s.status(), s.round(), payload)));
            if (!stream.closed) {
                stream.timer = vertx.setPeriodic(15000, tick -> stream.write(": ping\n\n"));
                consumer.resume();
            }
        }).onFailure(e -> { stream.close(); error(ctx, 500); });
    }
}
