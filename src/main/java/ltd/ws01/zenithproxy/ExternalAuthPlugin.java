package ltd.ws01.zenithproxy;

import com.zenith.plugin.api.Plugin;
import com.zenith.plugin.api.PluginAPI;
import com.zenith.plugin.api.ZenithProxyPlugin;
import ltd.ws01.zenithproxy.command.ExternalAuthCommand;
import ltd.ws01.zenithproxy.module.ExternalAuthModule;
import net.kyori.adventure.text.logger.slf4j.ComponentLogger;

/**
 * 插件入口。
 *
 * <p>ZenithProxy 在 {@code Proxy#start()} 中、登录之前调用 {@code PLUGIN_MANAGER.initialize()}，
 * 所以在 {@link #onLoad} 里注册的模块与 codec 一定早于第一次登录生效。
 *
 * <p>当前版本（0.1.0）是脚手架：只注册配置、模块与一条状态命令，
 * LOGIN 阶段的 hello 包以"探针"形式被记录后原样放行，不改变任何行为。
 * 真正接管外部认证的逻辑见 {@code docs/design.md}。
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

    @Override
    public void onLoad(final PluginAPI pluginAPI) {
        LOG = pluginAPI.getLogger();
        LOG.info("ZenithProxyExternalAuth {} loading (MC {})", BuildConstants.VERSION, BuildConstants.MC_VERSION);

        // 必须在任何模块或命令读取它之前初始化
        CONFIG = pluginAPI.registerConfig(BuildConstants.PLUGIN_ID, ExternalAuthConfig.class);

        pluginAPI.registerModule(new ExternalAuthModule());
        pluginAPI.registerCommand(new ExternalAuthCommand());

        LOG.info("ZenithProxyExternalAuth loaded. config: plugins/config/{}.json", BuildConstants.PLUGIN_ID);
    }
}
