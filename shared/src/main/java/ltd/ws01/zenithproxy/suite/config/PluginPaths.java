package ltd.ws01.zenithproxy.suite.config;

import java.nio.file.Path;
import java.util.Objects;
import java.util.regex.Pattern;

/**
 * 本仓库统一的插件配置路径约定：
 *
 * <pre>
 * &lt;工作目录&gt;/config/&lt;plugin-id&gt;/config.json
 * &lt;工作目录&gt;/config/&lt;plugin-id&gt;/token.json
 * </pre>
 *
 * <p>默认根目录是相对于进程工作目录的 {@code config}，与 ZenithProxy 的
 * {@code config.json}、{@code plugins/} 同级。容器或测试可以用环境变量
 * {@value #CONFIG_ROOT_ENV} 整体覆盖。
 *
 * <p><b>为什么不用 {@code PluginAPI.registerConfig}：</b>
 * ZenithProxy 把插件配置路径写死在 {@code plugins/config/<name>.json}
 * （{@code PluginManager#resolveConfigFile}），没有目录参数。
 * 本仓库希望所有插件配置集中到根目录 {@code config/} 下，所以由插件自己读写。
 */
public final class PluginPaths {

    /** 覆盖配置根目录的环境变量；空值视为未设置。 */
    public static final String CONFIG_ROOT_ENV = "ZP_PLUGIN_CONFIG_DIR";

    /** 与 {@code PluginInfo.ID_PATTERN_STRING} 保持一致，防止路径穿越。 */
    private static final Pattern PLUGIN_ID = Pattern.compile("[a-z][a-z0-9-_]{0,63}");

    private PluginPaths() {}

    /** 配置根目录，默认 {@code config}（相对工作目录）。 */
    public static Path configRoot() {
        final String override = System.getenv(CONFIG_ROOT_ENV);
        return override == null || override.isBlank() ? Path.of("config") : Path.of(override.trim());
    }

    /** 某个插件的配置目录：{@code <root>/<plugin-id>}。 */
    public static Path pluginDir(final String pluginId) {
        return configRoot().resolve(requireValidId(pluginId));
    }

    /** 插件主配置：{@code <root>/<plugin-id>/config.json}。 */
    public static Path configFile(final String pluginId) {
        return pluginDir(pluginId).resolve("config.json");
    }

    /** 插件目录下的任意文件（文件名不能带路径分隔符）。 */
    public static Path file(final String pluginId, final String fileName) {
        Objects.requireNonNull(fileName, "fileName");
        if (fileName.isBlank() || fileName.contains("/") || fileName.contains("\\")
            || fileName.equals(".") || fileName.equals("..")) {
            throw new IllegalArgumentException("invalid config file name: " + fileName);
        }
        return pluginDir(pluginId).resolve(fileName);
    }

    /** token / 凭证缓存：{@code <root>/<plugin-id>/token.json}。 */
    public static Path tokenFile(final String pluginId) {
        return file(pluginId, "token.json");
    }

    private static String requireValidId(final String pluginId) {
        Objects.requireNonNull(pluginId, "pluginId");
        if (!PLUGIN_ID.matcher(pluginId).matches()) {
            throw new IllegalArgumentException("invalid plugin id: " + pluginId);
        }
        return pluginId;
    }
}
