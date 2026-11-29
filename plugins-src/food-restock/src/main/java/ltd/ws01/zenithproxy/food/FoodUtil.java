package ltd.ws01.zenithproxy.food;

import com.zenith.cache.data.inventory.Container;
import com.zenith.mc.food.FoodData;
import com.zenith.mc.food.FoodRegistry;
import org.geysermc.mcprotocollib.protocol.data.game.item.ItemStack;

import static com.zenith.Globals.CACHE;

/**
 * 食物识别与计数。只读缓存，不修改背包。
 */
public final class FoodUtil {

    private FoodUtil() {}

    /** 玩家背包（含快捷栏/副手）里的食物总数量。 */
    public static int countFood(final FoodRestockConfig config) {
        int count = 0;
        for (final ItemStack stack : CACHE.getPlayerCache().getPlayerInventory()) {
            if (isFood(stack, config)) count += stack.getAmount();
        }
        return count;
    }

    /** 是否是可作为口粮的食物；排除不安全食物和配置里的黑名单。 */
    public static boolean isFood(final ItemStack stack, final FoodRestockConfig config) {
        if (stack == null || stack == Container.EMPTY_STACK) return false;
        final FoodData food = FoodRegistry.REGISTRY.get(stack.getId());
        if (food == null || !food.isSafeFood()) return false;
        final String name = food.name();
        if (config.excludeFoods != null && config.excludeFoods.contains(name)) return false;
        return config.foods == null || config.foods.isEmpty() || config.foods.contains(name);
    }

    /** 当前饥饿值（0–20），仅用于 status 展示。 */
    public static int foodLevel() {
        return CACHE.getPlayerCache().getThePlayer().getFood();
    }
}
