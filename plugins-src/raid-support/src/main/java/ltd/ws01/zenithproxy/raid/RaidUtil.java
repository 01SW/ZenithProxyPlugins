package ltd.ws01.zenithproxy.raid;

import com.zenith.cache.data.inventory.Container;
import com.zenith.mc.item.ItemData;
import com.zenith.mc.item.ItemRegistry;
import com.zenith.mc.item.ToolType;
import com.zenith.feature.inventory.util.InventoryUtil;
import org.geysermc.mcprotocollib.protocol.data.game.item.ItemStack;
import ltd.ws01.zenithproxy.suite.raid.RaidBossBar;

import static com.zenith.Globals.CACHE;

/**
 * 袭击农场插件共用的小工具：raid 判定、不祥之瓶计数、装备检查。
 *
 * <p>只读缓存，不发包、不修改状态，便于在 tick / 命令线程调用。
 */
public final class RaidUtil {

    private RaidUtil() {}

    /** 是否处于袭击中；委托给 shared 的 bossbar 判定。 */
    public static boolean isRaidActive() {
        return RaidBossBar.isActive();
    }

    /** 递归判断 bossbar 标题是否是袭击条；victory 条不算。 */
    public static boolean isRaidTitle(final net.kyori.adventure.text.Component component) {
        return RaidBossBar.isRaidTitle(component);
    }

    /** 玩家背包里不祥之瓶的总数量（按 stack amount 累加）。 */
    public static int countOminousBottles() {
        int count = 0;
        for (final ItemStack stack : CACHE.getPlayerCache().getPlayerInventory()) {
            if (isOminousBottle(stack)) count += stack.getAmount();
        }
        return count;
    }

    public static boolean isOminousBottle(final ItemStack stack) {
        return stack != null && stack != Container.EMPTY_STACK
            && stack.getId() == ItemRegistry.OMINOUS_BOTTLE.id();
    }

    /**
     * 背包（含快捷栏/副手，不含已穿戴的护甲槽）里是否有剑或任意护甲。
     *
     * <p>刻意不用 {@code getPlayerInventory()} 全量遍历：那会包含 5–8 号护甲槽，
     * AutoArmor 把掉落物穿上后就会误判“已经捡回来了”。
     */
    public static boolean hasGear() {
        return InventoryUtil.searchPlayerInventory(RaidUtil::isGear) != -1;
    }

    public static boolean isGear(final ItemStack stack) {
        if (stack == null || stack == Container.EMPTY_STACK) return false;
        final ItemData data = ItemRegistry.REGISTRY.get(stack.getId());
        if (data == null) return false;
        if (data.toolTag() != null && data.toolTag().type() == ToolType.SWORD) return true;
        final String name = data.name();
        return name.endsWith("_helmet")
            || name.endsWith("_chestplate")
            || name.endsWith("_leggings")
            || name.endsWith("_boots");
    }
}
