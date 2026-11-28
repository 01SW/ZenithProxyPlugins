package ltd.ws01.zenithproxy;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 环境变量覆盖层，便于 Docker / 容器在不修改 JSON 的前提下配置插件。
 *
 * <p><b>优先级</b>：非空环境变量 &gt; `plugins/config/external-auth.json`。
 * 只对<b>有效配置</b>做覆盖，不会把环境变量写回 JSON（密码尤其不应该被落盘）。
 *
 * <p>空字符串 / 仅空白的字符串变量视为未设置（密码例外：不做 trim）；
 * 布尔值接受 {@code true/false/1/0/yes/no/on/off}，非法值会被忽略并产生 warning。
 *
 * <p>独立于代理进程、接受任意 {@code Map}，便于单元测试。
 */
public final class ExternalAuthEnv {

    public static final String ENABLED = "ZP_EXT_AUTH_ENABLED";
    public static final String API_URL = "ZP_EXT_AUTH_API_URL";
    public static final String USERNAME = "ZP_EXT_AUTH_USERNAME";
    public static final String PASSWORD = "ZP_EXT_AUTH_PASSWORD";
    public static final String CLIENT_TOKEN = "ZP_EXT_AUTH_CLIENT_TOKEN";
    public static final String HTTP_TIMEOUT_SECONDS = "ZP_EXT_AUTH_HTTP_TIMEOUT_SECONDS";
    public static final String AUTO_REFRESH_TOKEN = "ZP_EXT_AUTH_AUTO_REFRESH_TOKEN";
    public static final String PERSIST_TOKEN = "ZP_EXT_AUTH_PERSIST_TOKEN";
    public static final String USE_CONNECTION_PROXY = "ZP_EXT_AUTH_USE_CONNECTION_PROXY";
    public static final String LOG_LOGIN_PACKETS = "ZP_EXT_AUTH_LOG_LOGIN_PACKETS";

    public record Result(
        ExternalAuthConfig config,
        List<String> overridden,
        List<String> warnings
    ) {}

    private ExternalAuthEnv() {}

    public static Result applySystemEnv(final ExternalAuthConfig base) {
        return apply(base, System.getenv());
    }

    /**
     * @param base 配置文件里的原始值（不会被修改）
     * @param env  环境变量；null 视为空
     */
    public static Result apply(final ExternalAuthConfig base, final Map<String, String> env) {
        final ExternalAuthConfig config = copy(base);
        final List<String> overridden = new ArrayList<>();
        final List<String> warnings = new ArrayList<>();
        if (env == null) return new Result(config, overridden, warnings);

        final String enabled = value(env, ENABLED);
        if (enabled != null) {
            final Boolean parsed = parseBoolean(enabled);
            if (parsed == null) {
                warnings.add("ignoring invalid " + ENABLED + "='" + enabled + "'");
            } else {
                config.enabled = parsed;
                overridden.add(ENABLED);
            }
        }

        final String apiUrl = value(env, API_URL);
        if (apiUrl != null) {
            config.apiBaseUrl = apiUrl;
            overridden.add(API_URL);
        }
        final String username = value(env, USERNAME);
        if (username != null) {
            config.username = username;
            overridden.add(USERNAME);
        }
        final String password = nonEmpty(env, PASSWORD);
        if (password != null) {
            config.password = password;
            overridden.add(PASSWORD);
        }
        final String clientToken = value(env, CLIENT_TOKEN);
        if (clientToken != null) {
            config.clientToken = clientToken;
            overridden.add(CLIENT_TOKEN);
        }

        final String timeout = value(env, HTTP_TIMEOUT_SECONDS);
        if (timeout != null) {
            try {
                final int seconds = Integer.parseInt(timeout);
                if (seconds < 1) {
                    warnings.add("ignoring " + HTTP_TIMEOUT_SECONDS + "=" + seconds + " (must be >= 1)");
                } else {
                    config.httpTimeoutSeconds = seconds;
                    overridden.add(HTTP_TIMEOUT_SECONDS);
                }
            } catch (final NumberFormatException e) {
                warnings.add("ignoring invalid " + HTTP_TIMEOUT_SECONDS + "='" + timeout + "'");
            }
        }

        applyBoolean(env, AUTO_REFRESH_TOKEN, overridden, warnings, value -> config.autoRefreshToken = value);
        applyBoolean(env, PERSIST_TOKEN, overridden, warnings, value -> config.persistToken = value);
        applyBoolean(env, USE_CONNECTION_PROXY, overridden, warnings, value -> config.useConnectionProxy = value);
        applyBoolean(env, LOG_LOGIN_PACKETS, overridden, warnings, value -> config.logLoginPackets = value);

        return new Result(config, List.copyOf(overridden), List.copyOf(warnings));
    }

    /** 环境变量是否设置了密码（用于日志/状态，不暴露值）。 */
    public static boolean passwordFromEnv() {
        return nonEmpty(System.getenv(), PASSWORD) != null;
    }

    private interface BooleanSetter {
        void set(boolean value);
    }

    private static void applyBoolean(
        final Map<String, String> env,
        final String key,
        final List<String> overridden,
        final List<String> warnings,
        final BooleanSetter setter
    ) {
        final String raw = value(env, key);
        if (raw == null) return;
        final Boolean parsed = parseBoolean(raw);
        if (parsed == null) {
            warnings.add("ignoring invalid " + key + "='" + raw + "'");
            return;
        }
        setter.set(parsed);
        overridden.add(key);
    }

    private static Boolean parseBoolean(final String raw) {
        return switch (raw.toLowerCase(Locale.ROOT)) {
            case "true", "1", "yes", "on" -> true;
            case "false", "0", "no", "off" -> false;
            default -> null;
        };
    }

    private static String value(final Map<String, String> env, final String key) {
        final String raw = env.get(key);
        if (raw == null) return null;
        final String trimmed = raw.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private static String nonEmpty(final Map<String, String> env, final String key) {
        final String raw = env.get(key);
        return raw == null || raw.isEmpty() ? null : raw;
    }

    private static ExternalAuthConfig copy(final ExternalAuthConfig base) {
        final ExternalAuthConfig config = new ExternalAuthConfig();
        if (base == null) return config;
        config.enabled = base.enabled;
        config.apiBaseUrl = base.apiBaseUrl;
        config.username = base.username;
        config.password = base.password;
        config.clientToken = base.clientToken;
        config.httpTimeoutSeconds = base.httpTimeoutSeconds;
        config.autoRefreshToken = base.autoRefreshToken;
        config.persistToken = base.persistToken;
        config.useConnectionProxy = base.useConnectionProxy;
        config.logLoginPackets = base.logLoginPackets;
        return config;
    }
}
