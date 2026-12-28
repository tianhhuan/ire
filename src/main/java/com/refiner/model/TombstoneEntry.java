package com.refiner.model;

public record TombstoneEntry(
        int round,
        String targetField,
        String rejectedClaim,
        String rationale) {
}
