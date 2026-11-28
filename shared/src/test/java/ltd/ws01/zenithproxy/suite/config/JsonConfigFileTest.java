package ltd.ws01.zenithproxy.suite.config;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermission;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 共享配置文件工具：默认值生成、原子保存、热重载。
 */
class JsonConfigFileTest {

    @TempDir
    Path tempDir;

    /** 只用于测试的普通 POJO。 */
    public static final class Sample {
        public boolean enabled = true;
        public String name = "";
        public int retries = 3;

        public Sample() {}
    }

    @Test
    void createsFileWithDefaultsWhenMissing() throws IOException {
        final Path file = tempDir.resolve("external-auth").resolve("config.json");
        final JsonConfigFile<Sample> store = new JsonConfigFile<>(file, Sample.class);

        final Sample loaded = store.loadOrCreate(Sample::new);

        assertTrue(loaded.enabled);
        assertEquals(3, loaded.retries);
        assertTrue(Files.isRegularFile(file));
        assertTrue(Files.readString(file).contains("\"retries\": 3"));
    }

    @Test
    void saveAndLoadRoundTrip() throws IOException {
        final Path file = tempDir.resolve("config.json");
        final JsonConfigFile<Sample> store = new JsonConfigFile<>(file, Sample.class);
        store.loadOrCreate(Sample::new);

        final Sample changed = new Sample();
        changed.enabled = false;
        changed.name = "changed";
        changed.retries = 9;
        store.save(changed);

        final Sample loaded = new JsonConfigFile<>(file, Sample.class).loadOrCreate(Sample::new);
        assertFalse(loaded.enabled);
        assertEquals("changed", loaded.name);
        assertEquals(9, loaded.retries);
    }

    @Test
    void savedFileIsOwnerOnlyOnPosix() throws IOException {
        final Path file = tempDir.resolve("config.json");
        final JsonConfigFile<Sample> store = new JsonConfigFile<>(file, Sample.class);
        store.loadOrCreate(Sample::new);
        try {
            final Set<PosixFilePermission> permissions = Files.getPosixFilePermissions(file);
            assertFalse(permissions.contains(PosixFilePermission.GROUP_READ), permissions.toString());
            assertFalse(permissions.contains(PosixFilePermission.OTHERS_READ), permissions.toString());
        } catch (final UnsupportedOperationException ignored) {
            // 非 POSIX 文件系统
        }
    }

    @Test
    void invalidJsonFailsWithReadableError() throws IOException {
        final Path file = tempDir.resolve("config.json");
        Files.writeString(file, "{ not json");

        final IOException error = assertThrows(IOException.class,
            () -> new JsonConfigFile<>(file, Sample.class).loadOrCreate(Sample::new));

        assertTrue(error.getMessage().contains("invalid JSON"), error.getMessage());
    }

    @Test
    void watcherReloadsExternalChange() throws Exception {
        final Path dir = tempDir.resolve("external-auth");
        final Path file = dir.resolve("config.json");
        final JsonConfigFile<Sample> store = new JsonConfigFile<>(file, Sample.class);
        store.loadOrCreate(Sample::new);

        final CountDownLatch latch = new CountDownLatch(1);
        final AtomicReference<Sample> seen = new AtomicReference<>();
        final AtomicReference<Exception> failure = new AtomicReference<>();
        store.watch(
            config -> {
                seen.set(config);
                latch.countDown();
            },
            failure::set
        );

        // watch() 同步完成注册，这里直接覆盖即可（去抖 200ms 后读取）
        Files.writeString(file, """
            {"enabled": false, "name": "from-editor", "retries": 42}
            """);

        assertTrue(latch.await(5, TimeUnit.SECONDS),
            () -> "watcher did not fire: " + failure.get());
        assertNotNull(seen.get());
        assertFalse(seen.get().enabled);
        assertEquals("from-editor", seen.get().name);
        assertEquals(42, seen.get().retries);
    }

    @Test
    void watcherIgnoresInvalidJsonAndStaysAlive() throws Exception {
        final Path file = tempDir.resolve("config.json");
        final JsonConfigFile<Sample> store = new JsonConfigFile<>(file, Sample.class);
        store.loadOrCreate(Sample::new);

        final CountDownLatch errorLatch = new CountDownLatch(1);
        final CountDownLatch goodLatch = new CountDownLatch(1);
        final AtomicReference<Exception> failure = new AtomicReference<>();
        store.watch(
            config -> {
                if ("valid".equals(config.name)) goodLatch.countDown();
            },
            e -> {
                failure.set(e);
                errorLatch.countDown();
            }
        );

        Files.writeString(file, "{ broken");
        assertTrue(errorLatch.await(5, TimeUnit.SECONDS),
            () -> "expected a parse error, got: " + failure.get());

        // 修好之后仍然能重载，说明监听线程没被异常杀掉
        Files.writeString(file, """
            {"name": "valid"}
            """);
        assertTrue(goodLatch.await(5, TimeUnit.SECONDS), "watcher stopped after a parse error");
    }
}
