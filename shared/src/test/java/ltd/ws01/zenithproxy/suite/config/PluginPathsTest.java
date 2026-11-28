package ltd.ws01.zenithproxy.suite.config;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PluginPathsTest {

    @Test
    void buildsPerPluginPaths() {
        assertTrue(PluginPaths.configFile("external-auth").endsWith(
            java.nio.file.Path.of("config", "external-auth", "config.json")));
        assertTrue(PluginPaths.tokenFile("external-auth").endsWith(
            java.nio.file.Path.of("config", "external-auth", "token.json")));
    }

    @Test
    void rejectsPathTraversal() {
        assertThrows(IllegalArgumentException.class, () -> PluginPaths.pluginDir("../etc"));
        assertThrows(IllegalArgumentException.class, () -> PluginPaths.pluginDir("ExternalAuth"));
        assertThrows(IllegalArgumentException.class, () -> PluginPaths.file("external-auth", "../config.json"));
        assertThrows(IllegalArgumentException.class, () -> PluginPaths.file("external-auth", "a/b.json"));
    }

    @Test
    void supportsOverrideRoot() {
        // 只验证拼接规则；真正的环境变量覆盖需要独立进程，见 docs/config.md。
        assertEquals("external-auth", PluginPaths.pluginDir("external-auth").getFileName().toString());
    }
}
