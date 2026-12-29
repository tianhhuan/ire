package com.refiner.transport;

import com.refiner.model.*;
import com.refiner.transport.AgentTransport.Request;
import com.refiner.transport.JsonResponseValidator.*;
import io.vertx.core.Future;
import org.slf4j.*;
import java.util.List;

public final class AgentClient {
    private static final Logger LOG = LoggerFactory.getLogger(AgentClient.class);
    private final AgentTransport transport;
    private final JsonResponseValidator validator = new JsonResponseValidator();

    public record Result(Output output, TokenUsage usage, String error) {}

    public AgentClient(AgentTransport transport) { this.transport = transport; }

    public Future<Result> call(AgentRole role, Request request) {
        return call(role, request, null);
    }

    public Future<Result> call(AgentRole role, Request request, String sessionId) {
        return attempt(role, request, sessionId, new TokenUsage(0, 0), 0, null);
    }

    private Future<Result> attempt(AgentRole role, Request request, String sessionId,
                                   TokenUsage usage, int retries, String hint) {
        Future<AgentTransport.Reply> response;
        try { response = transport.send(role, request, hint, sessionId); }
        catch (RuntimeException e) { return failed(role, usage, "request setup failed"); }
        return response.compose(reply -> {
            var total = usage.plus(reply.usage());
            try {
                return Future.succeededFuture(new Result(validator.parse(role, request, reply.content()), total, null));
            } catch (Exception e) {
                String message = String.valueOf(e.getMessage());
                String detail = message.substring(0, Math.min(400, message.length()));
                if (retries < 2) return attempt(role, request, sessionId, total, retries + 1, detail);
                return failed(role, total, "invalid response: " + detail);
            }
        }, e -> failed(role, usage, e instanceof AgentTransport.GatewayFailure ? e.getMessage()
                : "transport failure: " + e.getClass().getSimpleName()));
    }

    private Future<Result> failed(AgentRole role, TokenUsage usage, String detail) {
        LOG.warn("{}: {}", role, detail);
        return switch (role) {
            case CRITIC, EXPANDER -> Future.succeededFuture(new Result(new Reviews(List.of()), usage, null));
            case PROPOSER, SYNTHESIZER -> Future.succeededFuture(new Result(null, usage, role + ": " + detail));
        };
    }
}
