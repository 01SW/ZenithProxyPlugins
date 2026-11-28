package ltd.ws01.zenithproxy.auth;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 覆盖 Yggdrasil 协议里最容易出错的细节：UUID 有无横线、selectedProfile 缺失、
 * 错误响应解析、join 的 204/403、以及 apiBaseUrl 的常见误配。
 *
 * <p>用 JDK 自带的 {@link HttpServer}，不引入额外依赖、不访问网络。
 */
class YggdrasilClientTest {

    private static final String DASHLESS_UUID = "069a79f444e94726a5befca90e38aaf5";
    private static final UUID UUID_OBJECT = UUID.fromString("069a79f4-44e9-4726-a5be-fca90e38aaf5");

    private HttpServer server;

    @AfterEach
    void stopServer() {
        if (server != null) server.stop(0);
    }

    // ------------------------------------------------------------------
    // authenticate
    // ------------------------------------------------------------------

    @Test
    void authenticateParsesSelectedProfileAndNormalizesUuid() throws Exception {
        final AtomicReference<String> requestBody = new AtomicReference<>();
        final AtomicReference<String> requestPath = new AtomicReference<>();
        final YggdrasilClient client = startClient((exchange, body) -> {
            requestBody.set(body);
            requestPath.set(exchange.getRequestURI().getPath());
            respond(exchange, 200, """
                {"accessToken":"access-1","clientToken":"client-1",
                 "selectedProfile":{"id":"%s","name":"Alice"},
                 "availableProfiles":[{"id":"%s","name":"Alice"}]}
                """.formatted(DASHLESS_UUID, DASHLESS_UUID));
        });

        final AuthSession session = client.authenticate("Alice", "secret", null);

        assertEquals("access-1", session.accessToken());
        assertEquals("client-1", session.clientToken());
        assertEquals(UUID_OBJECT, session.profileId());
        assertEquals("Alice", session.profileName());
        assertEquals("/authserver/authenticate", requestPath.get());
        assertTrue(requestBody.get().contains("\"agent\""), "authenticate must send agent: " + requestBody.get());
        assertTrue(requestBody.get().contains("\"requestUser\":true"), requestBody.get());
        assertFalse(requestBody.get().contains("clientToken"), "empty clientToken must be omitted");
    }

    @Test
    void authenticateFallsBackToConfiguredClientToken() throws Exception {
        final YggdrasilClient client = startClient((exchange, body) -> respond(exchange, 200, """
            {"accessToken":"access-1","selectedProfile":{"id":"%s","name":"Alice"}}
            """.formatted(DASHLESS_UUID)));

        final AuthSession session = client.authenticate("Alice", "secret", "configured-token");

        assertEquals("configured-token", session.clientToken());
    }

    @Test
    void authenticateForbiddenIsAuthRejectedAndCarriesServerMessage() throws Exception {
        final YggdrasilClient client = startClient((exchange, body) -> respond(exchange, 403, """
            {"error":"ForbiddenOperationException","errorMessage":"Invalid credentials. Invalid username or password."}
            """));

        final YggdrasilException exception = assertThrows(YggdrasilException.class,
            () -> client.authenticate("Alice", "wrong", null));

        assertEquals(403, exception.getStatusCode());
        assertEquals("ForbiddenOperationException", exception.getErrorCode());
        assertTrue(exception.isAuthRejected());
        assertFalse(exception.isTransport());
        assertTrue(exception.getMessage().contains("Invalid credentials"), exception.getMessage());
    }

    @Test
    void authenticateWithoutSelectedProfileListsAvailableProfiles() throws Exception {
        final YggdrasilClient client = startClient((exchange, body) -> respond(exchange, 200, """
            {"accessToken":"access-1",
             "availableProfiles":[{"id":"%s","name":"Alice"},{"id":"%s","name":"Alice2"}]}
            """.formatted(DASHLESS_UUID, DASHLESS_UUID)));

        final YggdrasilException exception = assertThrows(YggdrasilException.class,
            () -> client.authenticate("account", "secret", null));

        assertTrue(exception.getMessage().contains("Alice, Alice2"), exception.getMessage());
        assertTrue(exception.getMessage().contains("character name"), exception.getMessage());
    }

    // ------------------------------------------------------------------
    // refresh
    // ------------------------------------------------------------------

    @Test
    void refreshKeepsProfileWhenResponseOmitsIt() throws Exception {
        final YggdrasilClient client = startClient((exchange, body) -> respond(exchange, 200, """
            {"accessToken":"access-2","clientToken":"client-2"}
            """));

        final AuthSession refreshed = client.refresh(
            new AuthSession("access-1", "client-1", UUID_OBJECT, "Alice"));

        assertEquals("access-2", refreshed.accessToken());
        assertEquals("client-2", refreshed.clientToken());
        assertEquals(UUID_OBJECT, refreshed.profileId());
        assertEquals("Alice", refreshed.profileName());
    }

