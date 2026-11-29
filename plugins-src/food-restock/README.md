# FoodRestock

`food-restock` 补上 ZenithProxy **原生 AutoEat 没有**的能力：从指定箱子取食物。

> 原生 `AutoEat` 只在背包里找食物；`doInventoryActionsV2()` 返回 `NO_ITEM` 时只发
> `AutoEatOutOfFoodEvent` 警告，**不会去箱子补货**。本插件监听这个事件，并按
> `minFoodItems` 周期检查，自动开箱取一组食物。

当前版本：**0.1.0**，适配 **ZenithProxy 3.8.2 + MC 26.3.0（java 通道）**。

---

## 配置

首次启动生成 `config/food-restock/config.json`：

```json
{
  "enabled": true,
  "onlyWhenNoRaid": true,
  "minFoodItems": 16,
  "withdrawSlots": 1,
  "cooldownSeconds": 30,
  "failureCooldownSeconds": 5,
  "emptyStashCooldownSeconds": 300,
  "nativeSettleTicks": 5,
  "startupGraceTicks": 60,
  "openTimeoutTicks": 100,
  "contentSettleTicks": 10,
  "withdrawTimeoutTicks": 100,
  "closeTimeoutTicks": 60,
  "foods": [],
  "excludeFoods": ["golden_apple", "enchanted_golden_apple"],
  "stash": {
    "enabled": false,
    "x": 0,
    "y": 64,
    "z": 0
  }
}
```

| 字段 | 说明 |
|---|---|
| `minFoodItems` | 背包食物总数低于此值才补货（按 stack amount 累加） |
| `withdrawSlots` | 单次最多取多少个槽位；`1` 即一组 |
| `foods` | 允许取的食物名（`FoodData.name()`，如 `cooked_beef`）；空 = 任何安全食物 |
| `excludeFoods` | 永不取的食物；默认排除金苹果 |
| `onlyWhenNoRaid` | 袭击中不离开攻击点；默认 `true` |
| `startupGraceTicks` | 刚上线/复活后的库存同步等待；默认 60 tick（3 秒） |
| `emptyStashCooldownSeconds` | 箱子没有食物时的冷却；默认 300 秒，避免空箱刷屏 |
| `stash.*` | 食物箱坐标；必须能被右键到（建议与药水箱同一位置或相邻） |

完整模板见 [`config/food-restock/config.example.json`](../../config/food-restock/config.example.json)。

保存即热重载（0.2–0.5 秒）；非法 JSON 会保留上一份可用配置。

---

## 命令

| 命令 | 说明 |
|---|---|
| `foodRestock` / `foodRestock status` | 食物数量、饥饿值、状态、冷却、任务锁 |
| `foodRestock now` | 强制下一次 tick 尝试补货 |
| `foodRestock on` / `off` | 总开关，立即写配置并同步模块 |
| `foodRestock reload` | 手动重读配置 |

别名：`foodrestock`。

---

## 行为

```text
IDLE
  ── 食物 < minFoodItems && 无 raid && 冷却到 ──► SETTLING
SETTLING（暂停 AutoEat / AutoOmen / AutoTotem / AutoArmor）
  ──► WAITING_OPEN（rightClickBlock + 等 openContainerId）
  ──► SETTLING_CONTENT（等 SetContent）
  ──► WITHDRAWING（按 FoodRegistry 过滤，取 withdrawSlots 个槽位）
  ──► WAITING_WITHDRAW（等 RequestFuture）──► CLOSING → WAITING_CLOSE → IDLE
```

关键点：

- 监听 `AutoEatOutOfFoodEvent`，食物耗尽时立即尝试，而不是等下一次周期检查；
- 补给期间暂停所有会操作背包的原生模块。`AutoEat` / `AutoOmen` / `AutoTotem`
  继承 `AbstractInventoryModule`，换物品前会发 `CloseContainer`，不暂停会把箱子关掉；
- 取货 predicate 使用 `FoodRegistry` 的 `isSafeFood()`，默认排除金苹果；
- 失败/中止后 5 秒冷却，避免箱子不可达时刷屏。

---

## 与 raid-support 的协作

两个插件都通过 `shared/` 里的 `TaskCoordinator` 申请 `CONTAINER` / `PATHING` 租约：

| 任务 | 优先级 |
|---|---|
| 死亡回位 | 100,000（最高） |
| 不祥之瓶补给 | 30,000 |
| 食物补给 | 20,000 |

- 食物补给正在开箱时，药水补给可以把它标记为 interrupted；
  食物模块会在下一个 tick 关箱、停寻路、恢复原生模块并释放租约；
- 药水补给会让食物补给等下一次机会，不会两个箱子同时打开；
- 死亡回位会抢占 Baritone；补给任务必须释放后它才开始寻路；
- 被中断的任务**不从中途恢复**，而是安全中止 + 短冷却后重新开始，避免半开箱状态。

`foodRestock status` / `raidSupport status` 的 `Task Locks` 字段可以看到当前租约。

---

## 构建 / 运行

```bash
scripts/build-all.sh
cd plugins-src/food-restock
./gradlew test
./gradlew run
```

预期日志：

```text
Found Plugin: id: food-restock
Loading Plugin: food-restock
FoodRestock 0.1.0 loading (MC 26.3.0)
FoodRestock loaded. config: .../config/food-restock/config.json (hot reload on)
```

---

## 已知限制

- 食物箱必须可右键到；放太远/被遮挡会超时中止；
- `onlyWhenNoRaid=true` 时，长时间连续袭击可能无法补食物；可以把该开关关掉，
  但 bot 会离开攻击点；
- 只按 `FoodRegistry` 的 `isSafeFood()` 过滤，不评估饱和度/增益；
- 尚未在真实服务器上跑长时间补给循环。
