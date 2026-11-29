package ltd.ws01.zenithproxy.suite.raid;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.TranslatableComponent;

import static com.zenith.Globals.CACHE;

/**
 * 袭击状态判定：bossbar 标题以 {@code event.minecraft.raid} 开头且不是 victory。
 *
 * <p>放在 shared 是因为 {@code raid-support} 和 {@code food-restock} 都需要判断
 * 「现在是不是袭击中」，但它们不能互相 compile 依赖。
 */
public final class RaidBossBar {

    private RaidBossBar() {}

    public static boolean isActive() {
        for (final var bossBar : CACHE.getBossBarCache().getBossBars().values()) {
            if (isRaidTitle(bossBar.getTitle())) return true;
        }
        return false;
    }

    public static boolean isRaidTitle(final Component component) {
        if (component == null) return false;
        if (component instanceof TranslatableComponent translatable) {
            final String key = translatable.key();
            return key.startsWith("event.minecraft.raid") && !key.contains("victory");
        }
        for (final Component child : component.children()) {
            if (isRaidTitle(child)) return true;
        }
        return false;
    }
}
