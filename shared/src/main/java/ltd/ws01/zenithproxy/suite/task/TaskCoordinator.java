package ltd.ws01.zenithproxy.suite.task;

import java.util.EnumMap;
import java.util.Map;

/**
 * 跨插件任务协调器：给「会占用容器 / Baritone」的任务发租约，避免多个插件同时开箱或抢路。
 *
 * <p>为什么需要它：ZenithProxy 的 {@code InventoryManager} 只保证「同一时刻一个库存请求」，
 * 但它不知道哪个插件 owning；两个插件各自开箱时，后一个会把前一个的箱子关掉。
 * 同样，{@code BARITONE} 是全局单例，死亡回位和补给同时寻路会互相 stop。
 *
 * <p><b>为什么可以用静态单例</b>：所有插件 jar 进入同一个
 * {@code SharedApplicationClassLoader}，本类只会加载一份，所以跨插件看到的是同一个实例。
 * 这是 shared/ 中唯一允许的可变静态状态；不要在这里再加缓存、计数器。
 * 如果从 legacy 入口启动（每个插件独立 URLClassLoader），插件之间不会共享协调器，
 * 此时只能靠 {@code InventoryManager} 自带的串行化，行为会退化。
 *
 * <p>使用约定：
 * <ol>
 *   <li>任务开始时 {@link #tryAcquire} 拿租约；拿不到就下个 tick 重试，不要阻塞。</li>
 *   <li>每个 tick 检查 {@link Lease#isInterrupted()}；被更高优先级任务抢占时，
 *       尽快做安全清理（关箱、停寻路、恢复原生模块）并 {@link #release}。</li>
 *   <li>高优先级任务不会立刻拿到租约，而是等低优先级任务清理完再重试；
 *       这样不会出现「高优先级已经开箱，低优先级还在关箱」的竞态。</li>
 * </ol>
 */
public final class TaskCoordinator {

    public enum Resource {
        /** 打开容器 / 提交库存操作。 */
        CONTAINER,
        /** 使用 Baritone 寻路。 */
        PATHING
    }

    /** 死亡回收最高：必须先停掉补给，走回死亡点。 */
    public static final int PRIORITY_DEATH_RECOVERY = 100_000;
    /** 不祥之瓶补给：raid 前/中更关键。 */
    public static final int PRIORITY_POTION_RESTOCK = 30_000;
    /** 食物补给：日常维护，低于药水。 */
    public static final int PRIORITY_FOOD_RESTOCK = 20_000;

    public interface Task {
        String id();

        /** 被更高优先级任务抢占；只应设置标志，不要在这里做阻塞清理。 */
        default void onPreempted(final String requesterId) {}
    }

    public static final class Lease {
        private final Resource resource;
        private final String owner;
        private final int priority;
        private volatile boolean interrupted;
        private volatile String preemptedBy;

        private Lease(final Resource resource, final String owner, final int priority) {
            this.resource = resource;
            this.owner = owner;
            this.priority = priority;
        }

        public Resource resource() {
            return resource;
        }

        public String owner() {
            return owner;
        }

        public int priority() {
            return priority;
        }

        public boolean isInterrupted() {
            return interrupted;
        }

        public String preemptedBy() {
            return preemptedBy;
        }

        @Override
        public String toString() {
            return resource + "{" + owner + ":" + priority + (interrupted ? ", interrupted by " + preemptedBy : "") + "}";
        }
    }

    private static final TaskCoordinator INSTANCE = new TaskCoordinator();

    public static TaskCoordinator instance() {
        return INSTANCE;
    }

    private final Map<Resource, Lease> leases = new EnumMap<>(Resource.class);
    private final Map<Resource, Task> owners = new EnumMap<>(Resource.class);

    private TaskCoordinator() {}

    /**
     * 尝试获取资源租约。
     *
     * @return 成功返回租约；失败返回 null（资源被同/更高优先级占用，或已请求抢占）
     */
    public synchronized Lease tryAcquire(final Resource resource, final Task task, final int priority) {
        final Lease current = leases.get(resource);
        if (current == null) {
            final Lease lease = new Lease(resource, task.id(), priority);
            leases.put(resource, lease);
            owners.put(resource, task);
            return lease;
        }
        if (current.owner().equals(task.id())) return current;
        if (current.priority() < priority) {
            current.interrupted = true;
            current.preemptedBy = task.id();
            final Task currentTask = owners.get(resource);
            if (currentTask != null) {
                try {
                    currentTask.onPreempted(task.id());
                } catch (final Exception ignored) {
                    // 协调器不能因为某个插件的回调异常而瘫痪
                }
            }
        }
        return null;
    }

    public synchronized boolean release(final Resource resource, final String owner) {
        final Lease current = leases.get(resource);
        if (current == null || !current.owner().equals(owner)) return false;
        leases.remove(resource);
        owners.remove(resource);
        return true;
    }

    public synchronized void releaseAll(final String owner) {
        for (final Resource resource : Resource.values()) {
            release(resource, owner);
        }
    }

    public synchronized boolean isHeld(final Resource resource) {
        return leases.containsKey(resource);
    }

    public synchronized String describe() {
        if (leases.isEmpty()) return "idle";
        final StringBuilder sb = new StringBuilder();
        for (final Resource resource : Resource.values()) {
            final Lease lease = leases.get(resource);
            if (lease == null) continue;
            if (!sb.isEmpty()) sb.append(", ");
            sb.append(resource).append("=").append(lease.owner()).append(':').append(lease.priority());
            if (lease.isInterrupted()) sb.append("(preempting)");
        }
        return sb.toString();
    }
}
