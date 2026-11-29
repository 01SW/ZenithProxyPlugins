package ltd.ws01.zenithproxy.food;

import com.zenith.mc.item.ItemRegistry;
import org.geysermc.mcprotocollib.protocol.data.game.item.ItemStack;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 食物谓词：只认 FoodRegistry 的安全食物，默认排除金苹果，支持白名单。
 */
class FoodUtilTest {

    @Test
    void acceptsSafeFoodAndRejectsNonFood() {
        final FoodRestockConfig config = new FoodRestockConfig();
        config.normalize();

        assertTrue(FoodUtil.isFood(new ItemStack(ItemRegistry.COOKED_BEEF.id(), 3), config));
        assertFalse(FoodUtil.isFood(new ItemStack(ItemRegistry.DIAMOND_SWORD.id(), 1), config));
        assertFalse(FoodUtil.isFood(null, config));
    }

    @Test
    void excludesGoldenAppleByDefault() {
        final FoodRestockConfig config = new FoodRestockConfig();
        config.normalize();

        assertFalse(FoodUtil.isFood(new ItemStack(ItemRegistry.GOLDEN_APPLE.id(), 1), config));
    }

    @Test
    void whitelistRestrictsFoodNames() {
        final FoodRestockConfig config = new FoodRestockConfig();
        config.foods.add("cooked_beef");
        config.normalize();

        assertTrue(FoodUtil.isFood(new ItemStack(ItemRegistry.COOKED_BEEF.id(), 1), config));
        assertFalse(FoodUtil.isFood(new ItemStack(ItemRegistry.BREAD.id(), 1), config));
    }
}
