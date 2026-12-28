package com.refiner.model;

public record ProgressEvent(
        EventType type,
        String sessionId,
        SessionStatus status,
        int round,
        Object payload) {
}
