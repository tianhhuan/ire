package com.refiner.model;

import java.util.List;

public record RefinementSession(
        String id,
        SessionStatus status,
        String rawIdea,
        List<String> humanConstraints,
        int round,
        EngineConfig config,
        TokenUsage usage,
        ProposalDoc currentProposal,
        List<RoundArchive> history,
        List<TombstoneEntry> rejectedLedger,
        List<ReviewItem> deferredItems,
        String terminationReason) {
    public RefinementSession {
        humanConstraints = List.copyOf(humanConstraints);
        history = List.copyOf(history);
        rejectedLedger = List.copyOf(rejectedLedger);
        deferredItems = List.copyOf(deferredItems);
    }

    public static RefinementSession create(String idea, List<String> constraints, EngineConfig config) {
        return new RefinementSession(java.util.UUID.randomUUID().toString(), SessionStatus.INIT,
                idea, constraints, 0, config, new TokenUsage(0, 0), null, List.of(), List.of(), List.of(), null);
    }

    public RefinementSession stage(SessionStatus next, String reason) {
        return new RefinementSession(id, next, rawIdea, humanConstraints,
                next == SessionStatus.CRITIQUING ? history.size() + 1 : round,
                config, usage, currentProposal, history, rejectedLedger, deferredItems, reason);
    }

    public RefinementSession account(TokenUsage delta, ProposalDoc proposal) {
        return new RefinementSession(id, status, rawIdea, humanConstraints, round, config,
                usage.plus(delta), proposal, history, rejectedLedger, deferredItems, terminationReason);
    }

    public RefinementSession resume(List<String> additions, boolean finish) {
        var constraints = new java.util.ArrayList<>(humanConstraints);
        constraints.addAll(additions);
        return new RefinementSession(id, finish ? SessionStatus.FINALIZED : SessionStatus.CRITIQUING,
                rawIdea, constraints, finish ? round : round + 1, config, usage, currentProposal,
                history, rejectedLedger, List.of(), finish ? "HUMAN_FINALIZED" : null);
    }
}
