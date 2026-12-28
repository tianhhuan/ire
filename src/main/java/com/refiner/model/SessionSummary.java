package com.refiner.model;

public record SessionSummary(String id, String title, SessionStatus status, int round,
                             long totalTokens, String terminationReason, long updatedAt) {
    public static SessionSummary from(RefinementSession s, long updatedAt) {
        String title = s.currentProposal() == null ? null : s.currentProposal().title();
        if (title == null || title.isBlank()) {
            var idea = s.rawIdea().strip();
            title = idea.substring(0, idea.offsetByCodePoints(0, Math.min(40, idea.codePointCount(0, idea.length()))));
        }
        return new SessionSummary(s.id(), title, s.status(), s.round(), s.usage().total(), s.terminationReason(), updatedAt);
    }
}
