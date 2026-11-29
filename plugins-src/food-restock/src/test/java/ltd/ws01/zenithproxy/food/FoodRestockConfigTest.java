package ltd.ws01.zenithproxy.food;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FoodRestockConfigTest {

    @Test
    void defaultsAreSane() {
        final FoodRestockConfig config = new FoodRestockConfig();
        config.normalize();

        assertTrue(config.enabled);
        assertTrue(config.onlyWhenNoRaid);
        assertEquals(16, config.minFoodItems);
        assertEquals(1, config.withdrawSlots);
        assertFalse(config.stash.enabled);
        assertTrue(config.excludeFoods.contains("golden_apple"));
    }

    @Test
    void copyIntoReplacesNestedAndNormalizes() {
        final FoodRestockConfig target = new FoodRestockConfig();
        final FoodRestockConfig source = new FoodRestockConfig();
        source.enabled = false;
        source.minFoodItems = -5;
        source.withdrawSlots = 0;
        source.foods.add("cooked_beef");
        source.stash.enabled = true;
        source.stash.x = 10;
        source.stash.y = 64;
        source.stash.z = -10;

        FoodRestockConfig.copyInto(target, source);

        assertFalse(target.enabled);
        assertEquals(0, target.minFoodItems);
        assertEquals(1, target.withdrawSlots);
        assertTrue(target.foods.contains("cooked_beef"));
        assertTrue(target.stash.enabled);
        assertEquals(10, target.stash.x);
        assertEquals(-10, target.stash.z);
    }

    @Test
    void nullSectionsFallBackToDefaults() {
        final FoodRestockConfig target = new FoodRestockConfig();
        final FoodRestockConfig source = new FoodRestockConfig();
        source.foods = null;
        source.excludeFoods = null;
        source.stash = null;

        FoodRestockConfig.copyInto(target, source);

        assertNotNull(target.foods);
        assertNotNull(target.excludeFoods);
        assertNotNull(target.stash);
    }
}
