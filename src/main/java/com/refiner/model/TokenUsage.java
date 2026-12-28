package com.refiner.model;

public record TokenUsage(
        long promptTokens,
        long completionTokens) {
    public TokenUsage {
        if (promptTokens < 0 || completionTokens < 0) throw new IllegalArgumentException("negative usage");
    }

    public long total() { return Math.addExact(promptTokens, completionTokens); }

    public TokenUsage plus(TokenUsage other) {
        return new TokenUsage(Math.addExact(promptTokens, other.promptTokens),
                Math.addExact(completionTokens, other.completionTokens));
    }
}
