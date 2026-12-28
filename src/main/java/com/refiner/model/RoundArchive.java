package com.refiner.model;

import java.util.List;

public record RoundArchive(
        int round,
        ProposalDoc proposalSnapshot,
        List<ReviewItem> reviews,
        List<SynthesisDecision> decisions,
        double diffRatio) {
    public RoundArchive {
        reviews = List.copyOf(reviews);
        decisions = List.copyOf(decisions);
    }
}
