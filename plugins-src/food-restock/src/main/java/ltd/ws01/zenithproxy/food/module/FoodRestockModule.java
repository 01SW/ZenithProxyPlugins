package ltd.ws01.zenithproxy.food.module;

import com.github.rfresh2.EventConsumer;
import com.zenith.cache.data.inventory.Container;
import com.zenith.event.client.ClientBotTick;
import com.zenith.event.module.AutoEatOutOfFoodEvent;
import com.zenith.feature.inventory.InventoryActionRequest;
import com.zenith.feature.inventory.actions.CloseContainer;
import com.zenith.feature.inventory.util.InventoryActionMacros;
import com.zenith.module.api.Module;
import com.zenith.util.RequestFuture;
import ltd.ws01.zenithproxy.food.FoodRestockConfig;
import ltd.ws01.zenithproxy.food.FoodRestockPlugin;
import ltd.ws01.zenithproxy.food.FoodUtil;
import ltd.ws01.zenithproxy.suite.inventory.NativeInventoryModules;
import ltd.ws01.zenithproxy.suite.raid.RaidBossBar;
import ltd.ws01.zenithproxy.suite.task.TaskCoordinator;
import org.geysermc.mcprotocollib.protocol.packet.ingame.serverbound.inventory.ServerboundContainerClosePacket;

import java.util.List;

import static com.github.rfresh2.EventConsumer.of;
import static com.zenith.Globals.BARITONE;
import static com.zenith.Globals.CACHE;
import static com.zenith.Globals.INVENTORY;

/**
 * 食物数量低于阈值时，从指定箱子取食物。
 *
 * <p>原生 {@code AutoEat} 只会从背包找食物，没食物时发 {@code AutoEatOutOfFoodEvent} 警告，
 * 不会开箱补货；本模块补上这一段。它复用 {@code raid-support} 的容器状态机思路：
 * <pre>
 * IDLE → SETTLING（暂停原生背包模块）→ WAITING_OPEN（右键 + 等容器）
 *      → SETTLING_CONTENT（等内容）→ WITHDRAWING → WAITING_WITHDRAW
 *      → CLOSING → WAITING_CLOSE → IDLE
 * </pre>
 *
 * <p>与药水补给同时存在时，通过 {@link TaskCoordinator} 串行化：
 * 药水优先级 30k > 食物 20k；被更高优先级抢占时关箱、停止寻路、恢复原生模块，
 * 等对方释放后再重新尝试。
 */
public class FoodRestockModule extends Module implements TaskCoordinator.Task {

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

    private static final String TASK_ID = "food-restock";

