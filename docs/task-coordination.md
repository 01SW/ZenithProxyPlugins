# 跨插件任务协调

ZenithProxy 有两个**全局单例资源**，多个插件同时使用就会互相破坏：

| 资源 | 为什么会冲突 |
|---|---|
| `BARITONE` | 全局寻路器；后一个 `pathTo` 会把前一个的路径停掉 |
| `INVENTORY` | `InventoryManager` 只允许一个库存请求；`InventoryActionMacros` 依赖当前打开的容器 |
| 打开的容器 | 任何 `AbstractInventoryModule.switchToItem()` 换物品前都会发 `CloseContainer` |

本仓库用 `shared/.../suite/task/TaskCoordinator` 给这些资源发**租约**，用
`suite/inventory/NativeInventoryModules` 临时暂停原生背包模块。

---

## 1. 资源与优先级

```java
enum Resource { CONTAINER, PATHING }

PRIORITY_DEATH_RECOVERY  = 100_000
PRIORITY_POTION_RESTOCK  =  30_000
PRIORITY_FOOD_RESTOCK    =  20_000
```

| 任务 | 资源 | 优先级 | 说明 |
|---|---|---|---|
| 死亡回位 | `PATHING` | 100k | 从死亡事件开始持有到 `DONE`/失败，期间补给不能启动 |
| 不祥之瓶补给 | `CONTAINER` + `PATHING` | 30k | 开箱、取货、关箱 |
| 食物补给 | `CONTAINER` + `PATHING` | 20k | 同上，优先级低于药水 |

补给插件除了租约，还使用 `InventoryManager` 的优先级
（药水 13000 / 食物 12500 / AutoArmor 12000 / AutoEat 11000 / AutoOmen 10000），
两层共同保证库存请求顺序。

---

## 2. 抢占协议

```text
任务 A 持有 CONTAINER
任务 B（更高优先级）每个 tick 调用 tryAcquire(CONTAINER)
  ├─ 资源空闲 → B 拿到租约
  └─ A 持有且 A.priority < B.priority
       ├─ 标记 A 的 Lease.interrupted = true
       ├─ 调用 A.onPreempted(B.id)   // 只设标志，不做阻塞清理
       └─ B 本次返回 null，下个 tick 重试

任务 A 每个 tick 检查 lease.isInterrupted()
  ├─ 停止自己的 Baritone
  ├─ 关箱（如果需要）
  ├─ 恢复 NativeInventoryModules
  ├─ release 租约
  └─ 设置短失败冷却，之后重新排队

B 下个 tick tryAcquire 成功 → 开始
```

**不会立刻把租约转给 B**，而是等 A 完成清理并 `release`。这样避免
“B 已经开箱，A 还在关箱”的竞态。

### 为什么不暂停/恢复，而是中止后重试

容器状态机跨多个 tick，涉及：

- 服务端容器 id / 内容同步；
- `InventoryManager` 的 `RequestFuture`；
- AutoOmen/AutoEat 等被暂停模块的恢复。

在中途暂停并恢复需要保存大量上下文，且容易在“半开箱”状态出错。
当前策略是**安全中止**：关箱、恢复原生模块、短冷却，再从头开始。
对 1–2 秒的补给任务，代价可以接受。

---

## 3. 中断后的恢复

| 场景 | 行为 |
|---|---|
| 药水补给被死亡回位抢占 | 关箱、停寻路、恢复原生模块、5 秒冷却；死亡回位拿到 `PATHING` 后走回死亡点 |
| 食物补给被药水补给抢占 | 同上；药水补给随后开箱 |
| 补给被 raid / 死亡中止 | 关箱、恢复原生模块、失败冷却；等条件满足后重试 |
| 死亡回位被新死亡事件打断 | 停旧路径、释放租约、按新死亡点重新开始 |
| Bot 断开 (`ClientBotTick.Stopped`) | 停路径、关箱（尽力）、恢复原生模块、释放租约 |

所有 `finish` / `reset` / `onDisable` 都会：

1. `NativeInventoryModules.Handle.restore()`；
2. `TaskCoordinator.releaseAll(taskId)`；
3. 清空状态机字段。

---

## 4. 原生模块暂停

`NativeInventoryModules.suspendAll()` 会暂停当前处于启用状态的：

- `AutoOmen`
- `AutoEat`
- `AutoTotem`
- `AutoArmor`

原因：

- `AutoOmen` / `AutoEat` / `AutoTotem` 继承 `AbstractInventoryModule`，换物品前会
  `CloseContainer`，会把补给打开的箱子关掉；
- `AutoArmor` 不关箱，但会抢占 `InventoryManager`，让补给更容易超时。

恢复时会检查 `module.enabledSetting()`：如果用户在这期间把某个模块从配置里关掉，
不会被重新打开。

---

## 5. 适用范围与限制

- 协调器是 `shared/` 里的**静态租约单例**。所有插件 jar 进入同一个
  `SharedApplicationClassLoader` 时，它只加载一份，跨插件共享；
- 从 legacy 入口（每个插件独立 `URLClassLoader`）启动时，插件之间不共享协调器，
  只能退化为 `InventoryManager` 自身的串行化；`java` 通道不受影响；
- 只协调**本仓库的插件**。ZenithProxy 原生模块不会来申请租约，所以补给期间要
  主动暂停它们（见第 4 节）；
- `external-auth` 不操作容器/寻路，不参与协调；
- 新增插件时，任何会开箱或调用 `BARITONE` 的模块都应实现
  `TaskCoordinator.Task`，在 `start` 时申请对应资源，在 `finish/reset/onDisable`
  释放，并在每个 tick 检查 `lease.isInterrupted()`。
