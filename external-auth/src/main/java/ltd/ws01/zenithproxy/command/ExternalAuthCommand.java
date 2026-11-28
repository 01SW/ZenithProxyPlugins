package ltd.ws01.zenithproxy.command;

import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.zenith.command.api.Command;
import com.zenith.command.api.CommandCategory;
import com.zenith.command.api.CommandContext;
import com.zenith.command.api.CommandSource;
import com.zenith.command.api.CommandUsage;
import com.zenith.discord.Embed;
import ltd.ws01.zenithproxy.ExternalAuthConfig;
import ltd.ws01.zenithproxy.ExternalAuthEnv;
import ltd.ws01.zenithproxy.ExternalAuthPlugin;
import ltd.ws01.zenithproxy.auth.AuthSession;
import ltd.ws01.zenithproxy.auth.AuthSessionManager;
import ltd.ws01.zenithproxy.auth.TokenStore;
import ltd.ws01.zenithproxy.auth.YggdrasilException;

import java.io.IOException;
import java.nio.file.Files;
import java.time.Duration;

import static com.zenith.Globals.EXECUTOR;

/**
 * {@code extauth} —— 状态查看与认证诊断。
 *
 * <ul>
 *   <li>{@code status}：配置、token 缓存、join 成功率，不发起任何网络请求</li>
 *   <li>{@code on} / {@code off}：运行期开关，立即写入配置文件</li>
 *   <li>{@code test}：强制重新认证一次，验证地址 / 账号 / 密码</li>
 *   <li>{@code refresh}：refresh token（失败则完整重新认证）</li>
 *   <li>{@code reload}：手动重读配置文件（文件监听失败时的兜底）</li>
 *   <li>{@code reset}：丢弃缓存，下次登录时重新认证</li>
 * </ul>
 *
 * <p>{@code test} / {@code refresh} 会访问外部认证服务器，所以走 {@code EXECUTOR} 异步执行，
 * 不阻塞 Discord / 终端 / 玩家命令线程；结果通过 {@link CommandSource#logEmbed} 回到原来源。
 */
public class ExternalAuthCommand extends Command {

    @FunctionalInterface
    private interface SessionAction {
        AuthSession run() throws YggdrasilException;
    }

    @Override
    public CommandUsage commandUsage() {
        return CommandUsage.builder()
            .name("extauth")
            .category(CommandCategory.MANAGE)
            .description("""
                ZenithProxyExternalAuth 状态与诊断

                `status`  配置 / token 缓存 / join 统计（不发网络请求）
                `on`      运行期启用（立即写入 config/external-auth/config.json）
                `off`     运行期关闭，登录交回 ZenithProxy 内置流程
                `test`    强制重新认证，验证 API 地址与账号密码
                `refresh` 刷新 token（失败则完整重新认证）
                `reload`  重新读取 config/external-auth/config.json
                `reset`   丢弃缓存的 token
                """)
            .usageLines("status", "on", "off", "test", "refresh", "reload", "reset")
            .build();
    }

    @Override
    public LiteralArgumentBuilder<CommandContext> register() {
        return command("extauth")
            .executes(c -> {
                defaultEmbed(c.getSource().getEmbed());
                return OK;
            })
            .then(literal("status").executes(c -> {
                defaultEmbed(c.getSource().getEmbed());
                return OK;
            }))
            .then(literal("on").executes(c -> {
                return setEnabled(c, true);
            }))
            .then(literal("off").executes(c -> {
                return setEnabled(c, false);
            }))
            .then(literal("test").executes(c -> {
                return runAsync(c, "Test", () -> ExternalAuthPlugin.AUTH.authenticateFresh());
            }))
            .then(literal("refresh").executes(c -> {
                return runAsync(c, "Refresh", () -> ExternalAuthPlugin.AUTH.refreshNow());
            }))
            .then(literal("reload").executes(c -> {
                try {
                    ExternalAuthPlugin.AUTH.reloadFromDisk();
                    final AuthSessionManager.Status status = ExternalAuthPlugin.AUTH.status();
                    c.getSource().getEmbed()
                        .title("External Auth Reloaded")
                        .primaryColor()
                        .addField("API Base", blankOrDash(status.apiBaseUrl()))
                        .addField("Username", blankOrDash(status.username()), true)
                        .addField("Status", status.problem() == null
                            ? "re-authenticating in background"
                            : status.problem());
                } catch (final Exception e) {
                    ExternalAuthPlugin.LOG.warn("extauth reload failed: {}", e.getMessage());
                    c.getSource().getEmbed()
                        .title("External Auth Reload Failed")
                        .errorColor()
                        .addField("Error", safe(e.getMessage()));
                }
                return OK;
            }))
            .then(literal("reset").executes(c -> {
                ExternalAuthPlugin.AUTH.invalidate();
                c.getSource().getEmbed()
                    .title("External Auth Reset")
                    .addField("Session", "cached token cleared (memory + token file); the next connection will authenticate again")
                    .primaryColor();
                return OK;
            }));
    }

