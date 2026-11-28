package ltd.ws01.zenithproxy;

import com.zenith.plugin.api.Plugin;
import com.zenith.plugin.api.PluginAPI;
import com.zenith.plugin.api.ZenithProxyPlugin;
import ltd.ws01.zenithproxy.auth.AuthSessionManager;
import ltd.ws01.zenithproxy.command.ExternalAuthCommand;
import ltd.ws01.zenithproxy.module.ExternalAuthModule;
import net.kyori.adventure.text.logger.slf4j.ComponentLogger;

import java.io.IOException;
import java.nio.file.Path;

/**
 * 插件入口。
 *
 * <p>ZenithProxy 在 {@code Proxy#start()} 中、登录之前调用 {@code PLUGIN_MANAGER.initialize()}，
 * 所以在 {@link #onLoad} 里注册的模块与 codec 一定早于第一次登录生效。
 *
 * <p>加载顺序（不能变）：
 * <ol>
 *   <li>读取 {@code config/external-auth/config.json}（首次自动生成，并迁移旧路径）</li>
 *   <li>创建 {@link AuthSessionManager}</li>
 *   <li>{@code registerModule} —— 注册 codec（{@code Module#enable()} 里完成）</li>
 *   <li>{@code registerCommand}</li>
 *   <li>注册配置文件监听 —— 保存 JSON 即热重载</li>
 *   <li>{@link AuthSessionManager#applyStartupIdentity} —— 必须在第一次 {@code logIn()} 前，
 *       否则本次登录带的是旧的名字 / UUID</li>
 *   <li>{@link AuthSessionManager#restorePersistedToken} —— 有缓存就覆盖身份，跳过 authenticate</li>
 *   <li>{@link AuthSessionManager#warmUpAsync} —— 没缓存时后台认证，把延迟和配置错误提前暴露</li>
 * </ol>
 */
@Plugin(
    id = BuildConstants.PLUGIN_ID,
    version = BuildConstants.VERSION,
    description = "External (Yggdrasil / authlib-injector) authentication for ZenithProxy",
    url = "https://git.ws01.ltd/ws01/ZenithProxyPlugins",
    authors = {"ws01"},
    mcVersions = {BuildConstants.MC_VERSION}
)
public class ExternalAuthPlugin implements ZenithProxyPlugin {

    /** 插件专属 logger（由 PluginAPI 提供，自动带上插件 id 前缀）。 */
    public static ComponentLogger LOG;

    /** 插件配置实例（稳定对象；热重载只覆盖字段，不替换引用）。 */
    public static ExternalAuthConfig CONFIG;

    /** 配置文件读写 / 迁移 / 监听。 */
    public static ExternalAuthConfigStore CONFIG_STORE;

    /** 进程内唯一的外部认证会话（懒认证 + token 缓存 + join 重试）。 */
    public static AuthSessionManager AUTH;

    @Override
    public void onLoad(final PluginAPI pluginAPI) {
        LOG = pluginAPI.getLogger();
        LOG.info("ZenithProxyExternalAuth {} loading (MC {})", BuildConstants.VERSION, BuildConstants.MC_VERSION);

        // 1) 配置：先迁移旧路径，再读；读失败不能阻止插件加载，否则用户连 status 都看不到。
        CONFIG_STORE = new ExternalAuthConfigStore();
        try {
            for (final Path migrated : CONFIG_STORE.migrateLegacyFiles()) {
                LOG.info("external auth: migrated legacy file to {}", migrated);
            }
        } catch (final IOException e) {
            LOG.warn("external auth: failed to migrate legacy config: {}", e.getMessage());
        }
        try {
            CONFIG = CONFIG_STORE.load();
        } catch (final IOException e) {
            LOG.error("external auth: failed to load {}: {}; using in-memory defaults until the file is fixed",
                CONFIG_STORE.path(), e.getMessage());
            CONFIG = new ExternalAuthConfig();
        }

        // 2) 会话 + 环境变量覆盖层
        AUTH = new AuthSessionManager();
        AUTH.refreshEffectiveConfig();

        // 3) 模块 / 命令：始终注册；enabled=false 时由业务逻辑 passthrough，运行期才能重新打开
        pluginAPI.registerModule(new ExternalAuthModule());
        pluginAPI.registerCommand(new ExternalAuthCommand());

        // 4) 配置文件监听：保存即生效（非法内容会被拒绝，保留上一份可用配置）
        CONFIG_STORE.watch(
            fresh -> {
                try {
                    AUTH.applyConfig(fresh, "file change");
                } catch (final Exception e) {
                    LOG.warn("external auth: config change rejected: {}", e.getMessage());
                }
            },
            e -> LOG.warn("external auth: config watcher: {}", e.getMessage())
        );

        // 5) 配置问题只提示一次，不要在每次登录时刷屏
        if (AUTH.isEnabled()) {
            final String problem = AUTH.configurationProblem();
            if (problem != null) {
                LOG.warn("external auth is enabled but not usable yet: {}. "
                    + "Edit {} (apiBaseUrl / username / password), "
                    + "or set ZP_EXT_AUTH_API_URL / ZP_EXT_AUTH_USERNAME / ZP_EXT_AUTH_PASSWORD; "
                    + "changes are picked up automatically, or run `extauth reload`. "
                    + "The plugin will leave authentication to ZenithProxy until this is fixed.",
                    problem, CONFIG_STORE.path());
            } else {
                final ExternalAuthConfig effective = AUTH.config();
                // 顺序：先按配置对齐身份，再让恢复的 token 覆盖成真实档案名，最后才认证
                AUTH.applyStartupIdentity();
                AUTH.restorePersistedToken();
                LOG.info("external auth: api={} username={} timeout={}s proxy={} config={} tokenFile={}",
                    AUTH.normalizedApiBaseUrl(), effective.username, effective.httpTimeoutSeconds,
                    AUTH.proxyDescription(), CONFIG_STORE.path(),
                    effective.persistToken ? AUTH.tokenPath() : "off");
                final String proxyProblem = AUTH.proxyProblem();
                if (proxyProblem != null) LOG.warn("external auth: {}", proxyProblem);
                final String proxyWarning = AUTH.proxyWarning();
                if (proxyWarning != null) LOG.warn("external auth: {}", proxyWarning);
                AUTH.warmUpAsync();
            }
        } else {
            LOG.info("external auth disabled by config");
        }

        LOG.info("ZenithProxyExternalAuth loaded. config: {} (hot reload on)", CONFIG_STORE.path());
    }
}
