package ltd.ws01.zenithproxy;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 配置存储：默认生成、迁移旧路径、token 路径。
 */
class ExternalAuthConfigStoreTest {

    @TempDir
    Path tempDir;

    @Test
    void loadCreatesDefaultConfig() throws IOException {
        final Path config = tempDir.resolve("config").resolve("external-auth").resolve("config.json");
        final Path token = tempDir.resolve("config").resolve("external-auth").resolve("token.json");
        final ExternalAuthConfigStore store = new ExternalAuthConfigStore(config, token);

        final ExternalAuthConfig loaded = store.load();

        assertTrue(loaded.enabled);
        assertEquals("", loaded.apiBaseUrl);
        assertTrue(Files.isRegularFile(config));
        assertEquals(config.toAbsolutePath().normalize(), store.path());
        assertEquals(token.toAbsolutePath().normalize(), store.tokenPath());
    }

    @Test
    void migratesLegacyFilesWithoutDeletingThem() throws IOException {
        final Path legacyConfig = tempDir.resolve("plugins").resolve("config").resolve("external-auth.json");
        final Path legacyToken = tempDir.resolve("plugins").resolve("config").resolve("external-auth-token.json");
        Files.createDirectories(legacyConfig.getParent());
        Files.writeString(legacyConfig, """
            {"enabled": true, "apiBaseUrl": "https://legacy.example.com/authlib-injector", "username": "Legacy"}
            """);
        Files.writeString(legacyToken, "{\"version\":1}");

        final Path config = tempDir.resolve("config").resolve("external-auth").resolve("config.json");
        final Path token = tempDir.resolve("config").resolve("external-auth").resolve("token.json");
        final ExternalAuthConfigStore store = new ExternalAuthConfigStore(config, token, legacyConfig, legacyToken);

        final List<Path> migrated = store.migrateLegacyFiles();

        assertEquals(2, migrated.size());
        assertTrue(Files.isRegularFile(config));
        assertTrue(Files.isRegularFile(token));
        assertTrue(Files.isRegularFile(legacyConfig), "legacy config must be kept for rollback");
        assertTrue(Files.readString(config).contains("Legacy"));
        assertEquals("Legacy", store.load().username);
    }

    @Test
    void migrationDoesNotOverwriteExistingNewConfig() throws IOException {
        final Path legacyConfig = tempDir.resolve("old.json");
        Files.writeString(legacyConfig, "{\"username\":\"Old\"}");
        final Path config = tempDir.resolve("config.json");
        Files.writeString(config, "{\"username\":\"New\"}");
        final Path token = tempDir.resolve("token.json");
        final ExternalAuthConfigStore store = new ExternalAuthConfigStore(config, token, legacyConfig, tempDir.resolve("old-token.json"));

        final List<Path> migrated = store.migrateLegacyFiles();

        assertTrue(migrated.isEmpty());
        assertEquals("New", store.load().username);
        assertFalse(Files.readString(config).contains("Old"));
    }
}
