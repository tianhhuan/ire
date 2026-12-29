package com.refiner;

import com.refiner.auth.AuthService;
import com.refiner.model.EngineConfig;
import com.refiner.model.RefinementSession;
import com.refiner.model.SessionStatus;
import com.refiner.store.FileSessionStore;
import com.refiner.verticle.HttpApiVerticle;
import io.vertx.core.Future;
import io.vertx.core.Vertx;
import io.vertx.core.buffer.Buffer;
import io.vertx.core.http.HttpClient;
import io.vertx.core.http.HttpClientResponse;
import io.vertx.core.http.HttpMethod;
import io.vertx.core.json.JsonObject;
import io.vertx.ext.web.client.HttpResponse;
import io.vertx.ext.web.client.WebClient;
import io.vertx.junit5.VertxExtension;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

@ExtendWith(VertxExtension.class)
@Timeout(15)
class AuthTest {
    private static final String HOST = "127.0.0.1";
    private static final String ROOT = "/api/v1/sessions";
    private static final String AUTH = "/api/v1/auth";
    private static final String TOKEN = "s3cret-token";
    @TempDir Path dir;

    private record Server(int port, FileSessionStore store, WebClient client) {}

    private Server start(Vertx vertx, AuthService auth) {
        var store = new FileSessionStore(vertx.fileSystem(), dir.toString());
        var api = new HttpApiVerticle(store, 0, auth);
        await(vertx.deployVerticle(api));
        return new Server(api.actualPort(), store, WebClient.create(vertx));
    }

    private Server startEnabled(Vertx vertx) {
        return start(vertx, new AuthService(TOKEN, 604800));
    }

    private static <T> T await(Future<T> future) {
        return future.toCompletionStage().toCompletableFuture().join();
    }

    private static HttpResponse<Buffer> get(Server server, String path) {
        return await(server.client().get(server.port(), HOST, path).send());
    }

    private static HttpResponse<Buffer> login(Server server, String token) {
        return await(server.client().post(server.port(), HOST, AUTH + "/login")
                .sendJsonObject(new JsonObject().put("token", token)));
    }

    private static String cookiePair(HttpResponse<Buffer> loginResponse) {
        String setCookie = loginResponse.getHeader("Set-Cookie");
        assertNotNull(setCookie);
        assertTrue(setCookie.startsWith(AuthService.COOKIE_NAME + "="), setCookie);
        return setCookie.substring(0, setCookie.indexOf(';'));
    }

    @Test
    void authServiceSignsAndValidatesStatelessCookie() {
        var auth = new AuthService("secret", 60,
                Clock.fixed(Instant.ofEpochSecond(1000), ZoneOffset.UTC));
        assertTrue(auth.enabled());
        assertTrue(auth.matchesToken("secret"));
        assertFalse(auth.matchesToken("Secret"));
        assertFalse(auth.matchesToken(null));

        String cookie = auth.issueCookieToken();
        assertTrue(cookie.startsWith("1060."), cookie);
        assertTrue(auth.verifyCookieToken(cookie));
        assertTrue(auth.verifyCookieToken(cookie, 1059));
        assertFalse(auth.verifyCookieToken(cookie, 1060));
        assertFalse(auth.verifyCookieToken(cookie, 1061));

        String tamperedSignature = cookie.substring(0, cookie.length() - 1)
                + (cookie.endsWith("A") ? "B" : "A");
        assertFalse(auth.verifyCookieToken(tamperedSignature));
        String signature = cookie.substring(cookie.indexOf('.') + 1);
        assertFalse(auth.verifyCookieToken("999999." + signature));
        assertFalse(auth.verifyCookieToken("not-a-token"));
        assertFalse(auth.verifyCookieToken("1060."));
        assertFalse(auth.verifyCookieToken("1060.%%%"));

        var otherKey = new AuthService("other", 60,
                Clock.fixed(Instant.ofEpochSecond(1000), ZoneOffset.UTC));
        assertFalse(auth.verifyCookieToken(otherKey.issueCookieToken()));

        var disabled = AuthService.disabled();
        assertFalse(disabled.enabled());
        assertFalse(disabled.matchesToken(""));
        assertFalse(disabled.verifyCookieToken(cookie));
    }

    @Test
    void protectedEndpointsRequireCredentials(Vertx vertx) {
        var server = startEnabled(vertx);
        try {
            var anonymous = get(server, ROOT);
            assertEquals(401, anonymous.statusCode());
            assertTrue(anonymous.getHeader("Content-Type").startsWith("application/json"));
            assertEquals("UNAUTHORIZED", anonymous.bodyAsJsonObject().getString("error"));
            assertEquals("Authentication required", anonymous.bodyAsJsonObject().getString("message"));

            assertEquals(401, get(server, ROOT + "/00000000-0000-0000-0000-000000000000").statusCode());
            assertEquals(401, await(server.client().post(server.port(), HOST, ROOT + "/x/resume")
                    .sendJsonObject(new JsonObject().put("newConstraints", List.of()).put("finalizeNow", true))).statusCode());

            var status = get(server, AUTH + "/status");
            assertEquals(200, status.statusCode());
            assertTrue(status.bodyAsJsonObject().getBoolean("authEnabled"));
            assertFalse(status.bodyAsJsonObject().getBoolean("authenticated"));

            var bearerStatus = await(server.client().get(server.port(), HOST, AUTH + "/status")
                    .putHeader("Authorization", "Bearer " + TOKEN).send());
            assertEquals(200, bearerStatus.statusCode());
            assertTrue(bearerStatus.bodyAsJsonObject().getBoolean("authenticated"));

            assertEquals(401, await(server.client().get(server.port(), HOST, ROOT)
                    .putHeader("Authorization", "Bearer wrong").send()).statusCode());
            assertEquals(200, await(server.client().get(server.port(), HOST, ROOT)
                    .putHeader("Authorization", "Bearer " + TOKEN).send()).statusCode());

            var home = get(server, "/");
            assertEquals(200, home.statusCode());
            assertEquals(200, get(server, "/app.js").statusCode());
        } finally { server.client().close(); }
    }

