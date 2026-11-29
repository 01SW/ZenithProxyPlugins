package ltd.ws01.zenithproxy.suite.task;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 跨插件租约：自由获取、同 owner 复用、低优先级让位、抢占后重新获取、释放。
 */
class TaskCoordinatorTest {

    private final TaskCoordinator coordinator = TaskCoordinator.instance();

    @AfterEach
    void cleanup() {
        coordinator.releaseAll("test-low");
        coordinator.releaseAll("test-high");
        coordinator.releaseAll("test-other");
    }

    @Test
    void acquiresAndReleases() {
        final TestTask task = new TestTask("test-low");
        final TaskCoordinator.Lease lease = coordinator.tryAcquire(
            TaskCoordinator.Resource.CONTAINER, task, 10);

        assertNotNull(lease);
        assertTrue(coordinator.isHeld(TaskCoordinator.Resource.CONTAINER));
        assertTrue(coordinator.release(TaskCoordinator.Resource.CONTAINER, task.id()));
        assertFalse(coordinator.isHeld(TaskCoordinator.Resource.CONTAINER));
    }

    @Test
    void sameOwnerReusesLease() {
        final TestTask task = new TestTask("test-low");
        final TaskCoordinator.Lease first = coordinator.tryAcquire(
            TaskCoordinator.Resource.PATHING, task, 10);
        final TaskCoordinator.Lease second = coordinator.tryAcquire(
            TaskCoordinator.Resource.PATHING, task, 10);

        assertSame(first, second);
    }

    @Test
    void lowerPriorityCannotAcquire() {
        final TestTask holder = new TestTask("test-high");
        final TestTask requester = new TestTask("test-low");
        coordinator.tryAcquire(TaskCoordinator.Resource.PATHING, holder, 100);

        final TaskCoordinator.Lease lease = coordinator.tryAcquire(
            TaskCoordinator.Resource.PATHING, requester, 10);

        assertNull(lease);
        assertEquals(0, holder.preempted.get());
    }

    @Test
    void higherPriorityMarksCurrentInterruptedAndWaitsForRelease() {
        final TestTask low = new TestTask("test-low");
        final TestTask high = new TestTask("test-high");
        final TaskCoordinator.Lease lowLease = coordinator.tryAcquire(
            TaskCoordinator.Resource.PATHING, low, 10);

        final TaskCoordinator.Lease highLease = coordinator.tryAcquire(
            TaskCoordinator.Resource.PATHING, high, 100);

        assertNull(highLease, "higher priority must wait for the current owner to release");
        assertTrue(lowLease.isInterrupted());
        assertEquals("test-high", lowLease.preemptedBy());
        assertEquals(1, low.preempted.get());

        coordinator.release(TaskCoordinator.Resource.PATHING, low.id());
        final TaskCoordinator.Lease retry = coordinator.tryAcquire(
            TaskCoordinator.Resource.PATHING, high, 100);
        assertNotNull(retry);
    }

    @Test
    void releaseAllFreesEveryResource() {
        final TestTask task = new TestTask("test-other");
        coordinator.tryAcquire(TaskCoordinator.Resource.CONTAINER, task, 10);
        coordinator.tryAcquire(TaskCoordinator.Resource.PATHING, task, 10);

        coordinator.releaseAll(task.id());

        assertFalse(coordinator.isHeld(TaskCoordinator.Resource.CONTAINER));
        assertFalse(coordinator.isHeld(TaskCoordinator.Resource.PATHING));
        assertTrue("idle".equals(coordinator.describe()));
    }

    private static final class TestTask implements TaskCoordinator.Task {
        private final String id;
        private final AtomicInteger preempted = new AtomicInteger();

        private TestTask(final String id) {
            this.id = id;
        }

        @Override
        public String id() {
            return id;
        }

        @Override
        public void onPreempted(final String requesterId) {
            preempted.incrementAndGet();
        }
    }
}
