package ltd.ws01.zenithproxy.auth;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 认证请求经代理转发的真实链路测试：本机起一个极简 HTTP / SOCKS5 代理，
 * 目标仍是本机 HttpServer，不访问外网。
 */
class YggdrasilClientProxyTest {

    private static final String BODY = """
        {"accessToken":"access-1","clientToken":"client-1",
         "selectedProfile":{"id":"069a79f444e94726a5befca90e38aaf5","name":"Alice"}}
        """;

    private HttpServer server;
    private HttpProxy httpProxy;
    private Socks5Proxy socks5Proxy;

    @AfterEach
    void stop() throws IOException {
        if (server != null) server.stop(0);
        if (httpProxy != null) httpProxy.close();
        if (socks5Proxy != null) socks5Proxy.close();
    }

    @Test
    void authenticateThroughHttpProxy() throws Exception {
        final String baseUrl = startServer();
        httpProxy = new HttpProxy();

        final YggdrasilClient client = new YggdrasilClient(baseUrl, 5,
            new ProxySettings(ProxySettings.Type.HTTP, "127.0.0.1", httpProxy.port(), null, null));
        final AuthSession session = client.authenticate("Alice", "secret", null);

        assertEquals("Alice", session.profileName());
        assertTrue(httpProxy.requests.get() >= 1, "HTTP proxy was not used");
    }

    @Test
    void authenticateThroughSocks5Proxy() throws Exception {
        final String baseUrl = startServer();
        socks5Proxy = new Socks5Proxy();

        final YggdrasilClient client = new YggdrasilClient(baseUrl, 5,
            new ProxySettings(ProxySettings.Type.SOCKS5, "127.0.0.1", socks5Proxy.port(), null, null));
        final AuthSession session = client.authenticate("Alice", "secret", null);

        assertEquals("Alice", session.profileName());
        assertTrue(socks5Proxy.requests.get() >= 1, "SOCKS5 proxy was not used");
    }

    @Test
    void unreachableProxyIsTransportError() {
        final YggdrasilClient client = new YggdrasilClient("https://example.invalid", 3,
            new ProxySettings(ProxySettings.Type.HTTP, "127.0.0.1", 1, null, null));

        final YggdrasilException exception = assertThrows(YggdrasilException.class,
            () -> client.authenticate("Alice", "secret", null));

        assertTrue(exception.isTransport(), exception.getMessage());
        assertTrue(exception.getMessage().contains("cannot reach") || exception.getMessage().contains("timed out"),
            exception.getMessage());
    }

