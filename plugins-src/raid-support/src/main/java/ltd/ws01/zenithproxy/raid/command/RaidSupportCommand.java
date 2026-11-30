package ltd.ws01.zenithproxy.raid.command;

import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.zenith.command.api.Command;
import com.zenith.command.api.CommandCategory;
import com.zenith.command.api.CommandContext;
import com.zenith.command.api.CommandUsage;
import com.zenith.discord.Embed;
import com.zenith.feature.player.World;
import com.zenith.util.ComponentSerializer;
import com.zenith.cache.data.entity.EntityLiving;
import com.zenith.mc.block.Block;
import ltd.ws01.zenithproxy.raid.RaidSupportConfig;
import ltd.ws01.zenithproxy.raid.RaidSupportPlugin;
import ltd.ws01.zenithproxy.raid.RaidUtil;
import ltd.ws01.zenithproxy.raid.module.DeathRecoveryModule;
import ltd.ws01.zenithproxy.raid.module.PotionRestockModule;
import ltd.ws01.zenithproxy.suite.task.TaskCoordinator;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * {@code raidSupport}：状态、手动触发、开关与重载。
 *
 * <ul>
 *   <li>{@code status}：模块状态、死亡点、药水数量、raid 状态、冷却</li>
 *   <li>{@code now}：强制下一次 tick 尝试补给（仍会检查袭击/药水是否已足够）</li>
 *   <li>{@code on/off}：插件总开关，立即写入配置文件并同步模块</li>
 *   <li>{@code reload}：手动重读配置（文件监听的兜底）</li>
 * </ul>
 */
public class RaidSupportCommand extends Command {

    @Override
    public CommandUsage commandUsage() {
        return CommandUsage.builder()
            .name("raidSupport")
            .category(CommandCategory.MANAGE)
            .description("""
                Raid farm support.

                `status`  module states, death point, potion count, raid state
                `now`     force one potion restock attempt on the next tick
                `scan`    scan nearby chests/barrels and print coordinates
                `entities` scan living entities (raid mobs) near the player
                `bossbars` print all bossbars with health/progress
                `on/off`  enable or disable the whole plugin (saved immediately)
                `reload`  re-read config/raid-support/config.json
                """)
            .usageLines("status", "now", "scan [radius]", "entities [radius]", "bossbars", "on", "off", "reload")
            .aliases("raidsupport")
            .build();
    }

