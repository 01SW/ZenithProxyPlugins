package ltd.ws01.zenithproxy.raid;

/**
 * {@code raid-support} 的配置，保存为 {@code config/raid-support/config.json}。
 *
 * <p>所有字段都是基础类型 / 简单 POJO，便于 Gson 序列化。字段缺失时由 Java 默认值补足；
 * 显式写 0 或负数会被 {@link #normalize()} 夹到安全范围，避免一个笔误让状态机空转。
 */
public class RaidSupportConfig {

    /** 插件总开关；关闭时两个模块都会 disable。 */
    public boolean enabled = true;

    /** 打开后模块会输出更多状态迁移日志（仍不会打印密码 / token）。 */
    public boolean debug = false;

    public DeathRecovery deathRecovery = new DeathRecovery();
    public PotionRestock potionRestock = new PotionRestock();
    public Stash stash = new Stash();

    /** 每次脱战/上线/被击退后先回到这个击杀点，再让 AutoOmen 喝药。 */
    public RaidSpot raidSpot = new RaidSpot();

    /** 把明显不可能的数值修正到安全值；在加载 / 热重载后调用。 */
    public void normalize() {
        if (deathRecovery == null) deathRecovery = new DeathRecovery();
        if (potionRestock == null) potionRestock = new PotionRestock();
        if (stash == null) stash = new Stash();
        if (raidSpot == null) raidSpot = new RaidSpot();
        raidSpot.tolerance = Math.max(0.25, raidSpot.tolerance);
        raidSpot.pathTimeoutSeconds = Math.max(1, raidSpot.pathTimeoutSeconds);
        raidSpot.retryCooldownSeconds = Math.max(0, raidSpot.retryCooldownSeconds);
        deathRecovery.pathTimeoutSeconds = Math.max(1, deathRecovery.pathTimeoutSeconds);
        deathRecovery.collectTicks = Math.max(0, deathRecovery.collectTicks);
        deathRecovery.retries = Math.max(0, deathRecovery.retries);
        deathRecovery.respawnTimeoutTicks = Math.max(1, deathRecovery.respawnTimeoutTicks);
        deathRecovery.postRespawnDelayTicks = Math.max(0, deathRecovery.postRespawnDelayTicks);
        potionRestock.minPotions = Math.max(0, potionRestock.minPotions);
        potionRestock.withdrawSlots = Math.max(1, potionRestock.withdrawSlots);
        potionRestock.cooldownSeconds = Math.max(0, potionRestock.cooldownSeconds);
        potionRestock.failureCooldownSeconds = Math.max(0, potionRestock.failureCooldownSeconds);
        potionRestock.emptyStashCooldownSeconds = Math.max(0, potionRestock.emptyStashCooldownSeconds);
        potionRestock.omenSettleTicks = Math.max(0, potionRestock.omenSettleTicks);
        potionRestock.openTimeoutTicks = Math.max(1, potionRestock.openTimeoutTicks);
        potionRestock.contentSettleTicks = Math.max(0, potionRestock.contentSettleTicks);
        potionRestock.withdrawTimeoutTicks = Math.max(1, potionRestock.withdrawTimeoutTicks);
        potionRestock.closeTimeoutTicks = Math.max(1, potionRestock.closeTimeoutTicks);
    }

    /**
     * 把新配置逐字段覆盖到稳定实例上；不替换 {@link RaidSupportPlugin#CONFIG} 引用。
     * 嵌套对象可以为 null（Gson 遇到 {@code "stash": null}），这里回退到默认值。
     */
    public static void copyInto(final RaidSupportConfig target, final RaidSupportConfig source) {
        target.enabled = source.enabled;
        target.debug = source.debug;
        target.deathRecovery = source.deathRecovery == null ? new DeathRecovery() : source.deathRecovery;
        target.potionRestock = source.potionRestock == null ? new PotionRestock() : source.potionRestock;
        target.stash = source.stash == null ? new Stash() : source.stash;
        target.raidSpot = source.raidSpot == null ? new RaidSpot() : source.raidSpot;
        target.normalize();
    }

    /** 死亡后走回死亡点、等待拾取、校验装备。 */
    public static class DeathRecovery {
        public boolean enabled = true;
        /** 单次寻路超时（秒）。 */
        public int pathTimeoutSeconds = 15;
        /** 到达后原地等待拾取的 tick 数（20 tick = 1 秒）。 */
        public int collectTicks = 40;
        /** 没捡到装备时换相邻点重试的次数。 */
        public int retries = 2;
        /** 等待 AutoRespawn 复活的 tick 数；超时后放弃本次恢复。 */
        public int respawnTimeoutTicks = 200;
        /** 复活后延迟多少 tick 再寻路，等待区块/实体加载。 */
        public int postRespawnDelayTicks = 30;
    }

    /** 无袭击且药水不足时，去药水箱取不祥之瓶。 */
    public static class PotionRestock {
        public boolean enabled = true;
        /** 少于这个数量才补货。 */
        public int minPotions = 2;
        /** 单次最多从箱子取多少个槽位。 */
        public int withdrawSlots = 6;
        /** 成功后冷却（秒），避免反复开箱。 */
        public int cooldownSeconds = 30;
        /** 失败/中止后的冷却（秒），避免故障时刷屏。 */
        public int failureCooldownSeconds = 5;
        /** 箱子里没有不祥之瓶时的冷却（秒），避免空箱时反复开箱。 */
        public int emptyStashCooldownSeconds = 300;
        /** 关闭 AutoOmen 后等待多少 tick，让它当前的喝药/换手动作结束。 */
        public int omenSettleTicks = 5;
        /** 刚上线/刚复活时等待库存同步的 tick 数；避免把空缓存误判为“没有不祥之瓶”。 */
        public int startupGraceTicks = 60;
        /** 右键后等待容器打开的 tick 数。 */
        public int openTimeoutTicks = 100;
        /** 容器打开后等待内容同步的 tick 数。 */
        public int contentSettleTicks = 10;
        /** 等待取出动作完成的 tick 数。 */
        public int withdrawTimeoutTicks = 100;
        /** 等待关箱完成的 tick 数。 */
        public int closeTimeoutTicks = 60;
    }

    /** 击杀点：脱战后先回到这里，再允许 AutoOmen 喝药。 */
    public static class RaidSpot {
        public boolean enabled = true;
        public int x = -121563;
        public int y = 36;
        public int z = 82291;
        /** 允许的误差（格）。 */
        public double tolerance = 1.0;
        public int pathTimeoutSeconds = 10;
        public int retryCooldownSeconds = 5;
    }

    /** 药水箱坐标；必须能被 bot 在交互距离内右键到。 */
    public static class Stash {
        public boolean enabled = false;
        public int x = 0;
        public int y = 64;
        public int z = 0;
    }
}