    private String startServer() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/authserver/authenticate", exchange -> {
            final byte[] bytes = BODY.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.getResponseHeaders().add("Connection", "close");
            exchange.sendResponseHeaders(200, bytes.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(bytes);
            }
            exchange.close();
        });
        server.start();
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    // ------------------------------------------------------------------
    // Minimal HTTP proxy (absolute-URI requests, no CONNECT needed for http://)
    // ------------------------------------------------------------------

    private static final class HttpProxy implements AutoCloseable {
        private final ServerSocket server;
        private final AtomicInteger requests = new AtomicInteger();

        HttpProxy() throws IOException {
            server = new ServerSocket(0, 50, InetAddress.getLoopbackAddress());
            Thread.ofVirtual().name("test-http-proxy").start(this::acceptLoop);
        }

        int port() {
            return server.getLocalPort();
        }

        private void acceptLoop() {
            while (!server.isClosed()) {
                try {
                    final Socket socket = server.accept();
                    Thread.ofVirtual().name("test-http-proxy-conn").start(() -> handle(socket));
                } catch (final IOException e) {
                    return;
                }
            }
        }

        private void handle(final Socket socket) {
            try (socket) {
                socket.setSoTimeout(10_000);
                final BufferedInputStream in = new BufferedInputStream(socket.getInputStream());
                final String requestLine = readLine(in);
                if (requestLine == null) return;
                final String[] parts = requestLine.split(" ");
                if (parts.length < 3) return;
                final URI uri = URI.create(parts[1]);
                if (uri.getHost() == null) return;

                final Map<String, String> headers = new LinkedHashMap<>();
                String line;
                while ((line = readLine(in)) != null && !line.isEmpty()) {
                    final int colon = line.indexOf(':');
                    if (colon <= 0) continue;
                    final String name = line.substring(0, colon).trim();
                    if (name.equalsIgnoreCase("Proxy-Connection") || name.equalsIgnoreCase("Connection")) continue;
                    headers.put(name, line.substring(colon + 1).trim());
                }
                int contentLength = 0;
                for (final Map.Entry<String, String> header : headers.entrySet()) {
                    if (header.getKey().equalsIgnoreCase("Content-Length")) {
                        contentLength = Integer.parseInt(header.getValue());
                    }
                }
                final byte[] body = in.readNBytes(contentLength);
                requests.incrementAndGet();

                final int targetPort = uri.getPort() == -1 ? 80 : uri.getPort();
                try (Socket target = new Socket()) {
                    target.connect(new InetSocketAddress(uri.getHost(), targetPort), 5_000);
                    target.setSoTimeout(10_000);
                    final OutputStream out = target.getOutputStream();
                    final String path = uri.getRawPath() == null || uri.getRawPath().isEmpty()
                        ? "/" : uri.getRawPath();
                    final String query = uri.getRawQuery() == null ? "" : "?" + uri.getRawQuery();
                    out.write((parts[0] + " " + path + query + " " + parts[2] + "\r\n")
                        .getBytes(StandardCharsets.ISO_8859_1));
                    for (final Map.Entry<String, String> header : headers.entrySet()) {
                        out.write((header.getKey() + ": " + header.getValue() + "\r\n")
                            .getBytes(StandardCharsets.ISO_8859_1));
                    }
                    out.write("Connection: close\r\n\r\n".getBytes(StandardCharsets.ISO_8859_1));
                    out.write(body);
                    out.flush();
                    target.getInputStream().transferTo(socket.getOutputStream());
                    socket.getOutputStream().flush();
                }
            } catch (final Exception ignored) {
                // test proxy：失败就让客户端超时/失败
            }
        }

        @Override
        public void close() throws IOException {
            server.close();
        }
    }

    // ------------------------------------------------------------------
    // Minimal SOCKS5 proxy (no authentication)
    // ------------------------------------------------------------------

    private static final class Socks5Proxy implements AutoCloseable {
        private final ServerSocket server;
        private final AtomicInteger requests = new AtomicInteger();

        Socks5Proxy() throws IOException {
            server = new ServerSocket(0, 50, InetAddress.getLoopbackAddress());
            Thread.ofVirtual().name("test-socks5-proxy").start(this::acceptLoop);
        }

        int port() {
            return server.getLocalPort();
        }

        private void acceptLoop() {
            while (!server.isClosed()) {
                try {
                    final Socket socket = server.accept();
                    Thread.ofVirtual().name("test-socks5-conn").start(() -> handle(socket));
                } catch (final IOException e) {
                    return;
                }
            }
        }

        private void handle(final Socket socket) {
            Socket target = null;
            try (socket) {
                socket.setSoTimeout(10_000);
                final DataInputStream in = new DataInputStream(socket.getInputStream());
                final OutputStream out = socket.getOutputStream();

                // greeting: version, nmethods, methods
                final int version = in.readUnsignedByte();
                final int methodCount = in.readUnsignedByte();
                in.readNBytes(methodCount);
                if (version != 5) return;
                out.write(new byte[]{5, 0}); // no auth
                out.flush();

                // request: version, cmd, reserved, address type
                if (in.readUnsignedByte() != 5) return;
                final int command = in.readUnsignedByte();
                in.readUnsignedByte();
                final int addressType = in.readUnsignedByte();
                final String host;
                switch (addressType) {
                    case 1 -> {
                        final byte[] address = in.readNBytes(4);
                        host = InetAddress.getByAddress(address).getHostAddress();
                    }
                    case 3 -> {
                        final int length = in.readUnsignedByte();
                        host = new String(in.readNBytes(length), StandardCharsets.UTF_8);
                    }
                    case 4 -> {
                        final byte[] address = in.readNBytes(16);
                        host = InetAddress.getByAddress(address).getHostAddress();
                    }
                    default -> {
                        return;
                    }
                }
                final int targetPort = in.readUnsignedShort();
                if (command != 1) return;

                target = new Socket();
                target.connect(new InetSocketAddress(host, targetPort), 5_000);
                target.setSoTimeout(10_000);
                requests.incrementAndGet();

                // success reply
                out.write(new byte[]{5, 0, 0, 1, 0, 0, 0, 0, 0, 0});
                out.flush();

                final Socket finalTarget = target;
                Thread.ofVirtual().name("test-socks5-pipe").start(() -> {
                    try {
                        in.transferTo(finalTarget.getOutputStream());
                        finalTarget.shutdownOutput();
                    } catch (final IOException ignored) {
                    }
                });
                target.getInputStream().transferTo(out);
                out.flush();
            } catch (final Exception ignored) {
                // test proxy
            } finally {
                if (target != null) {
                    try {
                        target.close();
                    } catch (final IOException ignored) {
                    }
                }
            }
        }

        @Override
        public void close() throws IOException {
            server.close();
        }
    }

    private static String readLine(final InputStream in) throws IOException {
        final ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        int read;
        while ((read = in.read()) != -1) {
            if (read == '\n') break;
            if (read != '\r') buffer.write(read);
        }
        if (read == -1 && buffer.size() == 0) return null;
        return buffer.toString(StandardCharsets.ISO_8859_1);
    }
}
