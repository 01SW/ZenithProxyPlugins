package ltd.ws01.zenithproxy;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@code extauth reload} 的配置读取/覆盖逻辑。
 *
 * <p>刻意不启动代理进程：reload 只依赖文件与 Gson，可以独立验证。
 */
class ExternalAuthConfigLoaderTest {

    @TempDir
    Path tempDir;

    @Test
    void readsAllFields() throws IOException {
        final Path file = tempDir.resolve("external-auth.json");
        Files.writeString(file, """
            {
              "enabled": false,
              "apiBaseUrl": "https://drasl.example.com/authlib-injector",
              "username": "Alice",
              "password": "secret",
              "clientToken": "token-1",
              "httpTimeoutSeconds": 5,
              "autoRefreshToken": false,
              "persistToken": false,
              "useConnectionProxy": true,
              "logLoginPackets": false
            }
            """);

        final ExternalAuthConfig config = ExternalAuthConfigLoader.read(file);

        assertFalse(config.enabled);
        assertEquals("https://drasl.example.com/authlib-injector", config.apiBaseUrl);
        assertEquals("Alice", config.username);
        assertEquals("secret", config.password);
        assertEquals("token-1", config.clientToken);
        assertEquals(5, config.httpTimeoutSeconds);
        assertFalse(config.autoRefreshToken);
        assertFalse(config.persistToken);
        assertTrue(config.useConnectionProxy);
        assertFalse(config.logLoginPackets);
    }

    @Test
    void missingFieldsKeepJavaDefaults() throws IOException {
        final Path file = tempDir.resolve("external-auth.json");
        Files.writeString(file, """
            {"apiBaseUrl": "https://drasl.example.com/authlib-injector"}
            """);

        final ExternalAuthConfig config = ExternalAuthConfigLoader.read(file);

        assertTrue(config.enabled);
        assertEquals(10, config.httpTimeoutSeconds);
        assertTrue(config.autoRefreshToken);
        assertTrue(config.persistToken);
        assertFalse(config.useConnectionProxy);
        assertTrue(config.logLoginPackets);
        assertEquals("", config.username);
    }

    @Test
    void invalidJsonFailsWithReadableError() throws IOException {
        final Path file = tempDir.resolve("broken.json");
        Files.writeString(file, "{ not json");

        final IOException exception = assertThrows(IOException.class,
            () -> ExternalAuthConfigLoader.read(file));

        assertTrue(exception.getMessage().contains("invalid JSON"), exception.getMessage());
    }

    @Test
    void missingFileFails() {
        assertThrows(IOException.class,
            () -> ExternalAuthConfigLoader.read(tempDir.resolve("does-not-exist.json")));
    }

    @Test
    void copyIntoKeepsTargetInstanceAndOverwritesEveryField() {
        final ExternalAuthConfig target = new ExternalAuthConfig();
        target.apiBaseUrl = "https://old.example.com";
        target.username = "Old";

        final ExternalAuthConfig source = new ExternalAuthConfig();
        source.enabled = false;
        source.apiBaseUrl = "https://new.example.com";
        source.username = "New";
        source.password = "pw";
        source.clientToken = "ct";
        source.httpTimeoutSeconds = 3;
        source.autoRefreshToken = false;
        source.persistToken = false;
        source.useConnectionProxy = true;
        source.logLoginPackets = false;

        ExternalAuthConfigLoader.copyInto(target, source);

        assertFalse(target.enabled);
        assertEquals("https://new.example.com", target.apiBaseUrl);
        assertEquals("New", target.username);
        assertEquals("pw", target.password);
        assertEquals("ct", target.clientToken);
        assertEquals(3, target.httpTimeoutSeconds);
        assertFalse(target.autoRefreshToken);
        assertFalse(target.persistToken);
        assertTrue(target.useConnectionProxy);
        assertFalse(target.logLoginPackets);
    }
}
