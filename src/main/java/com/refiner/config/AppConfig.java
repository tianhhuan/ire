package com.refiner.config;

import com.refiner.auth.AuthService;
import com.refiner.model.AgentRole;
import java.util.*;

public record AppConfig(int port, String dataDir, Map<AgentRole, ModelProfile> profiles,
                        String authToken, long authCookieTtlSeconds) {
    public static AppConfig load() {
        var env = System.getenv();
        var profiles = new EnumMap<AgentRole, ModelProfile>(AgentRole.class);
        for (var role : AgentRole.values()) {
            String prefix = role.name() + "_";
            String base = env.getOrDefault(prefix + "BASE_URL", env.getOrDefault("LLM_BASE_URL", "https://api.openai.com/v1"));
            profiles.put(role, new ModelProfile(base.replaceAll("/+$", "") + "/chat/completions",
                    env.getOrDefault(prefix + "API_KEY", env.containsKey(prefix + "BASE_URL")
                            ? "" : env.getOrDefault("LLM_API_KEY", "")),
                    env.getOrDefault(prefix + "MODEL", env.getOrDefault("LLM_MODEL", "gpt-4o-mini")),
                    Long.parseLong(env.getOrDefault(prefix + "TIMEOUT_MS", env.getOrDefault("LLM_TIMEOUT_MS", "60000"))),
                    Boolean.parseBoolean(env.getOrDefault(prefix + "STREAM", env.getOrDefault("LLM_STREAM", "false")))));
        }
        String authToken = env.getOrDefault("REFINER_AUTH_TOKEN", "");
        long cookieTtlSeconds = parsePositiveLong(env.getOrDefault("REFINER_AUTH_COOKIE_TTL_SECONDS",
                Long.toString(AuthService.DEFAULT_COOKIE_TTL_SECONDS)), "REFINER_AUTH_COOKIE_TTL_SECONDS");
        return new AppConfig(Integer.parseInt(env.getOrDefault("PORT", "8080")),
                env.getOrDefault("DATA_DIR", "data"), Map.copyOf(profiles), authToken, cookieTtlSeconds);
    }

    private static long parsePositiveLong(String value, String name) {
        long parsed = Long.parseLong(value);
        if (parsed <= 0) throw new IllegalArgumentException(name + " must be positive");
        return parsed;
    }
}
