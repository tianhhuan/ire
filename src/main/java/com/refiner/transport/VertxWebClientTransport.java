package com.refiner.transport;

import com.refiner.Json;
import com.refiner.config.ModelProfile;
import com.refiner.model.*;
import io.vertx.core.*;
import io.vertx.core.http.PoolOptions;
import io.vertx.core.json.*;
import io.vertx.ext.web.client.*;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.*;

public final class VertxWebClientTransport implements AgentTransport, AutoCloseable {
    private final Vertx vertx;
    private final WebClient client;
    private final Map<AgentRole, ModelProfile> profiles;
    private final Map<AgentRole, String> prompts = new EnumMap<>(AgentRole.class);

    // Constructed by Main before deployment, outside event loops.
    public VertxWebClientTransport(Vertx vertx, Map<AgentRole, ModelProfile> profiles) throws IOException {
        this.vertx = vertx;
        this.profiles = profiles;
        for (var role : AgentRole.values()) {
            String path = "/prompts/" + role.name().toLowerCase(Locale.ROOT) + ".txt";
            try (var stream = Objects.requireNonNull(getClass().getResourceAsStream(path), path)) {
                prompts.put(role, new String(stream.readAllBytes(), StandardCharsets.UTF_8));
            }
        }
        client = WebClient.create(vertx, new WebClientOptions().setKeepAlive(true).setFollowRedirects(false),
                new PoolOptions().setHttp1MaxSize(16).setMaxWaitQueueSize(128));
    }

    @Override
    public Future<Reply> send(AgentRole role, Request input, String correction) {
        return send(role, input, correction, null);
    }

    @Override
    public Future<Reply> send(AgentRole role, Request input, String correction, String sessionId) {
        var profile = profiles.get(role);
        var messages = new JsonArray()
                .add(new JsonObject().put("role", "system").put("content", prompts.get(role)))
                .add(new JsonObject().put("role", "user").put("content", Json.encode(input)));
        if (correction != null) messages.add(new JsonObject().put("role", "user")
                .put("content", "上次响应校验失败，请重新生成完整 JSON：" + correction));
        var payload = new JsonObject().put("model", profile.model()).put("messages", messages);
        if (profile.stream()) payload.put("stream", true).put("stream_options", new JsonObject().put("include_usage", true));
        return post(profile, payload, sessionId, 0);
    }

    private Future<Reply> post(ModelProfile profile, JsonObject payload, String sessionId, int retries) {
        var request = client.postAbs(profile.endpoint()).timeout(profile.timeoutMs());
        if (!profile.apiKey().isBlank()) request.bearerTokenAuthentication(profile.apiKey());
        if (sessionId != null && !sessionId.isBlank()) request.putHeader("CommandCode-Session-Id", sessionId);
        return request.sendJsonObject(payload).compose(response -> {
            int status = response.statusCode();
            if (retries < 2 && (status == 502 || status == 503 || status == 504)) {
                return vertx.timer(1000L << retries).compose(v -> post(profile, payload, sessionId, retries + 1));
            }
            if (status != 200) return Future.failedFuture(new GatewayFailure(status));
            String content = response.bodyAsString();
            return Future.succeededFuture(decode(content == null ? "" : content.strip()));
        });
    }

    // WebClient buffers each full response; only validated agent results reach the blackboard.
    private Reply decode(String content) {
        var tokens = new TokenUsage(0, 0);
        try {
            if (content.startsWith("{")) {
                var body = new JsonObject(content);
                tokens = usage(body, tokens);
                return new Reply(body.getJsonArray("choices").getJsonObject(0)
                        .getJsonObject("message").getString("content"), tokens);
            }
            var message = new StringBuilder();
            for (String line : (Iterable<String>) content.lines()::iterator) {
                if (!line.startsWith("data:")) continue;
                String value = line.substring(5).strip();
                if (value.equals("[DONE]")) return new Reply(message.toString(), tokens);
                if (value.isEmpty()) continue;
                var chunk = new JsonObject(value);
                if (chunk.containsKey("error")) break;
                tokens = usage(chunk, tokens);
                var choices = chunk.getJsonArray("choices");
                if (choices == null || choices.isEmpty()) continue;
                var delta = choices.getJsonObject(0).getJsonObject("delta");
                if (delta != null && delta.getString("content") != null) message.append(delta.getString("content"));
            }
        } catch (RuntimeException malformed) {
            // Malformed or truncated responses take the same bounded correction path as invalid JSON.
        }
        return new Reply(null, tokens);
    }

    private TokenUsage usage(JsonObject body, TokenUsage previous) {
        var usage = body.getJsonObject("usage");
        return usage == null ? previous : new TokenUsage(usage.getLong("prompt_tokens", 0L),
                usage.getLong("completion_tokens", 0L));
    }

    public void close() { client.close(); }
}
