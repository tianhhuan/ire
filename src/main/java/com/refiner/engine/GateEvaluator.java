package com.refiner.engine;

import com.refiner.model.*;
import static com.refiner.model.SessionStatus.*;
import static com.refiner.model.Severity.*;
import static com.refiner.model.Verdict.*;
import java.util.*;
import java.util.stream.Collectors;

public record GateEvaluator(StructuralDiffCalculator diff) {
    public RefinementSession evaluate(RefinementSession s) {
        var cfg = s.config();
        if (s.round() >= cfg.maxRounds()) return s.stage(FINALIZED, "MAX_ROUNDS");
        if (s.usage().total() >= cfg.maxTotalTokens()) return s.stage(FINALIZED, "TOKEN_LIMIT");

        var last = s.history().getLast();
        var votes = last.decisions().stream().collect(Collectors.toMap(SynthesisDecision::reviewId, SynthesisDecision::verdict));
        var previous = s.round() >= 2 ? s.history().get(s.round() - 2) : null;
        if (previous != null) {
            var deferred = previous.decisions().stream().filter(d -> d.verdict() == DEFER)
                    .map(SynthesisDecision::reviewId).collect(Collectors.toSet());
            var fields = previous.reviews().stream().filter(r -> deferred.contains(r.id()))
                    .map(ReviewItem::targetField).collect(Collectors.toSet());
            if (s.deferredItems().stream().anyMatch(r -> fields.contains(r.targetField())))
                return s.stage(AWAITING_HUMAN, "REPEATED_DEFER");
        }
        if (s.deferredItems().stream().anyMatch(r -> r.severity() == P0 ||
                (r.severity() == P1 && r.category() == ReviewCategory.ALTERNATIVE_PATH)))
            return s.stage(AWAITING_HUMAN, "VALUE_TRADEOFF");

        if (last.reviews().stream().noneMatch(r -> r.severity() == P0)
                && last.reviews().stream().filter(r -> r.severity() == P1 && votes.get(r.id()) == ACCEPT).count() < 2)
            return s.stage(FINALIZED, "SEVERITY_CONVERGED");
        if (last.diffRatio() < cfg.minDiffRatio()) return s.stage(FINALIZED, "LOW_DIFF");
        if (previous != null && 1 - diff.diff(s.currentProposal(), previous.proposalSnapshot())
                >= cfg.oscillationSimilarityThreshold()) return s.stage(FINALIZED, "OSCILLATION");
        return s.stage(CRITIQUING, null);
    }
}