    private volatile State state = State.IDLE;
    private int ticks;
    private volatile long cooldownUntil;
    private volatile int aliveTicks;
    private volatile int containerId;
    private volatile boolean forced;
    private volatile boolean urgent;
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
        final FoodRestockConfig config = FoodRestockPlugin.CONFIG;
        return config != null && config.enabled;
    }

    /** 高于 AutoArmor(12000)，低于药水补给(13000)。 */
    public int getPriority() {
        return 12500;
    }

    @Override
    public List<EventConsumer<?>> registerEvents() {
        return List.of(
            of(ClientBotTick.class, this::handleTick),
            of(ClientBotTick.Stopped.class, event -> onBotStopped()),
            of(AutoEatOutOfFoodEvent.class, event -> {
                urgent = true;
                debug("AutoEat reported out of food");
            })
        );
    }

    @Override
    public void onEnable() {
        reset();
    }

    @Override
    public void onDisable() {
        final int openId = openContainerId();
        if (openId != 0) sendClientPacketAsync(new ServerboundContainerClosePacket(openId));
        reset();
    }

    private void onBotStopped() {
        if (BARITONE.isActive()) BARITONE.stop();
        reset();
    }

    private void handleTick(final ClientBotTick event) {
        final FoodRestockConfig config = FoodRestockPlugin.CONFIG;
        if (config == null) return;

        if (!CACHE.getPlayerCache().isAlive()) {
            aliveTicks = 0;
        } else if (aliveTicks < Integer.MAX_VALUE) {
            aliveTicks++;
        }

        if (state == State.IDLE) {
            if (!forced && System.currentTimeMillis() < cooldownUntil) return;
            if (!canStart(config)) {
                forced = false;
                return;
            }
            if (!acquireLeases()) return;
            start(config);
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
        if (config.onlyWhenNoRaid && state != State.CLOSING && state != State.WAITING_CLOSE
            && RaidBossBar.isActive()) {
            // 食物插件不依赖 raid-support jar；这里通过共享的 bossbar 逻辑判断。
            closeAndFinish(false, "raid started");
            return;
        }

        ticks++;
        switch (state) {
            case SETTLING -> {
                if (ticks >= Math.max(0, config.nativeSettleTicks)) openStash();
            }
            case WAITING_OPEN -> {
                final int openId = openContainerId();
                if (openId != 0) {
                    containerId = openId;
                    state = State.SETTLING_CONTENT;
                    ticks = 0;
                    debug("food stash container {} opened", containerId);
                } else if (ticks > Math.max(1, config.openTimeoutTicks)) {
                    closeAndFinish(false, "container did not open");
                }
            }
            case SETTLING_CONTENT -> {
                if (ticks < Math.max(0, config.contentSettleTicks)) return;
                if (countFoodInOpenContainer() <= 0) {
                    closeAndFinish(false, "no configured food in stash");
                    return;
                }
                state = State.WITHDRAWING;
                ticks = 0;
            }
            case WITHDRAWING -> withdraw(config);
            case WAITING_WITHDRAW -> {
                if (withdrawFuture == null) {
                    closeAndFinish(false, "withdraw request missing");
                    return;
                }
                if (withdrawFuture.isDone()) {
                    final boolean accepted = withdrawFuture.isAccepted();
                    if (!accepted) warn("withdraw request rejected");
                    closeAndFinish(accepted, accepted ? "withdrew food" : "withdraw request rejected");
                } else if (ticks > Math.max(1, config.withdrawTimeoutTicks)) {
                    closeAndFinish(false, "withdraw timeout");
                }
            }
            case CLOSING -> closeContainer(config);
            case WAITING_CLOSE -> {
                if (openContainerId() == 0) {
                    finish(closingSuccess, closingReason);
                } else if ((closeFuture != null && closeFuture.isDone())
                    || ticks > Math.max(1, config.closeTimeoutTicks)) {
                    if (openContainerId() != 0) {
                        sendClientPacketAsync(new ServerboundContainerClosePacket(containerId));
                    }
                    finish(closingSuccess, closingReason);
                }
            }
            case IDLE -> { }
        }
    }

    private boolean canStart(final FoodRestockConfig config) {
        if (!CACHE.getPlayerCache().isAlive()) return false;
        if (aliveTicks < Math.max(0, config.startupGraceTicks)) return false;
        if (config.onlyWhenNoRaid && RaidBossBar.isActive()) return false;
        if (openContainerId() != 0) return false;
        if (!config.stash.enabled) return false;
        if (FoodUtil.countFood(config) >= Math.max(0, config.minFoodItems)) {
            urgent = false;
            return false;
        }
        return forced || urgent || System.currentTimeMillis() >= cooldownUntil;
    }

    private boolean acquireLeases() {
        if (containerLease == null) {
            containerLease = TaskCoordinator.instance()
                .tryAcquire(TaskCoordinator.Resource.CONTAINER, this, TaskCoordinator.PRIORITY_FOOD_RESTOCK);
        }
        if (containerLease == null) return false;
        if (pathLease == null) {
            pathLease = TaskCoordinator.instance()
                .tryAcquire(TaskCoordinator.Resource.PATHING, this, TaskCoordinator.PRIORITY_FOOD_RESTOCK);
        }
        if (pathLease == null) {
            TaskCoordinator.instance().release(TaskCoordinator.Resource.CONTAINER, TASK_ID);
            containerLease = null;
            return false;
        }
        return true;
    }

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

    private void start(final FoodRestockConfig config) {
        suspendedModules = NativeInventoryModules.suspendAll();
        state = State.SETTLING;
        ticks = 0;
        lastMessage = "restocking food";
        info("restocking food (suspended {} native inventory module(s))",
            suspendedModules == null ? 0 : suspendedModules.suspendedCount());
    }

    private void openStash() {
        final FoodRestockConfig.Stash stash = FoodRestockPlugin.CONFIG.stash;
        try {
            final var future = BARITONE.rightClickBlock(stash.x, stash.y, stash.z);
            if (future.isDone() && !future.isAccepted()) {
                closeAndFinish(false, "right click rejected");
                return;
            }
            state = State.WAITING_OPEN;
            ticks = 0;
            debug("right clicked food stash at [{}, {}, {}]", stash.x, stash.y, stash.z);
        } catch (final Exception e) {
            closeAndFinish(false, "right click failed: " + e.getMessage());
        }
    }

    private void withdraw(final FoodRestockConfig config) {
        if (INVENTORY.hasActiveRequest()) {
            if (ticks > Math.max(1, config.withdrawTimeoutTicks)) {
                closeAndFinish(false, "inventory busy");
            }
            return;
        }
        final var actions = InventoryActionMacros.withdraw(
            containerId,
            stack -> FoodUtil.isFood(stack, config),
            Math.max(1, config.withdrawSlots));
        if (actions.isEmpty()) {
            closeAndFinish(false, "no food withdraw actions");
            return;
        }
        final RequestFuture future = INVENTORY.submit(InventoryActionRequest.builder()
            .owner(this)
            .priority(getPriority())
            .actions(actions)
            .build());
        if (future.isDone() && !future.isAccepted()) {
            if (ticks > Math.max(1, config.withdrawTimeoutTicks)) {
                closeAndFinish(false, "inventory request rejected");
            }
            return;
        }
        withdrawFuture = future;
        state = State.WAITING_WITHDRAW;
        ticks = 0;
        debug("withdrawing up to {} food slot(s)", config.withdrawSlots);
    }

    private void closeContainer(final FoodRestockConfig config) {
        if (openContainerId() == 0) {
            finish(closingSuccess, closingReason);
            return;
        }
        if (containerId == 0) containerId = openContainerId();
        if (INVENTORY.hasActiveRequest()) {
            if (ticks > Math.max(1, config.closeTimeoutTicks)) {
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
            if (ticks > Math.max(1, config.closeTimeoutTicks)) {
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
        final FoodRestockConfig config = FoodRestockPlugin.CONFIG;
        final int cooldown;
        if (config == null) {
            cooldown = 0;
        } else if (success) {
            cooldown = config.cooldownSeconds;
        } else if (reason != null && reason.startsWith("no configured food")) {
            cooldown = config.emptyStashCooldownSeconds;
        } else {
            cooldown = config.failureCooldownSeconds;
        }
        cooldownUntil = System.currentTimeMillis() + Math.max(0, cooldown) * 1000L;
        state = State.IDLE;
        ticks = 0;
        forced = false;
        urgent = false;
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
        urgent = false;
        containerId = 0;
        withdrawFuture = null;
        closeFuture = null;
        lastMessage = "idle";
    }

    private int openContainerId() {
        return CACHE.getPlayerCache().getInventoryCache().getOpenContainerId();
    }

    private int countFoodInOpenContainer() {
        final Container container = CACHE.getPlayerCache().getInventoryCache().getOpenContainer();
        if (container == null || container.getContainerId() == 0) return 0;
        final FoodRestockConfig config = FoodRestockPlugin.CONFIG;
        final int topEnd = Math.max(0, container.getSize() - 36);
        int count = 0;
        for (int i = 0; i < topEnd; i++) {
            final var stack = container.getItemStack(i);
            if (FoodUtil.isFood(stack, config)) count += stack.getAmount();
        }
        return count;
    }

    /**
     * 命令 {@code foodRestock now} 使用。
     *
     * @return null 表示已接受；否则是拒绝原因
     */
    public String requestRestock() {
        final FoodRestockConfig config = FoodRestockPlugin.CONFIG;
        if (config == null) return "plugin config not loaded";
        if (!config.enabled) return "food restock is disabled";
        if (!config.stash.enabled) return "stash is disabled (set stash.enabled + coordinates)";
        if (state != State.IDLE) return "restock already in progress: " + state;
        if (!CACHE.getPlayerCache().isAlive()) return "player is not alive";
        if (aliveTicks < Math.max(0, config.startupGraceTicks)) {
            return "inventory is still syncing; try again in a moment";
        }
        if (config.onlyWhenNoRaid && RaidBossBar.isActive()) return "raid is active";
        if (FoodUtil.countFood(config) >= Math.max(0, config.minFoodItems)) {
            return "already have enough food (" + FoodUtil.countFood(config) + ")";
        }
        forced = true;
        return null;
    }

    public Status status() {
        final long remaining = Math.max(0, cooldownUntil - System.currentTimeMillis()) / 1000L;
        final FoodRestockConfig config = FoodRestockPlugin.CONFIG;
        return new Status(
            state,
            config == null ? 0 : FoodUtil.countFood(config),
            FoodUtil.foodLevel(),
            remaining,
            lastMessage);
    }

    public record Status(State state, int foodCount, int foodLevel, long cooldownSeconds, String message) {}
}
