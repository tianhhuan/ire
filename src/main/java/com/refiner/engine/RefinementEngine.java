package com.refiner.engine;

import com.refiner.model.*;
import com.refiner.store.SessionStore;
import com.refiner.transport.*;
import com.refiner.transport.AgentTransport.*;
import com.refiner.transport.JsonResponseValidator.*;
import io.vertx.core.Future;
import java.util.*;
import java.util.function.Consumer;
import java.util.stream.Collectors;
import static com.refiner.model.AgentRole.*;
import static com.refiner.model.EventType.*;
import static com.refiner.model.SessionStatus.*;

/** A single invocation owns one immutable blackboard at a time. Virtual threads only. */
public final class RefinementEngine {
    private final AgentClient agents;
    private final SessionStore store;
    private final Consumer<ProgressEvent> events;
    private final StructuralDiffCalculator diff = new StructuralDiffCalculator();
    private final GateEvaluator gates = new GateEvaluator(diff);

    public RefinementEngine(AgentTransport transport, SessionStore store, Consumer<ProgressEvent> events) {
        this.agents = new AgentClient(transport);
        this.store = store;
        this.events = events;
    }

    public void run(RefinementSession initial) {
        if (!Thread.currentThread().isVirtual()) throw new IllegalStateException("virtual thread required");
        var s = initial;
        List<ReviewItem> reviews = List.of();
        try {
            while (true) {
                // The command handler has already persisted the initial transition.
                if (s != initial) store.save(s).await();
                emit(s, STAGE_CHANGED, s.currentProposal());
                switch (s.status()) {
                    case INIT -> s = s.stage(DRAFTING, null);
                    case DRAFTING -> {
                        var result = agents.call(PROPOSER, new Draft(s.rawIdea(), s.humanConstraints()), s.id()).await();
                        s = result.error() == null
                                ? s.account(result.usage(), ((Proposal) result.output()).doc()).stage(CRITIQUING, null)
                                : s.account(result.usage(), null).stage(ABORTED, result.error());
                    }
                    case CRITIQUING -> {
                        var input = new Review(s.currentProposal(), s.humanConstraints(), s.rejectedLedger());
                        var critic = agents.call(CRITIC, input, s.id());
                        var expander = agents.call(EXPANDER, input, s.id());
                        Future.all(critic, expander).await();
                        var items = new ArrayList<>(((Reviews) critic.result().output()).items());
                        items.addAll(((Reviews) expander.result().output()).items());
                        reviews = List.copyOf(items);
                        s = s.account(critic.result().usage().plus(expander.result().usage()), s.currentProposal());
                        emit(s, REVIEWS_READY, reviews);
                        s = s.stage(SYNTHESIZING, null);
                    }
                    case SYNTHESIZING -> {
                        var input = new Synthesize(s.currentProposal(), s.humanConstraints(), reviews);
                        var result = agents.call(SYNTHESIZER, input, s.id()).await();
                        s = s.account(result.usage(), s.currentProposal());
                        if (result.error() != null) s = s.stage(ABORTED, result.error());
                        else s = archive(s, reviews, (Synthesis) result.output());
                    }
                    case GATE_CHECK -> {
                        emit(s, ROUND_SYNTHESIZED, s.history().getLast());
                        s = gates.evaluate(s);
                    }
                    case AWAITING_HUMAN -> { emit(s, HUMAN_INPUT_REQUIRED, s.deferredItems()); return; }
                    case FINALIZED -> { emit(s, SESSION_FINALIZED, s.currentProposal()); return; }
                    case ABORTED -> { emit(s, SESSION_FAILED, s.terminationReason()); return; }
                }
            }
        } catch (Exception e) {
            org.slf4j.LoggerFactory.getLogger(getClass()).error("Session {} failed", s.id(), e);
            s = s.stage(ABORTED, "ENGINE_ERROR: " + e.getClass().getSimpleName());
            try { store.save(s).await(); }
            finally { emit(s, SESSION_FAILED, s.terminationReason()); }
        }
    }

    private void emit(RefinementSession s, EventType type, Object payload) {
        events.accept(new ProgressEvent(type, s.id(), s.status(), s.round(), payload));
    }

    private RefinementSession archive(RefinementSession s, List<ReviewItem> items, Synthesis result) {
        var ledger = new ArrayList<>(s.rejectedLedger());
        var deferred = new ArrayList<ReviewItem>();
        var byId = items.stream().collect(Collectors.toMap(ReviewItem::id, r -> r));
        for (var decision : result.decisions()) {
            var r = byId.get(decision.reviewId());
            switch (decision.verdict()) {
                case ACCEPT -> { }
                case REJECT -> ledger.add(new TombstoneEntry(s.round(), r.targetField(), r.claim(), decision.rationale()));
                case DEFER -> deferred.add(r);
            }
        }
        var history = new ArrayList<>(s.history());
        history.add(new RoundArchive(s.round(), s.currentProposal(), items, result.decisions(),
                diff.diff(s.currentProposal(), result.nextProposal())));
        return new RefinementSession(s.id(), GATE_CHECK, s.rawIdea(), s.humanConstraints(), s.round(), s.config(),
                s.usage(), result.nextProposal(), history, ledger, deferred, null);
    }
}
