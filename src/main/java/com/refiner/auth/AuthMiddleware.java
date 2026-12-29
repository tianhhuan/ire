package com.refiner.auth;

import com.fasterxml.jackson.databind.JsonNode;
import com.refiner.Json;
import io.vertx.core.Handler;
import io.vertx.core.http.HttpHeaders;
import io.vertx.ext.web.RoutingContext;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Vert.x 5 route middleware for the single-token authentication scheme.
 */
public final class AuthMiddleware implements Handler<RoutingContext> {
    private static final String COOKIE_NAME = AuthService.COOKIE_NAME;
    private static final String UNAUTHORIZED_BODY =
            "{\"error\":\"UNAUTHORIZED\",\"message\":\"Authentication required\"}";
    private final AuthService auth;

    public AuthMiddleware(AuthService auth) {
        this.auth = auth;
    }

    @Override
    public void handle(RoutingContext ctx) {
        if (!auth.enabled() || isAuthenticated(ctx)) {
            ctx.next();
            return;
        }
        unauthorized(ctx);
    }

    public boolean isAuthenticated(RoutingContext ctx) {
        if (!auth.enabled()) return true;
        String authorization = ctx.request().getHeader(HttpHeaders.AUTHORIZATION);
        if (authorization != null && authorization.regionMatches(true, 0, "Bearer ", 0, 7)) {
            String candidate = authorization.substring(7).trim();
            if (auth.matchesToken(candidate)) return true;
        }
        String cookie = cookieValue(ctx.request().getHeader(HttpHeaders.COOKIE), COOKIE_NAME);
        return auth.verifyCookieToken(cookie);
    }

    public void status(RoutingContext ctx) {
        var body = new LinkedHashMap<String, Object>();
        body.put("authEnabled", auth.enabled());
        body.put("authenticated", isAuthenticated(ctx));
        json(ctx, 200, body);
    }

    public void login(RoutingContext ctx) {
        if (!auth.enabled()) {
            json(ctx, 200, Map.of("ok", true, "authEnabled", false));
            return;
        }
        String candidate = null;
        try {
            JsonNode body = ctx.body() == null ? null : Json.MAPPER.readTree(ctx.body().asString());
            if (body != null && body.isObject() && body.path("token").isTextual()) {
                candidate = body.path("token").textValue();
            }
        } catch (Exception ignored) {
            // Malformed JSON is treated as a failed login attempt.
        }
        if (!auth.matchesToken(candidate)) {
            unauthorized(ctx);
            return;
        }
        String cookie = COOKIE_NAME + "=" + auth.issueCookieToken() + "; Path=/; Max-Age="
                + auth.cookieTtlSeconds() + "; HttpOnly; SameSite=Lax";
        if (ctx.request().isSSL()) cookie += "; Secure";
        ctx.response().putHeader(HttpHeaders.SET_COOKIE, cookie);
        json(ctx, 200, Map.of("ok", true));
    }

    public void logout(RoutingContext ctx) {
        String cookie = COOKIE_NAME + "=; Path=/; Max-Age=0; HttpOnly; SameSite=Lax";
        if (ctx.request().isSSL()) cookie += "; Secure";
        ctx.response().putHeader(HttpHeaders.SET_COOKIE, cookie);
        ctx.response().setStatusCode(204).end();
    }

    public void unauthorized(RoutingContext ctx) {
        ctx.response().setStatusCode(401)
                .putHeader(HttpHeaders.CONTENT_TYPE, "application/json; charset=utf-8")
                .end(UNAUTHORIZED_BODY);
    }

    private static void json(RoutingContext ctx, int status, Object value) {
        ctx.response().setStatusCode(status)
                .putHeader(HttpHeaders.CONTENT_TYPE, "application/json; charset=utf-8")
                .end(Json.encode(value));
    }

    private static String cookieValue(String cookieHeader, String name) {
        if (cookieHeader == null || cookieHeader.isBlank()) return null;
        for (String part : cookieHeader.split(";")) {
            String pair = part.trim();
            int equals = pair.indexOf('=');
            if (equals <= 0) continue;
            if (name.equals(pair.substring(0, equals).trim())) {
                return pair.substring(equals + 1).trim();
            }
        }
        return null;
    }
}