    @Test
    void refreshWithoutClientTokenFailsFast() {
        final YggdrasilClient client = new YggdrasilClient("https://example.invalid/authlib-injector", 1);

        final YggdrasilException exception = assertThrows(YggdrasilException.class,
            () -> client.refresh(new AuthSession("access-1", null, UUID_OBJECT, "Alice")));

        assertTrue(exception.isTransport());
    }

    // ------------------------------------------------------------------
    // join
    // ------------------------------------------------------------------

    @Test
    void joinSendsDashedUuidAndAccepts204() throws Exception {
        final AtomicReference<String> requestBody = new AtomicReference<>();
        final AtomicReference<String> requestPath = new AtomicReference<>();
        final YggdrasilClient client = startClient((exchange, body) -> {
            requestBody.set(body);
            requestPath.set(exchange.getRequestURI().getPath());
            respond(exchange, 204, "");
        });

        client.join(new AuthSession("access-1", "client-1", UUID_OBJECT, "Alice"), "server-hash");

        assertEquals("/sessionserver/session/minecraft/join", requestPath.get());
        assertTrue(requestBody.get().contains("\"selectedProfile\":\"" + UUID_OBJECT + "\""), requestBody.get());
        assertTrue(requestBody.get().contains("\"serverId\":\"server-hash\""), requestBody.get());
    }

    @Test
    void joinForbiddenIsAuthRejected() throws Exception {
        final YggdrasilClient client = startClient((exchange, body) -> respond(exchange, 403, """
            {"error":"ForbiddenOperationException","errorMessage":"Invalid token."}
            """));

        final YggdrasilException exception = assertThrows(YggdrasilException.class,
            () -> client.join(new AuthSession("access-1", "client-1", UUID_OBJECT, "Alice"), "hash"));

        assertTrue(exception.isAuthRejected());
        assertTrue(exception.getMessage().contains("Invalid token"), exception.getMessage());
    }

    @Test
    void nonJsonErrorBodyIsSummarized() throws Exception {
        final YggdrasilClient client = startClient((exchange, body) -> respond(exchange, 502,
            "<!DOCTYPE html><html><body>Bad gateway</body></html>"));

        final YggdrasilException exception = assertThrows(YggdrasilException.class,
            () -> client.join(new AuthSession("access-1", "client-1", UUID_OBJECT, "Alice"), "hash"));

        assertEquals(502, exception.getStatusCode());
        assertFalse(exception.getMessage().contains("<html>"), exception.getMessage());
        assertTrue(exception.getMessage().contains("HTML page"), exception.getMessage());
    }

    // ------------------------------------------------------------------
    // baseUrl normalization
    // ------------------------------------------------------------------

    @Test
    void normalizeBaseUrlAcceptsCommonMisconfigurations() {
        assertEquals("https://drasl.example.com/authlib-injector",
            YggdrasilClient.normalizeBaseUrl("https://drasl.example.com/authlib-injector/"));
        assertEquals("https://drasl.example.com/authlib-injector",
            YggdrasilClient.normalizeBaseUrl(" https://drasl.example.com/authlib-injector/authserver "));
        assertEquals("https://drasl.example.com/authlib-injector",
            YggdrasilClient.normalizeBaseUrl("https://drasl.example.com/authlib-injector/sessionserver/"));
        assertEquals("http://127.0.0.1:8080",
            YggdrasilClient.normalizeBaseUrl("http://127.0.0.1:8080/"));
    }

    @Test
    void normalizeBaseUrlRejectsInvalidUrls() {
        assertThrows(IllegalArgumentException.class, () -> YggdrasilClient.normalizeBaseUrl(""));
        assertThrows(IllegalArgumentException.class, () -> YggdrasilClient.normalizeBaseUrl("drasl.example.com"));
        assertThrows(IllegalArgumentException.class, () -> YggdrasilClient.normalizeBaseUrl("ftp://drasl.example.com"));
        assertThrows(IllegalArgumentException.class, () -> YggdrasilClient.normalizeBaseUrl("https:///"));
    }

    // ------------------------------------------------------------------
    // helpers
    // ------------------------------------------------------------------

    @FunctionalInterface
    private interface ExchangeHandler {
        void handle(HttpExchange exchange, String body) throws IOException;
    }

    private YggdrasilClient startClient(final ExchangeHandler handler) throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            try (exchange) {
                final String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
                handler.handle(exchange, body);
            }
        });
        server.start();
        return new YggdrasilClient("http://127.0.0.1:" + server.getAddress().getPort(), 5);
    }

    private static void respond(final HttpExchange exchange, final int status, final String body) throws IOException {
        final byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        if (bytes.length == 0) {
            exchange.sendResponseHeaders(status, -1);
            return;
        }
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(bytes);
        }
    }
}
