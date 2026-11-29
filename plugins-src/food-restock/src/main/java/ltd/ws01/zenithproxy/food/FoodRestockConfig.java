package ltd.ws01.zenithproxy.food;

import java.util.HashSet;
import java.util.Set;

/**
 * {@code food-restock} 的配置，保存为 {@code config/food-restock/config.json}。
 *
 * <p>原生 AutoEat 只会在背包里找食物，吃完只会发 {@code AutoEatOutOfFoodEvent} 警告；
 * 本插件监听这个事件，并在食物数量低于 {@link #minFoodItems} 时去指定箱子取食物。
 */
public class FoodRestockConfig {

    public boolean enabled = true;

    /** 袭击中是否允许离开攻击点去补给；默认关闭，避免把 bot 拉出农场。 */
    public boolean onlyWhenNoRaid = true;

    /** 背包内食物总数低于这个值才补货（按 stack amount 累加）。 */
    public int minFoodItems = 16;

    /** 单次最多取多少个槽位；默认 1 即一组。 */
    public int withdrawSlots = 1;

    /** 成功后冷却（秒）。 */
    public int cooldownSeconds = 30;

    /** 失败/中止后的冷却（秒）。 */
    public int failureCooldownSeconds = 5;

    /** 箱子里没有可取食物时的冷却（秒），避免空箱时每 5 秒开一次。 */
    public int emptyStashCooldownSeconds = 300;

    /** 暂停原生背包模块后等待多少 tick 再右键。 */
    public int nativeSettleTicks = 5;

    /** 刚上线/刚复活时等待库存同步的 tick 数；避免把空缓存误判为“没有食物”。 */
    public int startupGraceTicks = 60;

    public int openTimeoutTicks = 100;
    public int contentSettleTicks = 10;
    public int withdrawTimeoutTicks = 100;
    public int closeTimeoutTicks = 60;

    /**
     * 允许从箱子取的食物名（{@code FoodData.name()}，如 {@code cooked_beef}）。
     * 空集合表示「任何安全食物」。
     */
    public Set<String> foods = new HashSet<>();

    /** 永远不取的食物，默认排除金苹果，避免把贵重物品当口粮。 */
    public Set<String> excludeFoods = new HashSet<>(Set.of("golden_apple", "enchanted_golden_apple"));

    public Stash stash = new Stash();

    public void normalize() {
        if (foods == null) foods = new HashSet<>();
        if (excludeFoods == null) excludeFoods = new HashSet<>();
        if (stash == null) stash = new Stash();
        minFoodItems = Math.max(0, minFoodItems);
        withdrawSlots = Math.max(1, withdrawSlots);
        cooldownSeconds = Math.max(0, cooldownSeconds);
        failureCooldownSeconds = Math.max(0, failureCooldownSeconds);
        emptyStashCooldownSeconds = Math.max(0, emptyStashCooldownSeconds);
        nativeSettleTicks = Math.max(0, nativeSettleTicks);
        startupGraceTicks = Math.max(0, startupGraceTicks);
        openTimeoutTicks = Math.max(1, openTimeoutTicks);
        contentSettleTicks = Math.max(0, contentSettleTicks);
        withdrawTimeoutTicks = Math.max(1, withdrawTimeoutTicks);
        closeTimeoutTicks = Math.max(1, closeTimeoutTicks);
    }

    public static void copyInto(final FoodRestockConfig target, final FoodRestockConfig source) {
        target.enabled = source.enabled;
        target.onlyWhenNoRaid = source.onlyWhenNoRaid;
        target.minFoodItems = source.minFoodItems;
        target.withdrawSlots = source.withdrawSlots;
        target.cooldownSeconds = source.cooldownSeconds;
        target.failureCooldownSeconds = source.failureCooldownSeconds;
        target.emptyStashCooldownSeconds = source.emptyStashCooldownSeconds;
        target.nativeSettleTicks = source.nativeSettleTicks;
        target.startupGraceTicks = source.startupGraceTicks;
        target.openTimeoutTicks = source.openTimeoutTicks;
        target.contentSettleTicks = source.contentSettleTicks;
        target.withdrawTimeoutTicks = source.withdrawTimeoutTicks;
        target.closeTimeoutTicks = source.closeTimeoutTicks;
        target.foods = source.foods == null ? new HashSet<>() : source.foods;
        target.excludeFoods = source.excludeFoods == null ? new HashSet<>() : source.excludeFoods;
        target.stash = source.stash == null ? new Stash() : source.stash;
        target.normalize();
    }

    public static class Stash {
        public boolean enabled = false;
        public int x = 0;
        public int y = 64;
        public int z = 0;
    }
}
