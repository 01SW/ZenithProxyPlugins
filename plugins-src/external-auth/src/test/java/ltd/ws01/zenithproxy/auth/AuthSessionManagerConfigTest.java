package ltd.ws01.zenithproxy.auth;

import ltd.ws01.zenithproxy.ExternalAuthConfig;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 配置预检：{@code extauth reload} 依赖它判断「新配置能不能直接覆盖」。
 */
class AuthSessionManagerConfigTest {

    private static ExternalAuthConfig validConfig() {
        final ExternalAuthConfig config = new ExternalAuthConfig();
        config.apiBaseUrl = "https://drasl.example.com/authlib-injector";
        config.username = "Alice";
        config.password = "secret";
        return config;
    }

    @Test
    void validConfigHasNoProblem() {
        assertNull(AuthSessionManager.configurationProblem(validConfig()));
    }

    @Test
    void missingApiBase() {
        final ExternalAuthConfig config = validConfig();
        config.apiBaseUrl = "";
        assertEquals("apiBaseUrl is empty", AuthSessionManager.configurationProblem(config));
    }

    @Test
    void invalidApiBase() {
        final ExternalAuthConfig config = validConfig();
        config.apiBaseUrl = "drasl.example.com";
        assertTrue(AuthSessionManager.configurationProblem(config).contains("absolute http(s) URL"));
    }

    @Test
    void missingUsername() {
        final ExternalAuthConfig config = validConfig();
        config.username = "  ";
        assertEquals("username is empty", AuthSessionManager.configurationProblem(config));
    }

    @Test
    void invalidTimeout() {
        final ExternalAuthConfig config = validConfig();
        config.httpTimeoutSeconds = 0;
        assertEquals("httpTimeoutSeconds must be >= 1", AuthSessionManager.configurationProblem(config));
    }
}
