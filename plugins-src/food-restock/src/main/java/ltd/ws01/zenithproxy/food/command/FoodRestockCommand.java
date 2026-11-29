package ltd.ws01.zenithproxy.food.command;

import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.zenith.command.api.Command;
import com.zenith.command.api.CommandCategory;
import com.zenith.command.api.CommandContext;
import com.zenith.command.api.CommandUsage;
import com.zenith.discord.Embed;
import ltd.ws01.zenithproxy.food.FoodRestockConfig;
import ltd.ws01.zenithproxy.food.FoodRestockPlugin;
import ltd.ws01.zenithproxy.food.FoodUtil;
import ltd.ws01.zenithproxy.food.module.FoodRestockModule;
import ltd.ws01.zenithproxy.suite.task.TaskCoordinator;

import java.io.IOException;

/**
 * {@code foodRestock}：食物补给状态、手动触发、开关与重载。
 */
public class FoodRestockCommand extends Command {

    @Override
    public CommandUsage commandUsage() {
        return CommandUsage.builder()
            .name("foodRestock")
            .category(CommandCategory.MANAGE)
            .description("""
                Food restock: withdraw food from a configured stash when AutoEat runs low.

                `status`  food count, hunger, stash, cooldown, task locks
                `now`     force one restock attempt on the next tick
                `on/off`  enable or disable the plugin (saved immediately)
                `reload`  re-read config/food-restock/config.json
                """)
            .usageLines("status", "now", "on", "off", "reload")
            .aliases("foodrestock")
            .build();
    }

    @Override
    public LiteralArgumentBuilder<CommandContext> register() {
        return command("foodRestock")
            .executes(context -> {
                fillStatus(context.getSource().getEmbed());
                return OK;
            })
            .then(literal("status").executes(context -> {
                fillStatus(context.getSource().getEmbed());
                return OK;
            }))
            .then(literal("now").executes(context -> {
                final FoodRestockModule module = FoodRestockPlugin.MODULE;
                if (module == null) {
                    context.getSource().getEmbed().title("Food Restock Not Loaded").errorColor();
                    return ERROR;
                }
                final String error = module.requestRestock();
                if (error != null) {
                    context.getSource().getEmbed()
                        .title("Food Restock Not Started")
                        .errorColor()
                        .addField("Reason", error, false);
                } else {
                    context.getSource().getEmbed()
                        .title("Food Restock Requested")
                        .primaryColor()
                        .addField("Stash", stashText(), false);
                }
                return OK;
            }))
            .then(literal("on").executes(context -> {
                return setEnabled(context, true);
            }))
            .then(literal("off").executes(context -> {
                return setEnabled(context, false);
            }))
            .then(literal("reload").executes(context -> {
                try {
                    FoodRestockPlugin.reloadConfig();
                    fillStatus(context.getSource().getEmbed());
                    context.getSource().getEmbed().title("Food Restock Reloaded");
                } catch (final IOException e) {
                    context.getSource().getEmbed()
                        .title("Food Restock Reload Failed")
                        .errorColor()
                        .addField("Error", safe(e.getMessage()), false);
                }
                return OK;
            }));
    }

    @Override
    public void defaultHandler(final CommandContext context) {
        if (context.getEmbed().isTitlePresent()) return;
        defaultEmbed(context.getEmbed());
    }

    @Override
    public void defaultEmbed(final Embed embed) {
        fillStatus(embed);
    }

    private int setEnabled(final com.mojang.brigadier.context.CommandContext<CommandContext> brigadierContext,
                           final boolean enabled) {
        final CommandContext context = brigadierContext.getSource();
        final FoodRestockConfig config = FoodRestockPlugin.CONFIG;
        if (config == null) {
            context.getEmbed().title("Food Restock Not Loaded").errorColor();
            return ERROR;
        }
        final boolean previous = config.enabled;
        config.enabled = enabled;
        try {
            FoodRestockPlugin.saveConfig();
            FoodRestockPlugin.syncModule();
            context.getEmbed()
                .title("Food Restock " + (enabled ? "Enabled" : "Disabled"))
                .primaryColor()
                .addField("Enabled", toggleStr(config.enabled), true)
                .addField("Config", configPath(), false);
            return OK;
        } catch (final IOException e) {
            config.enabled = previous;
            FoodRestockPlugin.syncModule();
            context.getEmbed()
                .title("Food Restock Save Failed")
                .errorColor()
                .addField("Error", safe(e.getMessage()), false);
            return ERROR;
        }
    }

    private void fillStatus(final Embed embed) {
        final FoodRestockConfig config = FoodRestockPlugin.CONFIG;
        if (config == null) {
            embed.title("Food Restock").addField("Status", "plugin is not loaded");
            return;
        }
        final FoodRestockModule module = FoodRestockPlugin.MODULE;
        final FoodRestockModule.Status status = module == null ? null : module.status();
        final int foodCount = status == null ? FoodUtil.countFood(config) : status.foodCount();
        final int foodLevel = status == null ? FoodUtil.foodLevel() : status.foodLevel();

        embed
            .title("Food Restock")
            .primaryColor()
            .addField("Enabled", toggleStr(config.enabled), true)
            .addField("State", status == null ? "loaded" : status.state().name(), true)
            .addField("Food Count", foodCount + " (min " + config.minFoodItems + ")", true)
            .addField("Hunger", foodLevel + "/20", true)
            .addField("Stash", stashText(), false)
            .addField("Cooldown", (status == null ? 0 : status.cooldownSeconds()) + "s", true)
            .addField("Task Locks", TaskCoordinator.instance().describe(), false)
            .addField("Config", configPath(), false)
            .addField("Message", safe(status == null ? "idle" : status.message()), false);
        if (!com.zenith.Globals.CONFIG.client.extra.autoEat.enabled) {
            embed.addField("Warning", "AutoEat is off; food restock will refill but nothing will eat it.", false);
        }
    }

    private String stashText() {
        final FoodRestockConfig config = FoodRestockPlugin.CONFIG;
        if (config == null || !config.stash.enabled) return "disabled";
        return "[" + config.stash.x + ", " + config.stash.y + ", " + config.stash.z + "]";
    }

    private String configPath() {
        final var path = FoodRestockPlugin.configPath();
        return path == null ? "-" : path.toString();
    }

    private static String safe(final String value) {
        if (value == null || value.isBlank()) return "-";
        return value.length() <= 400 ? value : value.substring(0, 400) + "…";
    }
}
