package ltd.ws01.zenithproxy.raid.module;

import com.github.rfresh2.EventConsumer;
import com.zenith.cache.data.inventory.Container;
import com.zenith.event.client.ClientBotTick;
import com.zenith.feature.inventory.InventoryActionRequest;
import com.zenith.feature.inventory.actions.CloseContainer;
import com.zenith.feature.inventory.util.InventoryActionMacros;
import com.zenith.module.api.Module;
import com.zenith.util.RequestFuture;
import ltd.ws01.zenithproxy.raid.RaidSupportConfig;
import ltd.ws01.zenithproxy.raid.RaidSupportPlugin;
import ltd.ws01.zenithproxy.raid.RaidUtil;
import ltd.ws01.zenithproxy.suite.inventory.NativeInventoryModules;
import ltd.ws01.zenithproxy.suite.task.TaskCoordinator;
import org.geysermc.mcprotocollib.protocol.packet.ingame.serverbound.inventory.ServerboundContainerClosePacket;

import java.util.List;

import static com.github.rfresh2.EventConsumer.of;
import static com.zenith.Globals.BARITONE;
import static com.zenith.Globals.CACHE;
import static com.zenith.Globals.INVENTORY;

/**
 * 无袭击且背包药水不足时，去药水箱取不祥之瓶。
 *
 * <p>为什么补给期间要临时暂停原生背包模块（AutoOmen / AutoEat / AutoTotem / AutoArmor）：
 * {@code AbstractInventoryModule.switchToItem()} 在换物品前会先发 {@code CloseContainer}，
 * 会把我们正在开的箱子关掉。补给结束后按原状态恢复，见
 * {@link ltd.ws01.zenithproxy.suite.inventory.NativeInventoryModules}。
 *
 * <p>为什么用轮询而不是固定 delay：右键 future 完成不代表箱子已打开；
 * 开箱瞬间内容也可能是空的，必须等 {@code getOpenContainerId() != 0} 和内容同步；
 * 取货请求完成前也不能发关箱请求，否则 {@code InventoryManager} 会拒绝。
 *
 * <p>状态机：
 * <pre>
 * IDLE → SETTLING（等原生背包模块收尾）→ WAITING_OPEN（右键 + 等容器打开）
 *      → SETTLING_CONTENT（等内容同步）→ WITHDRAWING（提交取出）
 *      → WAITING_WITHDRAW（等取出完成）→ CLOSING → WAITING_CLOSE → IDLE
 * </pre>
 * 任何阶段检测到袭击 / 死亡 / 超时 → 关箱并中止；失败冷却避免刷屏。
 */
public class PotionRestockModule extends Module implements TaskCoordinator.Task {

    public enum State {
        IDLE,
        SETTLING,
        WAITING_OPEN,
        SETTLING_CONTENT,
        WITHDRAWING,
        WAITING_WITHDRAW,
        CLOSING,
        WAITING_CLOSE
    }

    private volatile State state = State.IDLE;
    private int ticks;
    private volatile long cooldownUntil;
    private volatile int aliveTicks;
    private static final String TASK_ID = "raid-support/potion-restock";

    private volatile int containerId;
    private volatile boolean forced;
    private volatile NativeInventoryModules.Handle suspendedModules;
    private volatile TaskCoordinator.Lease containerLease;
    private volatile TaskCoordinator.Lease pathLease;
    private volatile RequestFuture withdrawFuture;
    private volatile RequestFuture closeFuture;
    private boolean closingSuccess;
    private String closingReason = "";
    private volatile String lastMessage = "idle";

    @Override
    public String id() {
        return TASK_ID;
    }

    @Override
    public boolean enabledSetting() {
        final RaidSupportConfig config = RaidSupportPlugin.CONFIG;
        return config != null && config.enabled && config.potionRestock.enabled;
    }

    /** 高于 AutoArmor(12000)、AutoEat(11000)、AutoOmen(10000)，用于 InventoryManager 仲裁。 */
    public int getPriority() {
        return 13000;
    }

    @Override
    public List<EventConsumer<?>> registerEvents() {
        return List.of(
            of(ClientBotTick.class, this::handleTick),
            of(ClientBotTick.Stopped.class, event -> onBotStopped())
        );
    }

    @Override
    public void onEnable() {
        reset();
    }

    @Override
    public void onDisable() {
        final int openId = CACHE.getPlayerCache().getInventoryCache().getOpenContainerId();
        if (openId != 0) {
            // 模块被关闭（配置/命令）时尽力把箱子关掉，避免留下打开的容器
            sendClientPacketAsync(new ServerboundContainerClosePacket(openId));
        }
        reset();
    }