    /**
     * {@code extauth on/off}：改内存 + 立即落盘。
     *
     * <p>环境变量 {@code ZP_EXT_AUTH_ENABLED} 优先级更高；如果它存在，
     * JSON 改了也不会生效，embed 里会明确提示。
     */
    private int setEnabled(final com.mojang.brigadier.context.CommandContext<CommandContext> brigadierContext,
                           final boolean enabled) {
        final CommandContext context = brigadierContext.getSource();
        final AuthSessionManager auth = ExternalAuthPlugin.AUTH;
        if (auth == null) {
            context.getEmbed()
                .title("External Auth")
                .addField("Error", "plugin is not loaded")
                .errorColor();
            return OK;
        }
        try {
            auth.setEnabled(enabled);
            final AuthSessionManager.Status status = auth.status();
            final Embed embed = context.getEmbed()
                .title("External Auth " + (enabled ? "Enabled" : "Disabled"))
                .primaryColor()
                .addField("Enabled (effective)", toggleStr(status.enabled()), true)
                .addField("Active", status.active() ? "yes" : "no", true)
                .addField("Config", configPath(), false);
            if (status.enabled() != enabled) {
                embed.addField("Note", ExternalAuthEnv.ENABLED
                    + " environment override is active; the effective value follows the environment", false);
            }
            if (enabled && status.problem() != null) {
                embed.addField("Problem", status.problem(), false);
            }
        } catch (final IOException e) {
            context.getEmbed()
                .title("External Auth " + (enabled ? "Enable" : "Disable") + " Failed")
                .errorColor()
                .addField("Error", safe(e.getMessage()));
        }
        return OK;
    }

    /**
     * 异步执行一次会发网络请求的动作。
     *
     * <p>先 {@code setNoOutput(true)}：默认 handler 就不会再填一份 status embed；
     * 结果拿到后手动写回原来的命令来源（终端 / Discord / 玩家）。
     */
    private int runAsync(final com.mojang.brigadier.context.CommandContext<CommandContext> brigadierContext,
                         final String actionName,
                         final SessionAction action) {
        final CommandContext context = brigadierContext.getSource();
        final CommandSource source = context.getSource();
        final AuthSessionManager auth = ExternalAuthPlugin.AUTH;
        if (auth == null) {
            context.getEmbed()
                .title("External Auth " + actionName)
                .addField("Error", "plugin is not loaded")
                .errorColor();
            return OK;
        }
        final String problem = auth.configurationProblem();
        if (!auth.isActive()) {
            context.getEmbed()
                .title("External Auth " + actionName)
                .addField("Error", problem == null ? "external auth is disabled" : "external auth is not configured: " + problem)
                .errorColor();
            return OK;
        }

        context.setNoOutput(true);
        EXECUTOR.execute(() -> {
            final Embed result = Embed.builder();
            try {
                final AuthSession session = action.run();
                result.title("External Auth " + actionName + " OK")
                    .successColor()
                    .addField("Profile", session.profileName(), true)
                    .addField("UUID", session.profileId().toString(), false)
                    .addField("Token", "cached in memory", true);
            } catch (final YggdrasilException e) {
                result.title("External Auth " + actionName + " Failed")
                    .errorColor()
                    .addField("Error", safe(e.getMessage()));
                if (e.getStatusCode() > 0) result.addField("HTTP Status", String.valueOf(e.getStatusCode()), true);
                if (e.getErrorCode() != null) result.addField("Error Code", e.getErrorCode(), true);
            } catch (final Exception e) {
                ExternalAuthPlugin.LOG.error("extauth {} failed unexpectedly", actionName, e);
                result.title("External Auth " + actionName + " Failed")
                    .errorColor()
                    .addField("Error", safe(e.toString()));
            }
            source.logEmbed(context, result);
        });
        return OK;
    }

