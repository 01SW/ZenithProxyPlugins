package ltd.ws01.zenithproxy;

import com.zenith.plugin.api.Plugin;
import com.zenith.plugin.api.PluginAPI;
import com.zenith.plugin.api.ZenithProxyPlugin;
import ltd.ws01.zenithproxy.auth.AuthSessionManager;
import ltd.ws01.zenithproxy.command.ExternalAuthCommand;
import ltd.ws01.zenithproxy.module.ExternalAuthModule;
import net.kyori.adventure.text.logger.slf4j.ComponentLogger;

/**
 * 插件入口。
 *
 * <p>ZenithProxy 在 {@code Proxy#start()} 中、登录之前调用 {@code PLUGIN_MANAGER.initialize()}，
 * 所以在 {@link #onLoad} 里注册的模块与 codec 一定早于第一次登录生效。
 *
 * <p>加载顺序（不能变）：
 * <ol>
 *   <li>{@code registerConfig} —— 后面的逻辑都要读配置</li>
 *   <li>创建 {@link AuthSessionManager}</li>
 *   <li>{@code registerModule} —— 注册 codec（{@code Module#enable()} 里完成）</li>
 *   <li>{@code registerCommand}</li>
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
    url = "https://git.ws01.ltd/ws01/ZenithProxyExternalAuth",
    authors = {"ws01"},
    mcVersions = {BuildConstants.MC_VERSION}
)
public class ExternalAuthPlugin implements ZenithProxyPlugin {

    /** 插件专属 logger（由 PluginAPI 提供，自动带上插件 id 前缀）。 */
    public static ComponentLogger LOG;

    /** 插件配置实例，写入 {@code plugins/config/external-auth.json}。 */
    public static ExternalAuthConfig CONFIG;

    /** 进程内唯一的外部认证会话（懒认证 + token 缓存 + join 重试）。 */
    public static AuthSessionManager AUTH;

    @Override
    public void onLoad(final PluginAPI pluginAPI) {
        LOG = pluginAPI.getLogger();
        LOG.info("ZenithProxyExternalAuth {} loading (MC {})", BuildConstants.VERSION, BuildConstants.MC_VERSION);

        // 必须在任何模块或命令读取它之前初始化
        CONFIG = pluginAPI.registerConfig(BuildConstants.PLUGIN_ID, ExternalAuthConfig.class);
        AUTH = new AuthSessionManager();
        // 把环境变量覆盖层叠加上去；之后的逻辑只读 AUTH.config()（有效配置）
        AUTH.refreshEffectiveConfig();

        pluginAPI.registerModule(new ExternalAuthModule());
        pluginAPI.registerCommand(new ExternalAuthCommand());

        // 配置问题只提示一次，不要在每次登录时刷屏
        if (AUTH.isEnabled()) {
            final String problem = AUTH.configurationProblem();
            if (problem != null) {
                LOG.warn("external auth is enabled but not usable yet: {}. "
                    + "Edit plugins/config/external-auth.json (apiBaseUrl / username / password), "
                    + "or set ZP_EXT_AUTH_API_URL / ZP_EXT_AUTH_USERNAME / ZP_EXT_AUTH_PASSWORD; "
                    + "then restart or run `extauth reload`. "
                    + "The plugin will leave authentication to ZenithProxy until this is fixed.", problem);
            } else {
                final ExternalAuthConfig effective = AUTH.config();
                // 顺序：先按配置对齐身份，再让恢复的 token 覆盖成真实档案名，最后才认证
                AUTH.applyStartupIdentity();
                AUTH.restorePersistedToken();
                LOG.info("external auth: api={} username={} timeout={}s proxy={} tokenFile={}",
                    AUTH.normalizedApiBaseUrl(), effective.username, effective.httpTimeoutSeconds,
                    AUTH.proxyDescription(), effective.persistToken ? "on" : "off");
                final String proxyProblem = AUTH.proxyProblem();
                if (proxyProblem != null) LOG.warn("external auth: {}", proxyProblem);
                final String proxyWarning = AUTH.proxyWarning();
                if (proxyWarning != null) LOG.warn("external auth: {}", proxyWarning);
                AUTH.warmUpAsync();
            }
        } else {
            LOG.info("external auth disabled by config");
        }

        LOG.info("ZenithProxyExternalAuth loaded. config: plugins/config/{}.json", BuildConstants.PLUGIN_ID);
    }
}
