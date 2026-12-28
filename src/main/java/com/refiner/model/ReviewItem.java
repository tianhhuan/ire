package com.refiner.model;

public record ReviewItem(
        String id,
        AgentRole role,
        ReviewCategory category,
        Severity severity,
        String targetField,
        String claim,
        String reasoning,
        String suggestedChange) {
}
