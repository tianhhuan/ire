package com.refiner.model;

public record EngineConfig(
        int maxRounds,
        long maxTotalTokens,
        double minDiffRatio,
        double oscillationSimilarityThreshold) {
    public static final EngineConfig DEFAULT = new EngineConfig(3, 40000, 0.08, 0.92);

    public EngineConfig {
        if (maxRounds < 1 || maxRounds > 3 || maxTotalTokens < 1
                || !(0 <= minDiffRatio && minDiffRatio <= 1)
                || !(0 <= oscillationSimilarityThreshold && oscillationSimilarityThreshold <= 1)) {
            throw new IllegalArgumentException("invalid engine limits");
        }
    }
}
