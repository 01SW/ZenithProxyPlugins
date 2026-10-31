package ltd.ws01.zenithproxy.command;

import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.zenith.command.api.Command;
import com.zenith.command.api.CommandCategory;
import com.zenith.command.api.CommandContext;
import com.zenith.command.api.CommandUsage;
import com.zenith.discord.Embed;
import ltd.ws01.zenithproxy.ExternalAuthPlugin;

/**
 * {@code extauth} —— 查看插件状态，用于确认插件已加载、配置已生效。
 *
 * <p>刻意做成只读：在认证逻辑落地之前，能做的最有价值的事就是"证明它装上了"。
 */
public class ExternalAuthCommand extends Command {

    @Override
    public CommandUsage commandUsage() {
        return CommandUsage.builder()
            .name("extauth")
            .category(CommandCategory.MANAGE)
            .description("""
                ZenithProxyExternalAuth 状态
                """)
            .usageLines("status")
            .build();
    }

    @Override
    public LiteralArgumentBuilder<CommandContext> register() {
        return command("extauth")
            .then(literal("status").executes(c -> {
                defaultEmbed(c.getSource().getEmbed());
            }));
    }

    @Override
    public void defaultEmbed(final Embed embed) {
        embed
            .primaryColor()
            .title("External Auth")
            .addField("Enabled", toggleStr(ExternalAuthPlugin.CONFIG.enabled))
            .addField("Configured", configured() ? "yes" : "no")
            .addField("API Base", blankOrDash(ExternalAuthPlugin.CONFIG.apiBaseUrl))
            .addField("Username", blankOrDash(ExternalAuthPlugin.CONFIG.username))
            .addField("Password", hasPassword() ? "set" : "not set");
    }

    private static boolean configured() {
        return !ExternalAuthPlugin.CONFIG.apiBaseUrl.isBlank()
            && !ExternalAuthPlugin.CONFIG.username.isBlank()
            && hasPassword();
    }

    private static boolean hasPassword() {
        final String fromEnv = System.getenv("ZP_EXT_AUTH_PASSWORD");
        return !ExternalAuthPlugin.CONFIG.password.isBlank() || (fromEnv != null && !fromEnv.isBlank());
    }

    private static String blankOrDash(final String value) {
        return value == null || value.isBlank() ? "-" : value;
    }
}