    private void onBotStopped() {
        if (BARITONE.isActive()) BARITONE.stop();
        reset();
    }

    private void handleTick(final ClientBotTick event) {
        final RaidSupportConfig config = RaidSupportPlugin.CONFIG;
        if (config == null) return;
        final RaidSupportConfig.PotionRestock cfg = config.potionRestock;

        if (!CACHE.getPlayerCache().isAlive()) {
            aliveTicks = 0;
        } else if (aliveTicks < Integer.MAX_VALUE) {
            aliveTicks++;
        }

        if (state == State.IDLE) {
            if (!forced && System.currentTimeMillis() < cooldownUntil) return;
            if (!canStart(cfg)) {
                forced = false;
                return;
            }
            if (!acquireLeases()) {
                // 资源被更高优先级任务占用：下个 tick 重试，不要阻塞
                return;
            }
            start(cfg);
            return;
        }

        if (state != State.CLOSING && state != State.WAITING_CLOSE && preemptedByHigherPriority()) {
            closeAndFinish(false, "preempted by higher priority task");
            return;
        }

        if (!CACHE.getPlayerCache().isAlive()) {
            closeAndFinish(false, "player died");
            return;
        }
        // 袭击中绝不补给；正在关箱的阶段也允许先完成关闭
        if (state != State.CLOSING && state != State.WAITING_CLOSE && RaidUtil.isRaidActive()) {
            closeAndFinish(false, "raid started");
            return;
        }

        ticks++;
        switch (state) {
            case SETTLING -> {
                if (ticks >= Math.max(0, cfg.omenSettleTicks)) openStash();
            }
            case WAITING_OPEN -> {
                final int openId = CACHE.getPlayerCache().getInventoryCache().getOpenContainerId();
                if (openId != 0) {
                    containerId = openId;
                    state = State.SETTLING_CONTENT;
                    ticks = 0;
                    debug("stash container {} opened", containerId);
                } else if (ticks > Math.max(1, cfg.openTimeoutTicks)) {
                    closeAndFinish(false, "container did not open");
                }
            }
            case SETTLING_CONTENT -> {
                if (ticks < Math.max(0, cfg.contentSettleTicks)) return;
                if (countPotionsInOpenContainer() <= 0) {
                    closeAndFinish(false, "no ominous bottle in stash");
                    return;
                }
                state = State.WITHDRAWING;
                ticks = 0;
            }
            case WITHDRAWING -> withdraw(cfg);
            case WAITING_WITHDRAW -> {
                if (withdrawFuture == null) {
                    closeAndFinish(false, "withdraw request missing");
                    return;
                }
                if (withdrawFuture.isDone()) {
                    final boolean accepted = withdrawFuture.isAccepted();
                    if (!accepted) warn("withdraw request rejected");
                    closeAndFinish(accepted, accepted ? "withdrew potions" : "withdraw request rejected");
                } else if (ticks > Math.max(1, cfg.withdrawTimeoutTicks)) {
                    closeAndFinish(false, "withdraw timeout");
                }
            }
            case CLOSING -> closeContainer(cfg);
            case WAITING_CLOSE -> {
                if (openContainerId() == 0) {
                    finish(closingSuccess, closingReason);
                } else if ((closeFuture != null && closeFuture.isDone())
                    || ticks > Math.max(1, cfg.closeTimeoutTicks)) {
                    if (openContainerId() != 0) {
                        sendClientPacketAsync(new ServerboundContainerClosePacket(containerId));
                    }
                    finish(closingSuccess, closingReason);
                }
            }
            case IDLE -> { }
        }
    }

    private boolean canStart(final RaidSupportConfig.PotionRestock cfg) {
        if (!CACHE.getPlayerCache().isAlive()) return false;
        if (aliveTicks < Math.max(0, cfg.startupGraceTicks)) return false;
        if (RaidUtil.isRaidActive()) return false;
        if (openContainerId() != 0) return false;
        if (!cfgConfig().stash.enabled) return false;
        // 死亡回位途中不抢 Baritone / 背包，否则两个状态机会互相打断
        final DeathRecoveryModule recovery = RaidSupportPlugin.DEATH_RECOVERY;
        if (recovery != null && recovery.isRecovering()) return false;
        if (RaidUtil.countOminousBottles() >= Math.max(0, cfg.minPotions)) return false;
        return forced || System.currentTimeMillis() >= cooldownUntil;
    }

