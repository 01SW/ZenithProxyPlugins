package ltd.ws01.zenithproxy.raid;

import com.zenith.plugin.api.Plugin;
import com.zenith.plugin.api.PluginAPI;
import com.zenith.plugin.api.ZenithProxyPlugin;
import ltd.ws01.zenithproxy.BuildConstants;
import ltd.ws01.zenithproxy.raid.command.RaidSupportCommand;
import ltd.ws01.zenithproxy.raid.module.DeathRecoveryModule;
import ltd.ws01.zenithproxy.raid.module.PotionRestockModule;
import ltd.ws01.zenithproxy.raid.module.RaidSpotModule;
import ltd.ws01.zenithproxy.suite.config.EnvConfig;
import ltd.ws01.zenithproxy.suite.config.JsonConfigFile;
import ltd.ws01.zenithproxy.suite.config.PluginPaths;
import net.kyori.adventure.text.logger.slf4j.ComponentLogger;

import java.io.IOException;
import java.nio.file.Path;

/**
 * {@code raid-support} 插件入口。
 *
 * <p>只负责装配：读配置 → 创建两个模块 → 注册模块/命令 → 监听配置。
 * 具体的死亡回收与药水补给逻辑在 {@link DeathRecoveryModule} / {@link PotionRestockModule}。
 *
 * <p>配置在 {@code config/raid-support/config.json}，首次启动自动生成；
 * 保存后由 {@link JsonConfigFile} 的 WatchService 热重载，非法 JSON 会保留上一份可用配置。
 */
@Plugin(
    id = BuildConstants.PLUGIN_ID,
    version = BuildConstants.VERSION,
    description = "Raid farm support: death recovery + ominous bottle restock",
    url = "https://git.ws01.ltd/ws01/ZenithProxyPlugins",
    authors = {"ws01"},
    mcVersions = {BuildConstants.MC_VERSION}
)
public class RaidSupportPlugin implements ZenithProxyPlugin {

    public static ComponentLogger LOG;
    public static RaidSupportConfig CONFIG;
    public static JsonConfigFile<RaidSupportConfig> CONFIG_FILE;
    public static DeathRecoveryModule DEATH_RECOVERY;
    public static PotionRestockModule POTION_RESTOCK;
    public static RaidSpotModule RAID_SPOT;

    @Override
    public void onLoad(final PluginAPI pluginAPI) {
        LOG = pluginAPI.getLogger();
        LOG.info("RaidSupport {} loading (MC {})", BuildConstants.VERSION, BuildConstants.MC_VERSION);

        CONFIG_FILE = new JsonConfigFile<>(PluginPaths.configFile(BuildConstants.PLUGIN_ID), RaidSupportConfig.class);
        try {
            CONFIG = CONFIG_FILE.loadOrCreate(RaidSupportConfig::new);
        } catch (final IOException e) {
            LOG.error("raid-support: failed to load {}: {}; using in-memory defaults until the file is fixed",
                CONFIG_FILE.file(), e.getMessage());
            CONFIG = new RaidSupportConfig();
        }
        CONFIG.normalize();
        applyEnvOverrides(CONFIG, "startup");
        CONFIG.normalize();

        DEATH_RECOVERY = new DeathRecoveryModule();
        POTION_RESTOCK = new PotionRestockModule();
        RAID_SPOT = new RaidSpotModule();
        pluginAPI.registerModule(DEATH_RECOVERY);
        pluginAPI.registerModule(POTION_RESTOCK);
        pluginAPI.registerModule(RAID_SPOT);
        pluginAPI.registerCommand(new RaidSupportCommand());

        CONFIG_FILE.watch(
            fresh -> {
                try {
                    applyConfig(fresh, "file change");
                } catch (final Exception e) {
                    LOG.warn("raid-support: config change rejected: {}", e.getMessage());
                }
            },
            e -> LOG.warn("raid-support: config watcher: {}", e.getMessage())
        );

        warnIfIncomplete();
        LOG.info("RaidSupport loaded. config: {} (hot reload on)", CONFIG_FILE.file());
    }

    /**
     * 应用一份新配置（文件热重载 / 命令 reload 共用）。
     *
     * <p>没有必须联网或必须可用的字段，所以不拒绝整份配置；
     * 数值会被 {@link RaidSupportConfig#normalize()} 夹到安全范围，缺失的开关只影响对应模块。
     */
    public static synchronized void applyConfig(final RaidSupportConfig fresh, final String source) {
        if (fresh == null) return;
        RaidSupportConfig.copyInto(CONFIG, fresh);
        applyEnvOverrides(CONFIG, source);
        syncModules();
        LOG.info("raid-support: config reloaded ({}), enabled={} deathRecovery={} restock={} stash={}",
            source, CONFIG.enabled, CONFIG.deathRecovery.enabled, CONFIG.potionRestock.enabled, CONFIG.stash.enabled);
        warnIfIncomplete();
    }

