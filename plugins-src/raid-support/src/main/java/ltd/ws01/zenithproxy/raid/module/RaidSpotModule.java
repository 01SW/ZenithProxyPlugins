package ltd.ws01.zenithproxy.raid.module;

import com.github.rfresh2.EventConsumer;
import com.zenith.event.client.ClientBotTick;
import com.zenith.feature.pathfinder.goals.GoalNear;
import com.zenith.feature.player.Input;
import com.zenith.feature.player.InputRequest;
import com.zenith.feature.player.RotationHelper;
import com.zenith.module.api.Module;
import com.zenith.module.impl.AutoOmen;
import ltd.ws01.zenithproxy.raid.RaidSupportConfig;
import ltd.ws01.zenithproxy.raid.RaidSupportPlugin;
import ltd.ws01.zenithproxy.suite.task.TaskCoordinator;

import java.util.List;

import static com.github.rfresh2.EventConsumer.of;
import static com.zenith.Globals.BARITONE;
import static com.zenith.Globals.CACHE;
import static com.zenith.Globals.INPUTS;
import static com.zenith.Globals.MODULE;

/**
 * 击杀点回位。
 *
 * <p>问题背景：bot 在袭击农场被怪击退或实体挤压后只移动 1–2 格，就可能超出 KillAura
 * 的攻击距离。此时 raid bossbar 还在，但 bot 站着不动，袭击永远打不完。
 *
 * <p>本模块在「不在击杀点」时做两件事：
 * <ol>
 *   <li>临时禁用原生 {@code AutoOmen}，防止它还没回到击杀点就先喝药开下一轮；</li>
 *   <li>用最低优先级的 {@code PATHING} 租约走回配置的击杀点。</li>
 * </ol>
 * 到达击杀点后恢复 AutoOmen，它才会继续喝药/开 raid。
 *
 * <p>寻路优先级低于药水/食物补给和死亡回位：如果它们正在使用 Baritone，
 * 本模块拿不到租约就等，不会打断它们。
 */
public class RaidSpotModule extends Module implements TaskCoordinator.Task {

    public enum State {
        IDLE,
        PATHING,
        WALKING,
        COOLDOWN
    }

    private static final String TASK_ID = "raid-support/raid-spot";
    private static final int PRIORITY = 5_000;
    /** 2.5 格内直接朝目标按前进，绕过活板门等 Baritone 认为不可通行的窄口。 */
    private static final double DIRECT_WALK_RANGE = 2.5;
    private static final int DIRECT_WALK_TIMEOUT_TICKS = 40;

    private volatile State state = State.IDLE;
    private int ticks;
    private int directWalkTicks;
    private volatile long cooldownUntil;
    private volatile TaskCoordinator.Lease pathLease;
    private volatile boolean autoOmenSuspended;
    private volatile String lastMessage = "idle";

    @Override
    public String id() {
        return TASK_ID;
    }

    @Override
    public boolean enabledSetting() {
        final RaidSupportConfig config = RaidSupportPlugin.CONFIG;
        return config != null && config.enabled && config.raidSpot.enabled;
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
        state = State.IDLE;
        ticks = 0;
        cooldownUntil = 0;
        lastMessage = "idle";
        // 启动/热重载时先按住 AutoOmen，等第一个 tick 判断是否已经在击杀点。
        suspendAutoOmen();
    }

    @Override
    public void onDisable() {
        if (pathLease != null && BARITONE.isActive()) BARITONE.stop();
        releasePathing();
        restoreAutoOmen();
        state = State.IDLE;
        ticks = 0;
        lastMessage = "disabled";
    }

    private void onBotStopped() {
        if (pathLease != null && BARITONE.isActive()) BARITONE.stop();
        releasePathing();
        restoreAutoOmen();
        state = State.IDLE;
        ticks = 0;
    }

    private void handleTick(final ClientBotTick event) {
        final RaidSupportConfig config = RaidSupportPlugin.CONFIG;
        if (config == null || !config.raidSpot.enabled) return;

        if (!CACHE.getPlayerCache().isAlive()) {
            // 死亡期间不寻路；AutoOmen 保持暂停，复活后由下面的逻辑判断是否回到击杀点。
            return;
        }

        final double distSq = distanceSqToSpot(config.raidSpot);
        final double toleranceSq = config.raidSpot.tolerance * config.raidSpot.tolerance;

        if (distSq <= toleranceSq) {
            if (state == State.PATHING || state == State.WALKING) {
                stopPath();
            }
            state = State.IDLE;
            ticks = 0;
            directWalkTicks = 0;
            cooldownUntil = 0;
            restoreAutoOmen();
            lastMessage = "at raid spot";
            return;
        }

        // 不在击杀点：先按住 AutoOmen，再尝试回去。
        suspendAutoOmen();

        if (pathLease != null && pathLease.isInterrupted()) {
            stopPath();
            enterCooldown(config, "movement preempted by higher priority task");
            return;
        }

        if (canDirectWalk(config)) {
            directWalk(config);
            return;
        }

        if (state == State.WALKING) {
            // 已经离开直走范围（例如被击退），重新交给 Baritone。
            stopPath();
            state = State.IDLE;
        }

        if (state == State.PATHING) {
            ticks++;
            if (ticks > Math.max(1, config.raidSpot.pathTimeoutSeconds) * 20) {
                stopPath();
                enterCooldown(config, "path to raid spot timed out");
                return;
            }
            if (!BARITONE.isActive()) {
                // 路径结束但还没进入容差：说明没有真正到达击杀点，稍后重试。
                stopPath();
                enterCooldown(config, "path ended outside raid spot");
            }
            return;
        }

        if (state == State.COOLDOWN) {
            if (System.currentTimeMillis() < cooldownUntil) return;
            state = State.IDLE;
        }

        if (openContainerId() != 0) return;
        if (!acquirePathing()) return;

        startPath(config);
    }