    @Test
    void loginCookieAllowsBusinessApiAndSse(Vertx vertx) {
        var server = startEnabled(vertx);
        HttpClient http = vertx.createHttpClient();
        try {
            assertEquals(401, login(server, "wrong").statusCode());
            assertTrue(login(server, "wrong").getHeader("Set-Cookie") == null);

            var ok = login(server, TOKEN);
            assertEquals(200, ok.statusCode());
            String setCookie = ok.getHeader("Set-Cookie");
            assertNotNull(setCookie);
            assertTrue(setCookie.contains("HttpOnly"), setCookie);
            assertTrue(setCookie.contains("SameSite=Lax"), setCookie);
            assertTrue(setCookie.contains("Path=/"), setCookie);
            assertTrue(setCookie.contains("Max-Age=604800"), setCookie);
            assertFalse(setCookie.contains("Secure"), setCookie);
            String cookie = cookiePair(ok);

            var list = await(server.client().get(server.port(), HOST, ROOT)
                    .putHeader("Cookie", cookie).send());
            assertEquals(200, list.statusCode());
            assertTrue(list.bodyAsJsonArray().isEmpty());

            var session = RefinementSession.create("带鉴权的会话", List.of(), EngineConfig.DEFAULT)
                    .stage(SessionStatus.FINALIZED, "HUMAN_FINALIZED");
            await(server.store().save(session));
            var snapshot = await(server.client().get(server.port(), HOST, ROOT + "/" + session.id())
                    .putHeader("Cookie", cookie).send());
            assertEquals(200, snapshot.statusCode());
            assertEquals(session.id(), snapshot.bodyAsJsonObject().getString("id"));

            String eventsPath = ROOT + "/" + session.id() + "/events";
            var anonymousSse = await(http.request(HttpMethod.GET, server.port(), HOST, eventsPath)
                    .compose(req -> req.send()));
            assertEquals(401, anonymousSse.statusCode());
            anonymousSse.request().reset();

            HttpClientResponse sse = await(http.request(HttpMethod.GET, server.port(), HOST, eventsPath)
                    .compose(req -> req.putHeader("Cookie", cookie).send()));
            assertEquals(200, sse.statusCode());
            assertEquals("text/event-stream; charset=utf-8", sse.getHeader("Content-Type"));
            Buffer body = await(sse.body());
            assertTrue(body.toString().contains("event: SESSION_FINALIZED"), body.toString());

            var authStatus = await(server.client().get(server.port(), HOST, AUTH + "/status")
                    .putHeader("Cookie", cookie).send());
            assertTrue(authStatus.bodyAsJsonObject().getBoolean("authenticated"));
        } finally {
            http.close();
            server.client().close();
        }
    }

    @Test
    void tamperedAndExpiredCookiesAreRejected(Vertx vertx) {
        var server = startEnabled(vertx);
        try {
            String cookie = cookiePair(login(server, TOKEN));
            String tampered = cookie.substring(0, cookie.length() - 1)
                    + (cookie.endsWith("A") ? "B" : "A");
            assertEquals(401, await(server.client().get(server.port(), HOST, ROOT)
                    .putHeader("Cookie", tampered).send()).statusCode());

            String payloadTampered = cookie.replaceFirst("^refiner_auth=\\d+\\.", "refiner_auth=9999999999.");
            assertEquals(401, await(server.client().get(server.port(), HOST, ROOT)
                    .putHeader("Cookie", payloadTampered).send()).statusCode());

            String expired = AuthService.COOKIE_NAME + "=" + new AuthService(TOKEN, 604800).issueCookieToken(1L);
            assertEquals(401, await(server.client().get(server.port(), HOST, ROOT)
                    .putHeader("Cookie", expired).send()).statusCode());
        } finally { server.client().close(); }
    }

    @Test
    void logoutClearsCookieAndRemovesAccess(Vertx vertx) {
        var server = startEnabled(vertx);
        try {
            String cookie = cookiePair(login(server, TOKEN));
            var logout = await(server.client().post(server.port(), HOST, AUTH + "/logout")
                    .putHeader("Cookie", cookie).send());
            assertEquals(204, logout.statusCode());
            String setCookie = logout.getHeader("Set-Cookie");
            assertNotNull(setCookie);
            assertTrue(setCookie.startsWith("refiner_auth=;"), setCookie);
            assertTrue(setCookie.contains("Max-Age=0"), setCookie);
            assertTrue(setCookie.contains("HttpOnly"), setCookie);
            assertTrue(setCookie.contains("SameSite=Lax"), setCookie);

            assertEquals(401, get(server, ROOT).statusCode());
            var status = get(server, AUTH + "/status");
            assertFalse(status.bodyAsJsonObject().getBoolean("authenticated"));
        } finally { server.client().close(); }
    }

    @Test
    void disabledAuthAllowsEverything(Vertx vertx) {
        var server = start(vertx, AuthService.disabled());
        try {
            assertEquals(200, get(server, ROOT).statusCode());
            var status = get(server, AUTH + "/status");
            assertEquals(200, status.statusCode());
            assertFalse(status.bodyAsJsonObject().getBoolean("authEnabled"));
            assertTrue(status.bodyAsJsonObject().getBoolean("authenticated"));
            assertEquals(200, login(server, "anything").statusCode());
            assertEquals(204, await(server.client().post(server.port(), HOST, AUTH + "/logout").send()).statusCode());
        } finally { server.client().close(); }
    }
}
