package com.refiner;

import com.refiner.model.*;
import com.refiner.transport.AgentTransport;
import com.refiner.transport.JsonResponseValidator.Synthesis;
import io.vertx.core.*;
import java.util.*;
import java.util.concurrent.CopyOnWriteArrayList;
import static com.refiner.model.AgentRole.*;
import static com.refiner.model.Severity.*;
import static com.refiner.model.Verdict.*;

final class MockAgentTransport implements AgentTransport {
    enum Scenario { NORMAL, REJECTED, SMALL, OSCILLATE, STALL, INVALID, FATAL, TRADEOFF, BAD_DECISIONS }
    record Call(AgentRole role, Request request, String correction) {}
    final List<Call> calls = new CopyOnWriteArrayList<>();
    final Scenario scenario;
    final Promise<Void> draftReady = Promise.promise();
    private Promise<Reply> critic;
    private Reply pending;

    MockAgentTransport(Scenario scenario) { this.scenario = scenario; }

    private ProposalDoc doc(int version) {
        String design = switch (scenario) {
            case SMALL -> "original";
            case OSCILLATE -> version % 2 == 1 ? "original" : "alternative";
            default -> "design" + version;
        };
        return new ProposalDoc(version, "试点", "验证需求", "商户", List.of("有需求", "可接入", "能付费"),
                List.of(design), List.of("不扩区"), List.of(new RiskMitigation("成本", "限额")));
    }

    private ReviewItem item(int n, Severity level, String id) {
        return new ReviewItem("R" + n + "-CRITIC-" + id, CRITIC, ReviewCategory.COST_RISK, level,
                "solutionDesign", "成本超限" + id, "报价超出", "限制批次");
    }

    private List<ReviewItem> reviews(int n) {
        if (scenario == Scenario.TRADEOFF) return List.of(item(n, P0, "02"));
        if (scenario == Scenario.STALL && n < 3) return List.of(item(n, P0, "01"), item(n, P1, "02"));
        if (n == 1 || scenario == Scenario.OSCILLATE) return List.of(item(n, P0, "01"));
        return List.of();
    }

    public Future<Reply> send(AgentRole role, Request input, String correction) {
        calls.add(new Call(role, input, correction));
        String content = switch (input) {
            case Draft d -> scenario == Scenario.FATAL || (scenario == Scenario.INVALID && correction == null)
                    ? "{" : "```json\n" + Json.encode(doc(1)) + "\n```";
            case Review r -> role == EXPANDER ? "[]" : scenario == Scenario.INVALID ? "{oops" :
                    Json.encode(reviews(r.currentProposal().version()));
            case Synthesize s -> {
                var decisions = s.reviews().stream().map(r -> new SynthesisDecision(r.id(),
                        scenario == Scenario.REJECTED ? REJECT : r.id().endsWith("02") ? DEFER : ACCEPT, "依据")).toList();
                yield Json.encode(new Synthesis(scenario == Scenario.BAD_DECISIONS ? List.of() : decisions,
                        doc(s.currentProposal().version() + 1)));
            }
        };
        var reply = new Reply(content, new TokenUsage(8, 2));
        if (role == PROPOSER) return draftReady.future().map(reply);
        // A sequential implementation would deadlock: both reviewers must start before either completes.
        if (role == CRITIC && correction == null) {
            pending = reply;
            critic = Promise.promise();
            return critic.future();
        }
        if (role == EXPANDER) critic.complete(pending);
        return Future.succeededFuture(reply);
    }
}
