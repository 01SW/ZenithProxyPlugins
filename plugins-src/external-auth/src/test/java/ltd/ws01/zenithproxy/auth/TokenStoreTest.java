package ltd.ws01.zenithproxy.auth;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * token 落盘：往返、权限、损坏文件处理。
 */
class TokenStoreTest {

    private static final UUID PROFILE_ID = UUID.fromString("e4b5463c-04dc-4bf3-b2c4-4fca100d8269");

    @TempDir
    Path tempDir;

    @Test
    void saveAndLoadRoundTrip() throws IOException {
        final TokenStore store = new TokenStore(tempDir.resolve("external-auth-token.json"));
        final TokenStore.PersistedToken token = new TokenStore.PersistedToken(
            "https://login.example.com/authlib-injector",
            "directly",
            "access-token-1",
            "client-token-1",
            PROFILE_ID,
            "directly",
            1_700_000_000_000L);

        store.save(token);
        final TokenStore.PersistedToken loaded = store.load().orElseThrow();

        assertEquals(token, loaded);
        assertTrue(Files.isRegularFile(store.path()));
        assertFalse(store.hasInsecurePermissions());
    }

    @Test
    void savedFileIsOwnerOnlyOnPosix() throws IOException {
        final TokenStore store = new TokenStore(tempDir.resolve("token.json"));
        store.save(token());
        try {
            final Set<PosixFilePermission> permissions = Files.getPosixFilePermissions(store.path());
            assertFalse(permissions.contains(PosixFilePermission.GROUP_READ), permissions.toString());
            assertFalse(permissions.contains(PosixFilePermission.GROUP_WRITE), permissions.toString());
            assertFalse(permissions.contains(PosixFilePermission.OTHERS_READ), permissions.toString());
            assertFalse(permissions.contains(PosixFilePermission.OTHERS_WRITE), permissions.toString());
        } catch (final UnsupportedOperationException ignored) {
            // 非 POSIX 文件系统
        }
    }

    @Test
    void detectsInsecurePermissions() throws IOException {
        final TokenStore store = new TokenStore(tempDir.resolve("token.json"));
        store.save(token());
        try {
            Files.setPosixFilePermissions(store.path(), PosixFilePermissions.fromString("rw-r--r--"));
            assertTrue(store.hasInsecurePermissions());
        } catch (final UnsupportedOperationException ignored) {
            // 非 POSIX 文件系统
        }
    }

    @Test
    void missingFileIsEmpty() throws IOException {
        assertTrue(new TokenStore(tempDir.resolve("nope.json")).load().isEmpty());
    }

    @Test
    void corruptFileThrows() throws IOException {
        final Path file = tempDir.resolve("token.json");
        Files.writeString(file, "not json", StandardCharsets.UTF_8);
        assertThrows(IOException.class, () -> new TokenStore(file).load());
    }

    @Test
    void unsupportedVersionThrows() throws IOException {
        final Path file = tempDir.resolve("token.json");
        Files.writeString(file, """
            {"version": 99, "apiBaseUrl": "x", "username": "u", "accessToken": "a",
             "profileId": "e4b5463c-04dc-4bf3-b2c4-4fca100d8269", "profileName": "p"}
            """, StandardCharsets.UTF_8);
        assertThrows(IOException.class, () -> new TokenStore(file).load());
    }

    @Test
    void missingRequiredFieldThrows() throws IOException {
        final Path file = tempDir.resolve("token.json");
        Files.writeString(file, """
            {"version": 1, "apiBaseUrl": "x", "username": "u",
             "profileId": "e4b5463c-04dc-4bf3-b2c4-4fca100d8269", "profileName": "p"}
            """, StandardCharsets.UTF_8);
        assertThrows(IOException.class, () -> new TokenStore(file).load());
    }

    @Test
    void acceptsDashlessProfileId() throws IOException {
        final Path file = tempDir.resolve("token.json");
        Files.writeString(file, """
            {"version": 1, "apiBaseUrl": "x", "username": "u", "accessToken": "a",
             "profileId": "e4b5463c04dc4bf3b2c44fca100d8269", "profileName": "p", "authenticatedAt": 5}
            """, StandardCharsets.UTF_8);

        final TokenStore.PersistedToken token = new TokenStore(file).load().orElseThrow();

        assertEquals(PROFILE_ID, token.profileId());
        assertEquals(5L, token.authenticatedAtMillis());
    }

    @Test
    void deleteRemovesFile() throws IOException {
        final TokenStore store = new TokenStore(tempDir.resolve("token.json"));
        store.save(token());
        assertTrue(Files.isRegularFile(store.path()));

        store.delete();

        assertFalse(Files.exists(store.path()));
    }

    private static TokenStore.PersistedToken token() {
        return new TokenStore.PersistedToken(
            "https://login.example.com/authlib-injector",
            "directly",
            "access-token-1",
            "client-token-1",
            PROFILE_ID,
            "directly",
            System.currentTimeMillis());
    }
}
