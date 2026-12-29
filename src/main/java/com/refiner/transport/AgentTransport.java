package com.refiner.transport;

import com.refiner.model.*;
import io.vertx.core.Future;
import java.util.List;

public interface AgentTransport {
    sealed interface Request permits Draft, Review, Synthesize {}
    record Draft(String rawIdea, List<String> humanConstraints) implements Request {}
    record Review(ProposalDoc currentProposal, List<String> humanConstraints,
                  List<TombstoneEntry> rejectedLedger) implements Request {}
    record Synthesize(ProposalDoc currentProposal, List<String> humanConstraints,
                      List<ReviewItem> reviews) implements Request {}
    record Reply(String content, TokenUsage usage) {}

    final class GatewayFailure extends RuntimeException {
        public GatewayFailure(int code) {
            super("LLM HTTP " + code + "：" + switch (code) {
                case 401, 403 -> "请检查模型密钥及访问权限";
                case 402 -> "请检查模型账户余额";
                case 404 -> "请检查模型名称与接口地址";
                case 429 -> "请求频率或配额达到上限";
                case 502, 503, 504, 524 -> "模型网关暂时不可用或响应超时";
                default -> "模型服务请求失败";
            });
        }
    }

    Future<Reply> send(AgentRole role, Request input, String correction);

    /**
     * Sends a request tagged with a stable conversation session ID.
     * Transports that do not need a session identifier can ignore it.
     */
    default Future<Reply> send(AgentRole role, Request input, String correction, String sessionId) {
        return send(role, input, correction);
    }
}