    private RaidSupportConfig cfgConfig() {
        return RaidSupportPlugin.CONFIG;
    }

    /** 同时拿容器与寻路租约；任何一个拿不到就整体放弃，避免半持有资源。 */
    private boolean acquireLeases() {
        if (containerLease == null) {
            containerLease = TaskCoordinator.instance()
                .tryAcquire(TaskCoordinator.Resource.CONTAINER, this, TaskCoordinator.PRIORITY_POTION_RESTOCK);
        }
        if (containerLease == null) return false;
        if (pathLease == null) {
            pathLease = TaskCoordinator.instance()
                .tryAcquire(TaskCoordinator.Resource.PATHING, this, TaskCoordinator.PRIORITY_POTION_RESTOCK);
        }
        if (pathLease == null) {
            TaskCoordinator.instance().release(TaskCoordinator.Resource.CONTAINER, TASK_ID);
            containerLease = null;
            return false;
        }
        return true;
    }

    /** 被更高优先级任务标记抢占时，先停掉 Baritone，让死亡回位能马上用。 */
    private boolean preemptedByHigherPriority() {
        final boolean interrupted = (containerLease != null && containerLease.isInterrupted())
            || (pathLease != null && pathLease.isInterrupted());
        if (interrupted) {
            if (pathLease != null && BARITONE.isActive()) BARITONE.stop();
            releasePathing();
        }
        return interrupted;
    }

    private void releasePathing() {
        if (pathLease == null) return;
        TaskCoordinator.instance().release(TaskCoordinator.Resource.PATHING, TASK_ID);
        pathLease = null;
    }

    private void releaseLeases() {
        TaskCoordinator.instance().releaseAll(TASK_ID);
        containerLease = null;
        pathLease = null;
    }

    private void start(final RaidSupportConfig.PotionRestock cfg) {
        suspendedModules = NativeInventoryModules.suspendAll();
        state = State.SETTLING;
        ticks = 0;
        lastMessage = "restocking";
        info("restocking (suspended {} native inventory module(s))",
            suspendedModules == null ? 0 : suspendedModules.suspendedCount());
    }

    private void openStash() {
        final RaidSupportConfig.Stash stash = cfgConfig().stash;
        try {
            final var future = com.zenith.Globals.BARITONE.rightClickBlock(stash.x, stash.y, stash.z);
            if (future.isDone() && !future.isAccepted()) {
                closeAndFinish(false, "right click rejected");
                return;
            }
            state = State.WAITING_OPEN;
            ticks = 0;
            debug("right clicked stash at [{}, {}, {}]", stash.x, stash.y, stash.z);
        } catch (final Exception e) {
            closeAndFinish(false, "right click failed: " + e.getMessage());
        }
    }

    private void withdraw(final RaidSupportConfig.PotionRestock cfg) {
        if (INVENTORY.hasActiveRequest()) {
            if (ticks > Math.max(1, cfg.withdrawTimeoutTicks)) {
                closeAndFinish(false, "inventory busy");
            }
            return;
        }
        final var actions = InventoryActionMacros.withdraw(
            containerId, RaidUtil::isOminousBottle, Math.max(1, cfg.withdrawSlots));
        if (actions.isEmpty()) {
            closeAndFinish(false, "no withdraw actions");
            return;
        }
        final RequestFuture future = INVENTORY.submit(InventoryActionRequest.builder()
            .owner(this)
            .priority(getPriority())
            .actions(actions)
            .build());
        if (future.isDone() && !future.isAccepted()) {
            if (ticks > Math.max(1, cfg.withdrawTimeoutTicks)) {
                closeAndFinish(false, "inventory request rejected");
            }
            return;
        }
        withdrawFuture = future;
        state = State.WAITING_WITHDRAW;
        ticks = 0;
        debug("withdrawing up to {} slots", cfg.withdrawSlots);
    }

    private void closeContainer(final RaidSupportConfig.PotionRestock cfg) {
        if (openContainerId() == 0) {
            finish(closingSuccess, closingReason);
            return;
        }
        if (containerId == 0) containerId = openContainerId();
        if (INVENTORY.hasActiveRequest()) {
            if (ticks > Math.max(1, cfg.closeTimeoutTicks)) {
                sendClientPacketAsync(new ServerboundContainerClosePacket(containerId));
                finish(closingSuccess, closingReason);
            }
            return;
        }
        final RequestFuture future = INVENTORY.submit(InventoryActionRequest.builder()
            .owner(this)
            .priority(getPriority())
            .actions(List.of(new CloseContainer(containerId)))
            .build());
        if (future.isDone() && !future.isAccepted()) {
            if (ticks > Math.max(1, cfg.closeTimeoutTicks)) {
                sendClientPacketAsync(new ServerboundContainerClosePacket(containerId));
                finish(closingSuccess, closingReason);
            }
            return;
        }
        closeFuture = future;
        state = State.WAITING_CLOSE;
        ticks = 0;
    }

