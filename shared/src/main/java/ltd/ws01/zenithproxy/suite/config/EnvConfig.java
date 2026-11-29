package ltd.ws01.zenithproxy.suite.config;

/**
 * 从环境变量读取配置覆盖值，供 Docker / systemd 等无文件场景使用。
 *
 * <p>空字符串视为未设置；非法数字/布尔值返回 {@code null}，调用方保留文件值。
 */
public final class EnvConfig {

    private EnvConfig() {}

    public static String string(final String name) {
        final String value = System.getenv(name);
        if (value == null || value.isBlank()) return null;
        return value.trim();
    }

    public static Integer integer(final String name) {
        final String value = string(name);
        if (value == null) return null;
        try {
            return Integer.valueOf(value);
        } catch (final NumberFormatException e) {
            return null;
        }
    }

    public static Boolean bool(final String name) {
        final String value = string(name);
        if (value == null) return null;
        return switch (value.toLowerCase()) {
            case "true", "1", "yes", "on" -> Boolean.TRUE;
            case "false", "0", "no", "off" -> Boolean.FALSE;
            default -> null;
        };
    }
}