    @Override
    public LiteralArgumentBuilder<CommandContext> register() {
        return command("raidSupport")
            .executes(context -> {
                fillStatus(context.getSource().getEmbed());
                return OK;
            })
            .then(literal("status").executes(context -> {
                fillStatus(context.getSource().getEmbed());
                return OK;
            }))
            .then(literal("now").executes(context -> {
                final PotionRestockModule restock = RaidSupportPlugin.POTION_RESTOCK;
                if (restock == null) {
                    context.getSource().getEmbed()
                        .title("Raid Support Not Loaded")
                        .errorColor();
                    return ERROR;
                }
                final String error = restock.requestRestock();
                if (error != null) {
                    context.getSource().getEmbed()
                        .title("Restock Not Started")
                        .errorColor()
                        .addField("Reason", error, false);
                } else {
                    context.getSource().getEmbed()
                        .title("Restock Requested")
                        .primaryColor()
                        .addField("Stash", stashText(), false);
                }
                return OK;
            }))
            .then(literal("scan").executes(context -> {
                scanContainers(context.getSource(), 12);
                return OK;
            }).then(argument("radius", com.mojang.brigadier.arguments.IntegerArgumentType.integer(1, 32))
                .executes(context -> {
                    scanContainers(context.getSource(), context.getArgument("radius", Integer.class));
                    return OK;
                })))
            .then(literal("bossbars").executes(context -> {
                final StringBuilder result = new StringBuilder();
                for (final var bar : com.zenith.Globals.CACHE.getBossBarCache().getBossBars().values()) {
                    result.append('[').append(ComponentSerializer.serializePlain(bar.getTitle())).append("] health=")
                        .append(bar.getHealth()).append('\n');
                }
                context.getSource().getEmbed()
                    .title("Bossbars")
                    .primaryColor()
                    .addField("Found", result.isEmpty() ? "none" : result.toString(), false);
                return OK;
            }))
            .then(literal("entities").executes(context -> {
                scanEntities(context.getSource(), 24);
                return OK;
            }).then(argument("radius", com.mojang.brigadier.arguments.IntegerArgumentType.integer(1, 64))
                .executes(context -> {
                    scanEntities(context.getSource(), context.getArgument("radius", Integer.class));
                    return OK;
                })))
            .then(literal("on").executes(context -> {
                return setEnabled(context, true);
            }))
            .then(literal("off").executes(context -> {
                return setEnabled(context, false);
            }))
            .then(literal("reload").executes(context -> {
                try {
                    RaidSupportPlugin.reloadConfig();
                    fillStatus(context.getSource().getEmbed());
                    context.getSource().getEmbed().title("Raid Support Reloaded");
                } catch (final IOException e) {
                    context.getSource().getEmbed()
                        .title("Raid Support Reload Failed")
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
        final RaidSupportConfig config = RaidSupportPlugin.CONFIG;
        if (config == null) {
            context.getEmbed().title("Raid Support Not Loaded").errorColor();
            return ERROR;
        }
        final boolean previous = config.enabled;
        config.enabled = enabled;
        try {
            RaidSupportPlugin.saveConfig();
            RaidSupportPlugin.syncModules();
            context.getEmbed()
                .title("Raid Support " + (enabled ? "Enabled" : "Disabled"))
                .primaryColor()
                .addField("Enabled", toggleStr(config.enabled), true)
                .addField("Config", configPath(), false);
            return OK;
        } catch (final IOException e) {
            config.enabled = previous;
            RaidSupportPlugin.syncModules();
            context.getEmbed()
                .title("Raid Support Save Failed")
                .errorColor()
                .addField("Error", safe(e.getMessage()), false);
            return ERROR;
        }
    }

    private void fillStatus(final Embed embed) {
        final RaidSupportConfig config = RaidSupportPlugin.CONFIG;
        if (config == null) {
            embed.title("Raid Support").addField("Status", "plugin is not loaded");
            return;
        }
        final DeathRecoveryModule deathRecovery = RaidSupportPlugin.DEATH_RECOVERY;
        final PotionRestockModule restock = RaidSupportPlugin.POTION_RESTOCK;
        final DeathRecoveryModule.Status death = deathRecovery == null ? null : deathRecovery.status();
        final PotionRestockModule.Status potion = restock == null ? null : restock.status();

        embed
            .title("Raid Support")
            .primaryColor()
            .addField("Enabled", toggleStr(config.enabled), true)
            .addField("Raid Active", RaidUtil.isRaidActive() ? "yes" : "no", true)
            .addField("Potions", potion == null ? "-" : potion.potions(), true)
            .addField("Config", configPath(), false)
            .addField("Stash", stashText(), false)
            .addField("Raid Spot", raidSpotText(), false)
            .addField("Raid Spot State", raidSpotState(), false)
            .addField("Core Modules", coreStatus(), false)
            .addField("Task Locks", TaskCoordinator.instance().describe(), false);
        final String coreWarning = coreWarning();
        if (coreWarning != null) embed.addField("Core Warning", coreWarning, false);

        embed.addField("Death Recovery",
            config.deathRecovery.enabled
                ? (death == null ? "loaded" : death.state().name())
                : "off", true);
        if (death != null) {
            embed.addField("Last Death",
                death.x() == 0 && death.y() == 0 && death.z() == 0
                    ? "-"
                    : "[" + death.x() + ", " + death.y() + ", " + death.z() + "]", true)
                .addField("Retries", death.retries(), true)
                .addField("Death Message", safe(death.message()), false);
        }

        embed.addField("Potion Restock",
            config.potionRestock.enabled
                ? (potion == null ? "loaded" : potion.state().name())
                : "off", true);
        if (potion != null) {
            embed.addField("Restock Cooldown", potion.cooldownSeconds() + "s", true)
                .addField("Restock Message", safe(potion.message()), false);
        }
    }

    /** 原生模块是否开启；本插件不替用户改这些配置，只在 status 里提示。 */
    private String coreStatus() {
        final var extra = com.zenith.Globals.CONFIG.client.extra;
        return "killAura=" + toggleStr(extra.killAura.enabled)
            + " autoOmen=" + toggleStr(extra.autoOmen.enabled)
            + " autoArmor=" + toggleStr(extra.autoArmor.enabled)
            + " autoRespawn=" + toggleStr(extra.autoRespawn.enabled)
            + " antiAFK=" + toggleStr(extra.antiafk.enabled);
    }

    private String coreWarning() {
        final var extra = com.zenith.Globals.CONFIG.client.extra;
        final StringBuilder warning = new StringBuilder();
        if (!extra.killAura.enabled) warning.append("killAura is off; nothing will attack. ");
        if (!extra.autoOmen.enabled) warning.append("autoOmen is off; no ominous bottle will be drunk. ");
        if (!extra.autoArmor.enabled) warning.append("autoArmor is off; armor will not be re-equipped after death. ");
        if (!extra.autoRespawn.enabled) warning.append("autoRespawn is off; death recovery will time out. ");
        if (extra.antiafk.enabled) warning.append("antiAFK is on; it may walk away from the attack spot. ");
        return warning.isEmpty() ? null : warning.toString().trim();
    }

    private void scanContainers(final CommandContext context, final int radius) {
        final int cx = (int) Math.floor(com.zenith.Globals.CACHE.getPlayerCache().getX());
        final int cy = (int) Math.floor(com.zenith.Globals.CACHE.getPlayerCache().getY());
        final int cz = (int) Math.floor(com.zenith.Globals.CACHE.getPlayerCache().getZ());
        final List<ContainerHit> hits = new ArrayList<>();
        for (int y = cy - 8; y <= cy + 8; y++) {
            for (int x = cx - radius; x <= cx + radius; x++) {
                for (int z = cz - radius; z <= cz + radius; z++) {
                    if (!World.isChunkLoadedBlockPos(x, z)) continue;
                    final Block block = World.getBlock(x, y, z);
                    if (!isContainer(block)) continue;
                    final int dist = (x - cx) * (x - cx) + (y - cy) * (y - cy) + (z - cz) * (z - cz);
                    hits.add(new ContainerHit(x, y, z, block.name(), dist));
                }
            }
        }
        hits.sort(Comparator.comparingInt(ContainerHit::distSq));
        final StringBuilder result = new StringBuilder();
        final int limit = Math.min(hits.size(), 30);
        for (int i = 0; i < limit; i++) {
            final ContainerHit hit = hits.get(i);
            result.append('[').append(hit.x()).append(", ").append(hit.y()).append(", ").append(hit.z())
                .append("] ").append(hit.name()).append('\n');
        }
        context.getEmbed()
            .title("Nearby Containers")
            .primaryColor()
            .addField("Player", "[" + cx + ", " + cy + ", " + cz + "]", false)
            .addField("Found", hits.isEmpty() ? "none" : result.toString(), false)
            .addField("Config", configPath(), false);
    }

    private void scanEntities(final CommandContext context, final int radius) {
        final int cx = (int) Math.floor(com.zenith.Globals.CACHE.getPlayerCache().getX());
        final int cy = (int) Math.floor(com.zenith.Globals.CACHE.getPlayerCache().getY());
        final int cz = (int) Math.floor(com.zenith.Globals.CACHE.getPlayerCache().getZ());
        final List<EntityHit> hits = new ArrayList<>();
        for (final var entity : com.zenith.Globals.CACHE.getEntityCache().getEntities().values()) {
            if (!(entity instanceof EntityLiving living) || !living.isAlive()) continue;
            final int dx = (int) Math.floor(living.getX()) - cx;
            final int dy = (int) Math.floor(living.getY()) - cy;
            final int dz = (int) Math.floor(living.getZ()) - cz;
            final int dist = dx * dx + dy * dy + dz * dz;
            if (dist > radius * radius) continue;
            hits.add(new EntityHit(living.getEntityType().name(), (int) Math.floor(living.getX()),
                (int) Math.floor(living.getY()), (int) Math.floor(living.getZ()), dist,
                living.getHealth() == null ? -1 : Math.round(living.getHealth())));
        }
        hits.sort(Comparator.comparingInt(EntityHit::distSq));
        final StringBuilder result = new StringBuilder();
        final int limit = Math.min(hits.size(), 30);
        for (int i = 0; i < limit; i++) {
            final EntityHit hit = hits.get(i);
            result.append(hit.type()).append(" [").append(hit.x()).append(", ").append(hit.y()).append(", ")
                .append(hit.z()).append("] hp=").append(hit.health()).append('\n');
        }
        context.getEmbed()
            .title("Nearby Entities")
            .primaryColor()
            .addField("Player", "[" + cx + ", " + cy + ", " + cz + "]", false)
            .addField("Found", hits.isEmpty() ? "none" : result.toString(), false)
            .addField("Radius", String.valueOf(radius), true);
    }

    private record EntityHit(String type, int x, int y, int z, int distSq, long health) {}

    private static boolean isContainer(final Block block) {
        final String name = block.name();
        return name.equals("chest")
            || name.equals("trapped_chest")
            || name.equals("barrel")
            || name.equals("ender_chest")
            || name.endsWith("_shulker_box")
            || name.equals("shulker_box")
            || name.endsWith("_copper_chest");
    }

    private record ContainerHit(int x, int y, int z, String name, int distSq) {}

    private String raidSpotText() {
        final var config = RaidSupportPlugin.CONFIG;
        if (config == null || !config.raidSpot.enabled) return "disabled";
        return "[" + config.raidSpot.x + ", " + config.raidSpot.y + ", " + config.raidSpot.z
            + "] tolerance=" + config.raidSpot.tolerance;
    }

    private String raidSpotState() {
        final var module = RaidSupportPlugin.RAID_SPOT;
        if (module == null) return "-";
        final var status = module.status();
        return status.state() + " dist=" + String.format(java.util.Locale.ROOT, "%.2f", status.distance())
            + (status.autoOmenSuspended() ? " autoOmen=paused" : "")
            + " " + safe(status.message());
    }

    private String stashText() {
        final RaidSupportConfig config = RaidSupportPlugin.CONFIG;
        if (config == null || !config.stash.enabled) return "disabled";
        return "[" + config.stash.x + ", " + config.stash.y + ", " + config.stash.z + "]";
    }

    private String configPath() {
        final var path = RaidSupportPlugin.configPath();
        return path == null ? "-" : path.toString();
    }

    private static String safe(final String value) {
        if (value == null || value.isBlank()) return "-";
        return value.length() <= 400 ? value : value.substring(0, 400) + "…";
    }
}
