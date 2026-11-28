package ltd.ws01.zenithproxy;

import ltd.ws01.zenithproxy.auth.TokenStore;
import ltd.ws01.zenithproxy.suite.config.JsonConfigFile;
import ltd.ws01.zenithproxy.suite.config.PluginPaths;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/**
 * 外置登录插件的配置存储。
 *
 * <p>路径：{@code config/external-auth/config.json}（token 在同目录 {@code token.json}）。
 * 不使用 {@code PluginAPI.registerConfig}，因为它的路径写死在
 * {@code plugins/config/<name>.json}，无法满足「所有插件配置集中到根目录 config/」。
 *
 * <p>职责：
 * <ul>
 *   <li>首次启动生成默认配置；</li>
 *   <li>原子保存（见 {@link JsonConfigFile}）；</li>
 *   <li>把 0.6.0 及以前的 {@code plugins/config/...} 一次性复制到新位置（旧文件保留）；</li>
 *   <li>注册配置文件监听，实现保存即生效。</li>
 * </ul>
 */
public final class ExternalAuthConfigStore {

    /** 0.6.0 及以前的配置路径，只用于迁移。 */
    private static final Path LEGACY_CONFIG =
        Path.of("plugins", "config", BuildConstants.PLUGIN_ID + ".json");

    private final JsonConfigFile<ExternalAuthConfig> file;
    private final Path tokenFile;
    private final Path legacyConfig;
    private final Path legacyToken;

    public ExternalAuthConfigStore() {
        this(PluginPaths.configFile(BuildConstants.PLUGIN_ID), TokenStore.defaultPath(),
            LEGACY_CONFIG, TokenStore.legacyPath());
    }

    ExternalAuthConfigStore(final Path configFile, final Path tokenFile) {
        this(configFile, tokenFile, LEGACY_CONFIG, TokenStore.legacyPath());
    }

    ExternalAuthConfigStore(final Path configFile,
                            final Path tokenFile,
                            final Path legacyConfig,
                            final Path legacyToken) {
        this.file = new JsonConfigFile<>(configFile, ExternalAuthConfig.class);
        this.tokenFile = tokenFile.toAbsolutePath().normalize();
        this.legacyConfig = legacyConfig;
        this.legacyToken = legacyToken;
    }

    /** 配置文件绝对路径（日志 / status 使用）。 */
    public Path path() {
        return file.file();
    }

    /** token 缓存绝对路径。 */
    public Path tokenPath() {
        return tokenFile;
    }

    /**
     * 把旧路径的配置/token 复制到新路径。只在新文件不存在且旧文件存在时执行；
     * 不删除旧文件，方便回滚。
     *
     * @return 实际复制的新路径列表（可能为空）
     */
    public List<Path> migrateLegacyFiles() throws IOException {
        final List<Path> migrated = new ArrayList<>(2);
        if (Files.isRegularFile(legacyConfig) && !Files.exists(path())) {
            copyLegacy(legacyConfig, path());
            migrated.add(path());
        }
        if (Files.isRegularFile(legacyToken) && !Files.exists(tokenFile)) {
            copyLegacy(legacyToken, tokenFile);
            migrated.add(tokenFile);
        }
        return migrated;
    }

    /**
     * 读取配置；文件不存在时生成默认配置并落盘。
     *
     * @throws IOException 文件不可读 / JSON 非法 / 写入失败
     */
    public ExternalAuthConfig load() throws IOException {
        return file.loadOrCreate(ExternalAuthConfig::new);
    }

    /** 原子保存当前配置。 */
    public void save(final ExternalAuthConfig config) throws IOException {
        file.save(config);
    }

    /**
     * 监听配置文件；保存后自动把新解析出的对象交给 {@code onChange}。
     *
     * @param onChange 新配置（调用方负责校验与字段覆盖）
     * @param onError  读取 / 解析 / 回调失败
     */
    public void watch(final Consumer<ExternalAuthConfig> onChange, final Consumer<Exception> onError) {
        file.watch(onChange, onError);
    }

    private static void copyLegacy(final Path from, final Path to) throws IOException {
        final Path parent = to.getParent();
        if (parent != null) Files.createDirectories(parent);
        Files.copy(from, to, StandardCopyOption.REPLACE_EXISTING);
        try {
            Files.setPosixFilePermissions(to, PosixFilePermissions.fromString("rw-------"));
        } catch (final UnsupportedOperationException | IOException ignored) {
            // Windows / 非 POSIX：只能依赖目录权限
        }
    }
}