    private boolean canDirectWalk(final RaidSupportConfig config) {
        final RaidSupportConfig.RaidSpot spot = config.raidSpot;
        final double dx = spot.x + 0.5 - CACHE.getPlayerCache().getX();
        final double dz = spot.z + 0.5 - CACHE.getPlayerCache().getZ();
        final double dy = spot.y - CACHE.getPlayerCache().getY();
        return Math.abs(dy) <= 0.75 && dx * dx + dz * dz <= DIRECT_WALK_RANGE * DIRECT_WALK_RANGE;
    }

    /**
     * Baritone 会把“活板门/半砖/箱子旁边的窄口”判成不可达；但实际只要按住前进一格。
     * 这里用原生 Input 让 bot 朝击杀点直走，不挖方块、不放方块。
     */
    private void directWalk(final RaidSupportConfig config) {
        if (!acquirePathing()) return;
        if (state != State.WALKING) {
            if (BARITONE.isActive()) BARITONE.stop();
            state = State.WALKING;
            directWalkTicks = 0;
            lastMessage = "walking forward into raid spot";
            info("walking forward to raid spot [{}, {}, {}]", config.raidSpot.x, config.raidSpot.y, config.raidSpot.z);
        }
        directWalkTicks++;
        if (directWalkTicks > DIRECT_WALK_TIMEOUT_TICKS) {
            stopPath();
            enterCooldown(config, "direct walk to raid spot timed out");
            return;
        }
        final float yaw = RotationHelper.yawToXZ(config.raidSpot.x + 0.5, config.raidSpot.z + 0.5);
        INPUTS.submit(InputRequest.builder()
            .owner(this)
            .input(Input.builder().pressingForward(true).build())
            .yaw(yaw)
            .priority(PRIORITY)
            .build());
    }

    private boolean acquirePathing() {
        if (pathLease != null) return true;
        pathLease = TaskCoordinator.instance().tryAcquire(TaskCoordinator.Resource.PATHING, this, PRIORITY);
        return pathLease != null;
    }

    private void startPath(final RaidSupportConfig config) {
        final RaidSupportConfig.RaidSpot spot = config.raidSpot;
        try {
            // 目标方块可能被箱子/墙占用，精确坐标走不到；允许停在相邻方块，
            // 是否算“到达”由 raidSpot.tolerance（默认 2 格）决定。
            final var future = BARITONE.pathTo(new GoalNear(spot.x, spot.y, spot.z, 1));
            if (future.isDone() && !future.isAccepted()) {
                stopPath();
                enterCooldown(config, "path request rejected");
                return;
            }
            state = State.PATHING;
            ticks = 0;
            lastMessage = "returning to [" + spot.x + ", " + spot.y + ", " + spot.z + "]";
            info("returning to raid spot [{}, {}, {}] before AutoOmen", spot.x, spot.y, spot.z);
        } catch (final Exception e) {
            stopPath();
            enterCooldown(config, "path failed: " + e.getMessage());
        }
    }

    private void enterCooldown(final RaidSupportConfig config, final String reason) {
        state = State.COOLDOWN;
        cooldownUntil = System.currentTimeMillis() + Math.max(0, config.raidSpot.retryCooldownSeconds) * 1000L;
        lastMessage = reason;
        warn("raid spot: {}", reason);
    }

    private void stopPath() {
        if (pathLease != null && BARITONE.isActive()) BARITONE.stop();
        releasePathing();
        ticks = 0;
        directWalkTicks = 0;
    }

    private void releasePathing() {
        if (pathLease == null) return;
        TaskCoordinator.instance().release(TaskCoordinator.Resource.PATHING, TASK_ID);
        pathLease = null;
    }

    /**
     * 暂停 AutoOmen，直到 bot 回到击杀点。
     *
     * <p>只有「原本正在启用」的 AutoOmen 才会被标记；如果它已经被用户关掉，
     * 或者被补给模块临时暂停，这里不会强行打开。
     */
    private void suspendAutoOmen() {
        if (autoOmenSuspended) return;
        if (!com.zenith.Globals.CONFIG.client.extra.autoOmen.enabled) return;
        final AutoOmen omen = MODULE.get(AutoOmen.class);
        if (omen == null || !omen.isEnabled()) return;
        omen.disable();
        autoOmenSuspended = true;
        info("AutoOmen paused until the bot returns to the raid spot");
    }

    private void restoreAutoOmen() {
        if (!autoOmenSuspended) return;
        autoOmenSuspended = false;
        if (!com.zenith.Globals.CONFIG.client.extra.autoOmen.enabled) return;
        final AutoOmen omen = MODULE.get(AutoOmen.class);
        if (omen != null && !omen.isEnabled()) {
            omen.enable();
            info("AutoOmen resumed at the raid spot");
        }
    }

    private double distanceSqToSpot(final RaidSupportConfig.RaidSpot spot) {
        final double dx = CACHE.getPlayerCache().getX() - spot.x;
        final double dy = CACHE.getPlayerCache().getY() - spot.y;
        final double dz = CACHE.getPlayerCache().getZ() - spot.z;
        return dx * dx + dy * dy + dz * dz;
    }

    private int openContainerId() {
        return CACHE.getPlayerCache().getInventoryCache().getOpenContainerId();
    }

    public Status status() {
        final RaidSupportConfig config = RaidSupportPlugin.CONFIG;
        final double distance = config == null ? -1 : Math.sqrt(distanceSqToSpot(config.raidSpot));
        return new Status(state, autoOmenSuspended, distance, lastMessage);
    }

    public record Status(State state, boolean autoOmenSuspended, double distance, String message) {}
}