    @Override
    public void defaultHandler(final CommandContext context) {
        // 异步命令先 setNoOutput 占位，结果由回调自己输出
        if (context.isNoOutput()) return;
        // 子命令已经组好结果（如 reset / 参数错误），不要再覆盖成 status
        if (context.getEmbed().isTitlePresent()) return;
        defaultEmbed(context.getEmbed());
    }

    @Override
    public void defaultEmbed(final Embed embed) {
        final AuthSessionManager manager = ExternalAuthPlugin.AUTH;
        if (manager == null) {
            embed.primaryColor().title("External Auth").addField("Status", "plugin is not loaded");
            return;
        }
        final AuthSessionManager.Status status = manager.status();
        embed
            .primaryColor()
            .title("External Auth")
            .addField("Enabled", toggleStr(status.enabled()), true)
            .addField("Active", status.active() ? "yes" : "no", true)
            .addField("Config", configPath(), false)
            .addField("Hot Reload", "on", true)
            .addField("API Base", blankOrDash(status.apiBaseUrl()), false)
            .addField("Username", blankOrDash(status.username()), true)
            .addField("Password", passwordSource(), true)
            .addField("Account Type", com.zenith.Globals.CONFIG.authentication.accountType.name(), true)
            .addField("Proxy", manager.proxyDescription(), true)
            .addField("Token File", tokenFileText(), true)
            .addField("Env Overrides", manager.envOverrides().isEmpty()
                ? "-"
                : String.join(", ", manager.envOverrides()), false)
            .addField("Session", sessionText(status), false)
            .addField("Auth", status.authCount() + " attempt(s), last " + ago(status.lastAuthAttemptMillis())
                + latencySuffix(status.lastAuthLatencyMillis()), true)
            .addField("Join", status.joinAttempts() + " attempt(s), " + status.joinFailures() + " failed", true)
            .addField("Last Join", status.lastJoinAtMillis() <= 0
                ? "never"
                : ago(status.lastJoinAtMillis()) + latencySuffix(status.lastJoinLatencyMillis()), true);
        if (status.problem() != null) {
            embed.addField("Problem", status.problem(), false);
        }
        if (status.lastError() != null) {
            embed.addField("Last Error (" + ago(status.lastErrorAtMillis()) + ")", truncate(status.lastError()), false);
        }
    }

    private static String configPath() {
        return ExternalAuthPlugin.CONFIG_STORE == null ? "-" : ExternalAuthPlugin.CONFIG_STORE.path().toString();
    }

    private static String sessionText(final AuthSessionManager.Status status) {
        if (!status.authenticated()) return "not authenticated (will authenticate on next log-in)";
        return status.profileName() + " (" + status.profileId() + "), token age " + ago(status.authenticatedAtMillis());
    }

    private static String tokenFileText() {
        final ExternalAuthConfig config = effectiveConfig();
        if (config == null) return "-";
        if (!config.persistToken) return "disabled";
        try {
            final var path = TokenStore.defaultPath();
            if (!Files.isRegularFile(path)) return "on (empty)";
            return "on (" + ago(Files.getLastModifiedTime(path).toMillis()) + ")";
        } catch (final IOException e) {
            return "on (unreadable)";
        }
    }

    private static String passwordSource() {
        if (ExternalAuthEnv.passwordFromEnv()) return "set (" + ExternalAuthEnv.PASSWORD + ")";
        final ExternalAuthConfig config = effectiveConfig();
        if (config == null) return "-";
        if (config.password != null && !config.password.isEmpty()) return "set (config)";
        return "not set";
    }

    private static ExternalAuthConfig effectiveConfig() {
        final AuthSessionManager manager = ExternalAuthPlugin.AUTH;
        return manager == null ? null : manager.config();
    }

    private static String blankOrDash(final String value) {
        return value == null || value.isBlank() ? "-" : value;
    }

    private static String safe(final String value) {
        return value == null || value.isBlank() ? "(no message)" : truncate(value);
    }

    private static String latencySuffix(final long latencyMillis) {
        return latencyMillis <= 0 ? "" : " (" + latencyMillis + "ms)";
    }

    private static String truncate(final String value) {
        return value.length() <= 400 ? value : value.substring(0, 400) + "…";
    }

    private static String ago(final long epochMillis) {
        if (epochMillis <= 0) return "never";
        final long seconds = Math.max(0, Duration.ofMillis(System.currentTimeMillis() - epochMillis).toSeconds());
        if (seconds < 60) return seconds + "s ago";
        if (seconds < 3600) return (seconds / 60) + "m ago";
        if (seconds < 86400) return (seconds / 3600) + "h ago";
        return (seconds / 86400) + "d ago";
    }
}
