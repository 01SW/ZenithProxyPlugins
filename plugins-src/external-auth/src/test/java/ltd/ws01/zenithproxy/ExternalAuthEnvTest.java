package ltd.ws01.zenithproxy;

import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 纯环境变量配置：覆盖优先级、空值忽略、非法值告警。
 */
class ExternalAuthEnvTest {

    @Test
    void overridesEveryField() {
        final ExternalAuthConfig base = new ExternalAuthConfig();
        base.apiBaseUrl = "https://old.example.com";
        base.username = "Old";
        base.password = "old-password";

        final ExternalAuthEnv.Result result = ExternalAuthEnv.apply(base, Map.of(
            ExternalAuthEnv.ENABLED, "false",
            ExternalAuthEnv.API_URL, "https://new.example.com/authlib-injector",
            ExternalAuthEnv.USERNAME, "Alice",
            ExternalAuthEnv.PASSWORD, "new-password",
            ExternalAuthEnv.CLIENT_TOKEN, "client-token",
            ExternalAuthEnv.HTTP_TIMEOUT_SECONDS, "3",
            ExternalAuthEnv.AUTO_REFRESH_TOKEN, "false",
            ExternalAuthEnv.PERSIST_TOKEN, "false",
            ExternalAuthEnv.USE_CONNECTION_PROXY, "true",
            ExternalAuthEnv.LOG_LOGIN_PACKETS, "false"
        ));

        final ExternalAuthConfig config = result.config();
        assertFalse(config.enabled);
        assertEquals("https://new.example.com/authlib-injector", config.apiBaseUrl);
        assertEquals("Alice", config.username);
        assertEquals("new-password", config.password);
        assertEquals("client-token", config.clientToken);
        assertEquals(3, config.httpTimeoutSeconds);
        assertFalse(config.autoRefreshToken);
        assertFalse(config.persistToken);
        assertTrue(config.useConnectionProxy);
        assertFalse(config.logLoginPackets);
        assertEquals(10, result.overridden().size());
        assertTrue(result.warnings().isEmpty());
    }

    @Test
    void blankEnvironmentValuesAreIgnored() {
        final ExternalAuthConfig base = configWithDefaults();

        final ExternalAuthEnv.Result result = ExternalAuthEnv.apply(base, Map.of(
            ExternalAuthEnv.ENABLED, "  ",
            ExternalAuthEnv.API_URL, "",
            ExternalAuthEnv.USERNAME, " ",
            ExternalAuthEnv.PASSWORD, "",
            ExternalAuthEnv.CLIENT_TOKEN, "",
            ExternalAuthEnv.HTTP_TIMEOUT_SECONDS, "",
            ExternalAuthEnv.AUTO_REFRESH_TOKEN, "",
            ExternalAuthEnv.PERSIST_TOKEN, "",
            ExternalAuthEnv.USE_CONNECTION_PROXY, "",
            ExternalAuthEnv.LOG_LOGIN_PACKETS, ""
        ));

        assertEquals("https://base.example.com", result.config().apiBaseUrl);
        assertEquals("Base", result.config().username);
        assertEquals("base-password", result.config().password);
        assertEquals(7, result.config().httpTimeoutSeconds);
        assertTrue(result.overridden().isEmpty());
        assertTrue(result.warnings().isEmpty());
    }

    @Test
    void invalidBooleanAndTimeoutFallBackWithWarnings() {
        final ExternalAuthConfig base = configWithDefaults();

        final ExternalAuthEnv.Result result = ExternalAuthEnv.apply(base, Map.of(
            ExternalAuthEnv.AUTO_REFRESH_TOKEN, "maybe",
            ExternalAuthEnv.HTTP_TIMEOUT_SECONDS, "abc"
        ));

        assertTrue(result.config().autoRefreshToken, "base value must be kept");
        assertEquals(7, result.config().httpTimeoutSeconds, "base value must be kept");
        assertEquals(2, result.warnings().size());
        assertTrue(result.warnings().stream().anyMatch(w -> w.contains(ExternalAuthEnv.AUTO_REFRESH_TOKEN)));
        assertTrue(result.warnings().stream().anyMatch(w -> w.contains(ExternalAuthEnv.HTTP_TIMEOUT_SECONDS)));
    }

    @Test
    void timeoutMustBePositive() {
        final ExternalAuthConfig base = configWithDefaults();

        final ExternalAuthEnv.Result result = ExternalAuthEnv.apply(base, Map.of(
            ExternalAuthEnv.HTTP_TIMEOUT_SECONDS, "0"
        ));

        assertEquals(7, result.config().httpTimeoutSeconds);
        assertEquals(1, result.warnings().size());
    }

    @Test
    void passwordIsNotTrimmed() {
        final ExternalAuthEnv.Result result = ExternalAuthEnv.apply(new ExternalAuthConfig(), Map.of(
            ExternalAuthEnv.PASSWORD, "  pass with spaces  "
        ));

        assertEquals("  pass with spaces  ", result.config().password);
        assertTrue(result.overridden().contains(ExternalAuthEnv.PASSWORD));
    }

    @Test
    void booleanAliases() {
        for (final String yes : new String[]{"true", "1", "yes", "on", "TRUE"}) {
            final ExternalAuthConfig config = ExternalAuthEnv.apply(new ExternalAuthConfig(), Map.of(
                ExternalAuthEnv.PERSIST_TOKEN, yes
            )).config();
            assertTrue(config.persistToken, yes);
        }
        for (final String no : new String[]{"false", "0", "no", "off", "FALSE"}) {
            final ExternalAuthConfig config = ExternalAuthEnv.apply(new ExternalAuthConfig(), Map.of(
                ExternalAuthEnv.PERSIST_TOKEN, no
            )).config();
            assertFalse(config.persistToken, no);
        }
    }

    @Test
    void noEnvironmentReturnsCopy() {
        final ExternalAuthConfig base = configWithDefaults();

        final ExternalAuthEnv.Result result = ExternalAuthEnv.apply(base, Map.of());

        assertNotSame(base, result.config());
        assertEquals(base.apiBaseUrl, result.config().apiBaseUrl);
        assertEquals(base.username, result.config().username);
        assertTrue(result.overridden().isEmpty());
        assertTrue(result.warnings().isEmpty());
    }

    private static ExternalAuthConfig configWithDefaults() {
        final ExternalAuthConfig config = new ExternalAuthConfig();
        config.apiBaseUrl = "https://base.example.com";
        config.username = "Base";
        config.password = "base-password";
        config.httpTimeoutSeconds = 7;
        config.autoRefreshToken = true;
        config.persistToken = true;
        return config;
    }
}
