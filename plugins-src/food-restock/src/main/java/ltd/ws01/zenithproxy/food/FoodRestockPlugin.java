package ltd.ws01.zenithproxy.food;

import com.zenith.plugin.api.Plugin;
import com.zenith.plugin.api.PluginAPI;
import com.zenith.plugin.api.ZenithProxyPlugin;
import ltd.ws01.zenithproxy.BuildConstants;
import ltd.ws01.zenithproxy.food.command.FoodRestockCommand;
import ltd.ws01.zenithproxy.food.module.FoodRestockModule;
import ltd.ws01.zenithproxy.suite.config.JsonConfigFile;
import ltd.ws01.zenithproxy.suite.config.PluginPaths;
import net.kyori.adventure.text.logger.slf4j.ComponentLogger;

import java.io.IOException;
import java.nio.file.Path;

/**
 * {@code food-restock} 插件入口。
 *
 * <p>补上原生 {@code AutoEat} 没有的能力：背包食物少于阈值时，从指定箱子取食物。
 * 配置在 {@code config/food-restock/config.json}，热重载与 {@code raid-support} 一致。
 */
@Plugin(
    id = BuildConstants.PLUGIN_ID,
    version = BuildConstants.VERSION,
    description = "Restock food from a configured stash when AutoEat runs low",
    url = "https://git.ws01.ltd/ws01/ZenithProxyPlugins",
    authors = {"ws01"},
    mcVersions = {BuildConstants.MC_VERSION}
)
public class FoodRestockPlugin implements ZenithProxyPlugin {

    public static ComponentLogger LOG;
    public static FoodRestockConfig CONFIG;
    public static JsonConfigFile<FoodRestockConfig> CONFIG_FILE;
    public static FoodRestockModule MODULE;

    @Override
    public void onLoad(final PluginAPI pluginAPI) {
        LOG = pluginAPI.getLogger();
        LOG.info("FoodRestock {} loading (MC {})", BuildConstants.VERSION, BuildConstants.MC_VERSION);

        CONFIG_FILE = new JsonConfigFile<>(PluginPaths.configFile(BuildConstants.PLUGIN_ID), FoodRestockConfig.class);
        try {
            CONFIG = CONFIG_FILE.loadOrCreate(FoodRestockConfig::new);
        } catch (final IOException e) {
            LOG.error("food-restock: failed to load {}: {}; using in-memory defaults until the file is fixed",
                CONFIG_FILE.file(), e.getMessage());
            CONFIG = new FoodRestockConfig();
        }
        CONFIG.normalize();

        MODULE = new FoodRestockModule();
        pluginAPI.registerModule(MODULE);
        pluginAPI.registerCommand(new FoodRestockCommand());

        CONFIG_FILE.watch(
            fresh -> {
                try {
                    applyConfig(fresh, "file change");
                } catch (final Exception e) {
                    LOG.warn("food-restock: config change rejected: {}", e.getMessage());
                }
            },
            e -> LOG.warn("food-restock: config watcher: {}", e.getMessage())
        );

        if (CONFIG.enabled && !CONFIG.stash.enabled) {
            LOG.warn("food-restock: stash.enabled=false; set stash coordinates in {} to allow restocking",
                CONFIG_FILE.file());
        }
        LOG.info("FoodRestock loaded. config: {} (hot reload on)", CONFIG_FILE.file());
    }

    public static synchronized void applyConfig(final FoodRestockConfig fresh, final String source) {
        if (fresh == null) return;
        FoodRestockConfig.copyInto(CONFIG, fresh);
        syncModule();
        LOG.info("food-restock: config reloaded ({}), enabled={} minFoodItems={} stash={}",
            source, CONFIG.enabled, CONFIG.minFoodItems, CONFIG.stash.enabled);
        if (CONFIG.enabled && !CONFIG.stash.enabled) {
            LOG.warn("food-restock: stash.enabled=false; restock will stay idle");
        }
    }

    public static void syncModule() {
        if (MODULE != null) MODULE.syncEnabledFromConfig();
    }

    public static synchronized void saveConfig() throws IOException {
        if (CONFIG_FILE == null) throw new IOException("config file is not initialized");
        CONFIG_FILE.save(CONFIG);
    }

    public static synchronized void reloadConfig() throws IOException {
        applyConfig(CONFIG_FILE.loadOrCreate(FoodRestockConfig::new), "manual reload");
    }

    public static Path configPath() {
        return CONFIG_FILE == null ? null : CONFIG_FILE.file();
    }
}
