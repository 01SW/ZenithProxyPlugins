package ltd.ws01.zenithproxy.raid.module;

import com.github.rfresh2.EventConsumer;
import com.zenith.event.client.ClientBotTick;
import com.zenith.event.client.ClientDeathEvent;
import com.zenith.feature.pathfinder.goals.GoalNear;
import com.zenith.module.api.Module;
import ltd.ws01.zenithproxy.raid.RaidSupportConfig;
import ltd.ws01.zenithproxy.raid.RaidSupportPlugin;
import ltd.ws01.zenithproxy.raid.RaidUtil;
import ltd.ws01.zenithproxy.suite.task.TaskCoordinator;

import java.util.List;

import static com.github.rfresh2.EventConsumer.of;
import static com.zenith.Globals.BARITONE;
import static com.zenith.Globals.CACHE;

/**
 * 死亡后走回死亡点、等待拾取、校验装备。
 *
 * <p>为什么不用 {@code BARITONE.pickup()}：{@code FollowProcess.ItemFollowTarget}
 * 对掉落物没有半径过滤，会把已加载区块里所有掉落物都当成目标，容易把 bot 带出农场。
 * 这里只用 {@link GoalNear} 走到死亡点，然后原地等待拾取。
 *
 * <p>状态机：
 * <pre>
 * IDLE →（死亡事件）WAIT_RESPAWN →（复活）WAIT_CHUNK（30 tick）
 *      → WAIT_RESOURCE（等补给任务释放 Baritone）
 *      → PATHING（GoalNear 死亡点）→ COLLECT（40 tick）
 *      → 有装备：DONE；没有：换相邻点重试，最多 retries 次
 * </pre>
 *
 * <p>与补给插件的协调：死亡回收优先级最高。它会 {@code tryAcquire(PATHING)}，
 * 从而把正在补给的插件标记为 interrupted；补给任务会在下一个 tick 关箱/停寻路并释放，
 * 死亡回收再拿到租约才开始寻路，避免两个模块同时操作 Baritone。
 */
public class DeathRecoveryModule extends Module implements TaskCoordinator.Task {

    public enum State { IDLE, WAIT_RESPAWN, WAIT_CHUNK, WAIT_RESOURCE, PATHING, COLLECT, DONE }

    private static final String TASK_ID = "raid-support/death-recovery";

    /** 重试时依次尝试死亡点、东、西、南、北。 */
    private static final int[][] RETRY_OFFSETS = {
        {0, 0, 0},
        {1, 0, 0},
        {-1, 0, 0},
        {0, 0, 1},
        {0, 0, -1},
    };

    private volatile State state = State.IDLE;
    private int ticks;
    private int retries;
    private int pendingRetry;
    private int deathX;
    private int deathY;
    private int deathZ;
    private volatile String lastMessage = "idle";
    private volatile TaskCoordinator.Lease pathLease;

    @Override
    public String id() {
        return TASK_ID;
    }

    @Override
    public boolean enabledSetting() {
        final RaidSupportConfig config = RaidSupportPlugin.CONFIG;
        return config != null && config.enabled && config.deathRecovery.enabled;
    }

    @Override
    public List<EventConsumer<?>> registerEvents() {
        return List.of(
            of(ClientDeathEvent.class, this::handleDeath),
            of(ClientBotTick.class, this::handleTick),
            of(ClientBotTick.Starting.class, event -> reset("bot starting")),
            of(ClientBotTick.Stopped.class, event -> reset("bot stopped"))
        );
    }

    @Override
    public void onEnable() {
        reset("module enabled");
    }

    @Override
    public void onDisable() {
        if (state == State.PATHING) BARITONE.stop();
        releasePathing();
        state = State.IDLE;
        ticks = 0;
    }

    private void handleDeath(final ClientDeathEvent event) {
        // 连续死亡：先停掉上一次的寻路并释放租约，避免旧任务占着 Baritone
        if (state == State.PATHING) BARITONE.stop();
        releasePathing();
        final var playerCache = CACHE.getPlayerCache();
        deathX = floor(playerCache.getX());
        deathY = floor(playerCache.getY());
        deathZ = floor(playerCache.getZ());
        retries = 0;
        pendingRetry = 0;
        ticks = 0;
        state = State.WAIT_RESPAWN;
        lastMessage = "died at [" + deathX + ", " + deathY + ", " + deathZ + "]";
        info("{}", lastMessage);
    }

