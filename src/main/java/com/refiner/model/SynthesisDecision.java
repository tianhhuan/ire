package com.refiner.model;

public record SynthesisDecision(
        String reviewId,
        Verdict verdict,
        String rationale) {
}