    private void closeAndFinish(final boolean success, final String reason) {
        closingSuccess = success;
        closingReason = reason;
        if (pathLease != null && BARITONE.isActive()) BARITONE.stop();
        releasePathing();
        if (openContainerId() == 0) {
            finish(success, reason);
            return;
        }
        if (containerId == 0) containerId = openContainerId();
        state = State.CLOSING;
        ticks = 0;
    }

    private void finish(final boolean success, final String reason) {
        restoreNativeModules();
        releaseLeases();
        final RaidSupportConfig config = RaidSupportPlugin.CONFIG;
        final int cooldown;
        if (config == null) {
            cooldown = 0;
        } else if (success) {
            cooldown = config.potionRestock.cooldownSeconds;
        } else if (reason != null && reason.startsWith("no ominous")) {
            cooldown = config.potionRestock.emptyStashCooldownSeconds;
        } else {
            cooldown = config.potionRestock.failureCooldownSeconds;
        }
        cooldownUntil = System.currentTimeMillis() + Math.max(0, cooldown) * 1000L;
        state = State.IDLE;
        ticks = 0;
        forced = false;
        containerId = 0;
        withdrawFuture = null;
        closeFuture = null;
        lastMessage = (success ? "ok: " : "aborted: ") + reason;
        if (success) info("{}", lastMessage);
        else warn("{}", lastMessage);
    }

    private void restoreNativeModules() {
        final NativeInventoryModules.Handle handle = suspendedModules;
        suspendedModules = null;
        if (handle != null) handle.restore();
    }

    private void reset() {
        if (pathLease != null && BARITONE.isActive()) BARITONE.stop();
        restoreNativeModules();
        releaseLeases();
        state = State.IDLE;
        ticks = 0;
        aliveTicks = 0;
        forced = false;
        containerId = 0;
        withdrawFuture = null;
        closeFuture = null;
        lastMessage = "idle";
    }

    private int openContainerId() {
        return CACHE.getPlayerCache().getInventoryCache().getOpenContainerId();
    }

    private int countPotionsInOpenContainer() {
        final Container container = CACHE.getPlayerCache().getInventoryCache().getOpenContainer();
        if (container == null || container.getContainerId() == 0) return 0;
        final int topEnd = Math.max(0, container.getSize() - 36);
        int count = 0;
        for (int i = 0; i < topEnd; i++) {
            final var stack = container.getItemStack(i);
            if (RaidUtil.isOminousBottle(stack)) count += stack.getAmount();
        }
        return count;
    }

    /**
     * 命令 {@code raidSupport now} 使用：强制下一次 tick 尝试补给。
     *
     * @return null 表示已接受；否则是拒绝原因
     */
    public String requestRestock() {
        final RaidSupportConfig config = RaidSupportPlugin.CONFIG;
        if (config == null) return "plugin config not loaded";
        if (!config.enabled || !config.potionRestock.enabled) return "potion restock is disabled";
        if (!config.stash.enabled) return "stash is disabled (set stash.enabled + coordinates)";
        if (state != State.IDLE) return "restock already in progress: " + state;
        final DeathRecoveryModule recovery = RaidSupportPlugin.DEATH_RECOVERY;
        if (recovery != null && recovery.isRecovering()) return "death recovery is in progress";
        if (!CACHE.getPlayerCache().isAlive()) return "player is not alive";
        if (RaidUtil.isRaidActive()) return "raid is active";
        if (RaidUtil.countOminousBottles() >= Math.max(0, config.potionRestock.minPotions)) {
            return "already have enough potions (" + RaidUtil.countOminousBottles() + ")";
        }
        if (openContainerId() != 0) return "another container is already open";
        forced = true;
        return null;
    }

    public Status status() {
        final long remaining = Math.max(0, cooldownUntil - System.currentTimeMillis()) / 1000L;
        return new Status(state, RaidUtil.countOminousBottles(), RaidUtil.isRaidActive(), remaining, lastMessage);
    }

    public record Status(State state, int potions, boolean raidActive, long cooldownSeconds, String message) {}
}
