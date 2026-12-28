package com.refiner.verticle;

import com.refiner.Json;
import com.refiner.engine.RefinementEngine;
import com.refiner.model.*;
import com.refiner.store.SessionStore;
import com.refiner.transport.AgentTransport;
import io.vertx.core.*;
import io.vertx.core.eventbus.Message;
import io.vertx.core.json.JsonObject;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

public final class RefinementVerticle extends VerticleBase {
    static final String COMMAND = "refiner.command";
    static final String EVENTS = "refiner.events.";
    private final SessionStore store;
    private final AgentTransport transport;
    private final Set<String> claiming = ConcurrentHashMap.newKeySet();
    private RefinementEngine engine;

    public RefinementVerticle(SessionStore store, AgentTransport transport) {
        this.store = store;
        this.transport = transport;
    }

    @Override public Future<?> start() {
        engine = new RefinementEngine(transport, store, event -> vertx.eventBus().publish(
                EVENTS + event.sessionId(), Json.encode(event)));
        return vertx.eventBus().<JsonObject>localConsumer(COMMAND, this::handle).completion();
    }

    private void handle(Message<JsonObject> message) {
        var cmd = message.body();
        String id = cmd.getString("id");
        boolean resume = cmd.containsKey("newConstraints");
        if (!claiming.add(id)) { message.fail(409, "command in progress"); return; }
        RefinementSession next;
        try {
            var s = store.find(id).await().orElse(null);
            if (s == null) { message.fail(404, "session not found"); return; }
            if (s.status() != (resume ? SessionStatus.AWAITING_HUMAN : SessionStatus.INIT)) {
                message.fail(409, "invalid session status");
                return;
            }
            next = resume ? s.resume(cmd.getJsonArray("newConstraints").stream().map(String.class::cast).toList(),
                    cmd.getBoolean("finalizeNow")) : s.stage(SessionStatus.DRAFTING, null);
            store.save(next).await();
            if (resume) message.reply(new JsonObject().put("sessionId", id).put("status", next.status().name()));
        } catch (Exception e) {
            message.fail(500, "snapshot failure");
            return;
        } finally {
            claiming.remove(id);
        }
        engine.run(next);
    }
}