    private void handleTick(final ClientBotTick event) {
        final RaidSupportConfig config = RaidSupportPlugin.CONFIG;
        if (config == null || state == State.IDLE || state == State.DONE) return;
        final RaidSupportConfig.DeathRecovery cfg = config.deathRecovery;
        ticks++;

        switch (state) {
            case WAIT_RESPAWN -> {
                if (CACHE.getPlayerCache().isAlive()) {
                    state = State.WAIT_CHUNK;
                    ticks = 0;
                    debug("respawned, waiting for chunks");
                } else if (ticks > Math.max(1, cfg.respawnTimeoutTicks)) {
                    fail("respawn timeout after " + ticks + " ticks");
                }
            }
            case WAIT_CHUNK -> {
                if (ticks >= cfg.postRespawnDelayTicks) startPath(0);
            }
            case WAIT_RESOURCE -> {
                if (acquirePathing()) {
                    beginPath(pendingRetry);
                } else if (ticks > Math.max(1, cfg.pathTimeoutSeconds) * 20) {
                    fail("timed out waiting for pathing resource");
                }
            }
            case PATHING -> {
                if (!BARITONE.isActive()) {
                    state = State.COLLECT;
                    ticks = 0;
                    debug("arrived at death point, collecting");
                } else if (ticks > Math.max(1, cfg.pathTimeoutSeconds) * 20) {
                    BARITONE.stop();
                    state = State.COLLECT;
                    ticks = 0;
                    warn("path to death point timed out");
                }
            }
            case COLLECT -> {
                if (ticks >= cfg.collectTicks) {
                    if (RaidUtil.hasGear()) {
                        done("recovered gear at [" + deathX + ", " + deathY + ", " + deathZ + "]");
                    } else if (retries < cfg.retries) {
                        retries++;
                        warn("no gear yet, retry {}/{}", retries, cfg.retries);
                        startPath(retries);
                    } else {
                        done("no gear after " + retries + " retr" + (retries == 1 ? "y" : "ies"));
                    }
                }
            }
            case IDLE, DONE -> { }
        }
    }

    /** 先拿 Baritone 租约，拿不到就进入 WAIT_RESOURCE，等下个 tick 再试。 */
    private void startPath(final int retry) {
        pendingRetry = retry;
        if (!acquirePathing()) {
            state = State.WAIT_RESOURCE;
            ticks = 0;
            lastMessage = "waiting for pathing resource";
            debug("{}", lastMessage);
            return;
        }
        beginPath(retry);
    }

    private boolean acquirePathing() {
        if (pathLease != null) return true;
        pathLease = TaskCoordinator.instance()
            .tryAcquire(TaskCoordinator.Resource.PATHING, this, TaskCoordinator.PRIORITY_DEATH_RECOVERY);
        return pathLease != null;
    }

    private void beginPath(final int retry) {
        final int[] offset = RETRY_OFFSETS[retry % RETRY_OFFSETS.length];
        final int x = deathX + offset[0];
        final int y = deathY + offset[1];
        final int z = deathZ + offset[2];
        if (BARITONE.isActive()) BARITONE.stop();
        final var future = BARITONE.pathTo(new GoalNear(x, y, z, 1));
        state = State.PATHING;
        ticks = 0;
        lastMessage = "pathing to [" + x + ", " + y + ", " + z + "]";
        debug("{}", lastMessage);
        if (future.isDone() && !future.isAccepted()) {
            warn("path request rejected for [" + x + ", " + y + ", " + z + "]");
            state = State.COLLECT;
            ticks = 0;
        }
    }

    private void releasePathing() {
        if (pathLease == null) return;
        TaskCoordinator.instance().release(TaskCoordinator.Resource.PATHING, TASK_ID);
        pathLease = null;
    }

    private void fail(final String message) {
        releasePathing();
        state = State.IDLE;
        ticks = 0;
        lastMessage = message;
        warn("{}", message);
    }

    private void done(final String message) {
        releasePathing();
        state = State.DONE;
        ticks = 0;
        lastMessage = message;
        info("{}", message);
    }

    private void reset(final String reason) {
        if (state == State.PATHING) BARITONE.stop();
        releasePathing();
        state = State.IDLE;
        ticks = 0;
        retries = 0;
        pendingRetry = 0;
        lastMessage = reason;
        debug("reset: {}", reason);
    }

    /** 是否正在恢复流程中（等待复活 / 等资源 / 寻路 / 拾取）。 */
    public boolean isRecovering() {
        return state != State.IDLE && state != State.DONE;
    }

    public Status status() {
        return new Status(state, deathX, deathY, deathZ, retries, lastMessage);
    }

    public record Status(State state, int x, int y, int z, int retries, String message) {}

    private static int floor(final double value) {
        return (int) Math.floor(value);
    }
}
