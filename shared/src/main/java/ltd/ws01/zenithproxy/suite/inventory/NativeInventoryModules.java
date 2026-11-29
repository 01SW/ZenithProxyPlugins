package ltd.ws01.zenithproxy.suite.inventory;

import com.zenith.module.api.Module;
import com.zenith.module.impl.AutoArmor;
import com.zenith.module.impl.AutoEat;
import com.zenith.module.impl.AutoOmen;
import com.zenith.module.impl.AutoTotem;

import java.util.ArrayList;
import java.util.List;

import static com.zenith.Globals.MODULE;

/**
 * 临时暂停原生「会操作背包」的模块，避免它们在补给期间换手/关箱。
 *
 * <p>重点不是性能，而是正确性：
 * {@code AbstractInventoryModule.switchToItem()} 在换物品前会发 {@code CloseContainer}
 * （见 ZenithProxy {@code AbstractInventoryModule}），因此 AutoEat / AutoOmen / AutoTotem
 * 都可能在补给中途把我们刚打开的箱子关掉。AutoArmor 虽然不关箱，但会抢占
 * {@code InventoryManager}，也让补给更容易超时。
 *
 * <p>暂停只改运行状态，不改配置；恢复时再次检查 {@code enabledSetting()}，
 * 避免把用户在这期间手动关掉的模块又打开。
 */
public final class NativeInventoryModules {

    private NativeInventoryModules() {}

    /** 暂停当前处于启用状态的原生背包模块。 */
    public static Handle suspendAll() {
        final List<Module> suspended = new ArrayList<>(4);
        suspendIfEnabled(MODULE.get(AutoOmen.class), suspended);
        suspendIfEnabled(MODULE.get(AutoEat.class), suspended);
        suspendIfEnabled(MODULE.get(AutoTotem.class), suspended);
        suspendIfEnabled(MODULE.get(AutoArmor.class), suspended);
        return new Handle(suspended);
    }

    private static void suspendIfEnabled(final Module module, final List<Module> suspended) {
        if (module == null || !module.isEnabled()) return;
        module.disable();
        suspended.add(module);
    }

    public static final class Handle implements AutoCloseable {
        private final List<Module> modules;
        private boolean restored;

        private Handle(final List<Module> modules) {
            this.modules = List.copyOf(modules);
        }

        public int suspendedCount() {
            return modules.size();
        }

        /** 恢复暂停前处于启用状态的模块；配置在这期间被关掉的不会恢复。 */
        public synchronized void restore() {
            if (restored) return;
            restored = true;
            for (final Module module : modules) {
                try {
                    if (module.enabledSetting() && !module.isEnabled()) {
                        module.setEnabled(true);
                    }
                } catch (final Exception ignored) {
                    // 单个模块恢复失败不应影响另一个模块
                }
            }
        }

        @Override
        public void close() {
            restore();
        }
    }
}
