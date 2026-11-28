package ltd.ws01.zenithproxy;

import com.google.gson.Gson;
import com.google.gson.JsonSyntaxException;
import ltd.ws01.zenithproxy.suite.config.PluginPaths;

import java.io.IOException;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * 从磁盘重新读取插件配置（{@code extauth reload} 与文件热重载）。
 *
 * <p>与 {@code PluginManager} 的加载不同，这里<b>不替换配置实例</b>：
 * 插件持有稳定实例用于后续保存，如果换成新对象，热重载与命令保存会互相覆盖，
 * 造成配置分叉。所以只做字段覆盖。
 *
 * <p>解析器刻意用自己的 Gson，而不是 {@code Globals.GSON}：
 * 配置字段全是基础类型，不需要代理进程的适配器，也让这个类可以独立单元测试。
 */
public final class ExternalAuthConfigLoader {

    private static final Gson GSON = new Gson();

    /** {@code config/<plugin_id>/config.json}，与 {@link PluginPaths} 的约定一致。 */
    public static final Path DEFAULT_PATH = PluginPaths.configFile(BuildConstants.PLUGIN_ID);

    private ExternalAuthConfigLoader() {}

    /**
     * @throws IOException 文件读不了、JSON 非法或内容为空
     */
    public static ExternalAuthConfig read(final Path path) throws IOException {
        try (Reader reader = Files.newBufferedReader(path, StandardCharsets.UTF_8)) {
            final ExternalAuthConfig config = GSON.fromJson(reader, ExternalAuthConfig.class);
            if (config == null) {
                throw new IOException("config file is empty: " + path);
            }
            return config;
        } catch (final JsonSyntaxException e) {
            throw new IOException("invalid JSON in " + path + ": " + e.getMessage(), e);
        }
    }

    /**
     * 把新读取的配置逐字段覆盖到 PluginManager 持有的实例上。
     *
     * <p>缺字段的 JSON 由 Gson 保留 Java 默认值，所以旧配置里没写的字段会回到默认值——
     * 这与"重启后加载"的语义一致。
     */
    public static void copyInto(final ExternalAuthConfig target, final ExternalAuthConfig source) {
        target.enabled = source.enabled;
        target.apiBaseUrl = source.apiBaseUrl;
        target.username = source.username;
        target.password = source.password;
        target.clientToken = source.clientToken;
        target.httpTimeoutSeconds = source.httpTimeoutSeconds;
        target.autoRefreshToken = source.autoRefreshToken;
        target.persistToken = source.persistToken;
        target.useConnectionProxy = source.useConnectionProxy;
        target.logLoginPackets = source.logLoginPackets;
    }
}
