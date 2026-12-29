package com.refiner.auth;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Clock;
import java.util.Base64;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * Stateless single-token authentication backed only by JDK crypto primitives.
 */
public final class AuthService {
    public static final String COOKIE_NAME = "refiner_auth";
    public static final long DEFAULT_COOKIE_TTL_SECONDS = 604800L;
    private static final String HMAC_ALGORITHM = "HmacSHA256";
    private static final Base64.Encoder ENCODER = Base64.getUrlEncoder().withoutPadding();
    private static final Base64.Decoder DECODER = Base64.getUrlDecoder();
    private final String token;
    private final long cookieTtlSeconds;
    private final Clock clock;

    public AuthService(String token, long cookieTtlSeconds) {
        this(token, cookieTtlSeconds, Clock.systemUTC());
    }

    public AuthService(String token, long cookieTtlSeconds, Clock clock) {
        this.token = token == null ? "" : token;
        if (cookieTtlSeconds <= 0) {
            throw new IllegalArgumentException("REFINER_AUTH_COOKIE_TTL_SECONDS must be positive");
        }
        this.cookieTtlSeconds = cookieTtlSeconds;
        this.clock = clock == null ? Clock.systemUTC() : clock;
    }

    public static AuthService disabled() {
        return new AuthService("", DEFAULT_COOKIE_TTL_SECONDS);
    }

    public boolean enabled() {
        return !token.isBlank();
    }

    public long cookieTtlSeconds() {
        return cookieTtlSeconds;
    }

    public long nowEpochSeconds() {
        return clock.instant().getEpochSecond();
    }

    /** Constant-time comparison of a supplied access token with the configured token. */
    public boolean matchesToken(String candidate) {
        if (!enabled() || candidate == null) return false;
        return constantTimeEquals(token.getBytes(StandardCharsets.UTF_8), candidate.getBytes(StandardCharsets.UTF_8));
    }

    public String issueCookieToken() {
        return issueCookieToken(nowEpochSeconds());
    }

    public String issueCookieToken(long issuedAtEpochSeconds) {
        if (!enabled()) throw new IllegalStateException("Authentication is disabled");
        long expiresAt = issuedAtEpochSeconds + cookieTtlSeconds;
        String payload = Long.toString(expiresAt);
        return payload + "." + signature(payload);
    }

    public boolean verifyCookieToken(String value) {
        return verifyCookieToken(value, nowEpochSeconds());
    }

    public boolean verifyCookieToken(String value, long nowEpochSeconds) {
        if (!enabled() || value == null) return false;
        int dot = value.indexOf('.');
        if (dot <= 0 || dot != value.lastIndexOf('.') || dot == value.length() - 1) return false;
        String payload = value.substring(0, dot);
        String encodedSignature = value.substring(dot + 1);
        long expiresAt;
        try {
            expiresAt = Long.parseLong(payload);
            byte[] supplied = DECODER.decode(encodedSignature);
            byte[] expected = DECODER.decode(signature(payload));
            if (expiresAt <= nowEpochSeconds) return false;
            return constantTimeEquals(expected, supplied);
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    private String signature(String payload) {
        try {
            Mac mac = Mac.getInstance(HMAC_ALGORITHM);
            mac.init(new SecretKeySpec(token.getBytes(StandardCharsets.UTF_8), HMAC_ALGORITHM));
            return ENCODER.encodeToString(mac.doFinal(payload.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException("HMAC unavailable", e);
        }
    }

    private static boolean constantTimeEquals(byte[] left, byte[] right) {
        return MessageDigest.isEqual(left, right);
    }
}
