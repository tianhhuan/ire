package com.refiner.config;

public record ModelProfile(String endpoint, String apiKey, String model, long timeoutMs, boolean stream) {
    public ModelProfile(String endpoint, String apiKey, String model, long timeoutMs) {
        this(endpoint, apiKey, model, timeoutMs, false);
    }

    public ModelProfile {
        if (timeoutMs <= 0 || model.isBlank()) throw new IllegalArgumentException("Invalid model profile");
    }
    @Override public String toString() { return model + " (timeout=" + timeoutMs + "ms)"; }
}