    /** 按配置同步两个模块的启用状态；模块/命令本身始终注册。 */
    /**
     * Docker 友好的覆盖项。环境变量只修改内存中的配置，不写回 JSON；
     * 每次文件热重载后重新应用，保证 env 的优先级高于文件。
     */
    private static void applyEnvOverrides(final RaidSupportConfig config, final String source) {
        if (config == null) return;
        boolean changed = false;
        final Boolean enabled = EnvConfig.bool("ZP_RAID_ENABLED");
        if (enabled != null) { config.enabled = enabled; changed = true; }
        final Integer minPotions = EnvConfig.integer("ZP_RAID_MIN_POTIONS");
        if (minPotions != null) { config.potionRestock.minPotions = minPotions; changed = true; }
        final Integer slots = EnvConfig.integer("ZP_RAID_WITHDRAW_SLOTS");
        if (slots != null) { config.potionRestock.withdrawSlots = slots; changed = true; }
        final Integer x = EnvConfig.integer("ZP_RAID_STASH_X");
        final Integer y = EnvConfig.integer("ZP_RAID_STASH_Y");
        final Integer z = EnvConfig.integer("ZP_RAID_STASH_Z");
        if (x != null && y != null && z != null) {
            config.stash.x = x;
            config.stash.y = y;
            config.stash.z = z;
            config.stash.enabled = true;
            changed = true;
        }
        final Boolean stashEnabled = EnvConfig.bool("ZP_RAID_STASH_ENABLED");
        if (stashEnabled != null) { config.stash.enabled = stashEnabled; changed = true; }
        final Integer spotX = EnvConfig.integer("ZP_RAID_SPOT_X");
        final Integer spotY = EnvConfig.integer("ZP_RAID_SPOT_Y");
        final Integer spotZ = EnvConfig.integer("ZP_RAID_SPOT_Z");
        if (spotX != null && spotY != null && spotZ != null) {
            config.raidSpot.x = spotX;
            config.raidSpot.y = spotY;
            config.raidSpot.z = spotZ;
            config.raidSpot.enabled = true;
            changed = true;
        }
        final Boolean spotEnabled = EnvConfig.bool("ZP_RAID_SPOT_ENABLED");
        if (spotEnabled != null) { config.raidSpot.enabled = spotEnabled; changed = true; }
        config.normalize();
        if (changed) LOG.info("raid-support: environment overrides applied ({})", source);
    }

    public static void syncModules() {
        if (DEATH_RECOVERY != null) DEATH_RECOVERY.syncEnabledFromConfig();
        if (POTION_RESTOCK != null) POTION_RESTOCK.syncEnabledFromConfig();
        if (RAID_SPOT != null) RAID_SPOT.syncEnabledFromConfig();
    }

    /** 命令 `raidSupport on/off` 使用：先改内存，再立即落盘。 */
    public static synchronized void saveConfig() throws IOException {
        if (CONFIG_FILE == null) throw new IOException("config file is not initialized");
        CONFIG_FILE.save(CONFIG);
    }

    /** 命令 `raidSupport reload` 使用：重新读取文件并应用。 */
    public static synchronized void reloadConfig() throws IOException {
        applyConfig(CONFIG_FILE.loadOrCreate(RaidSupportConfig::new), "manual reload");
    }

    public static Path configPath() {
        return CONFIG_FILE == null ? null : CONFIG_FILE.file();
    }

    private static void warnIfIncomplete() {
        if (CONFIG.enabled && CONFIG.potionRestock.enabled && !CONFIG.stash.enabled) {
            LOG.warn("raid-support: potionRestock is enabled but stash.enabled=false; "
                + "set stash coordinates in {} to allow restocking", CONFIG_FILE.file());
        }
        if (CONFIG.enabled && CONFIG.potionRestock.enabled && CONFIG.stash.enabled
            && CONFIG.potionRestock.minPotions < 1) {
            LOG.warn("raid-support: potionRestock.minPotions={} means restock never triggers",
                CONFIG.potionRestock.minPotions);
        }
        if (CONFIG.enabled && CONFIG.raidSpot.enabled
            && CONFIG.raidSpot.x == 0 && CONFIG.raidSpot.y == 64 && CONFIG.raidSpot.z == 0) {
            LOG.warn("raid-support: raidSpot.enabled=true but coordinates are still the default [0, 64, 0]; "
                + "set raidSpot.x/y/z in {} or disable raidSpot", CONFIG_FILE.file());
        }
    }
}
