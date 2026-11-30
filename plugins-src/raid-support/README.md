# RaidSupport

`raid-support` 是 ZenithProxy 的袭击农场辅助插件，补上原版模块没有的两件事：

1. **死亡回位拾取**：记下死亡坐标，复活后走回去、原地等待拾取、校验剑/甲；
2. **不祥之瓶补给**：无袭击且背包药水不足时，去药水箱取货，取完关箱并恢复 AutoOmen。

> 攻击、喝不祥之瓶、袭击判定、自动重生仍然由 ZenithProxy 内置模块负责
> （`killAura` / `autoOmen` / `autoRespawn` / `autoArmor` / `autoTotem`）。
> 本插件只在它们之间补状态机，不重复实现战斗逻辑。

当前版本：**0.1.0**，适配 **ZenithProxy 3.8.2 + MC 26.3.0（java 通道）**。

---

## 配置

首次启动生成 `config/raid-support/config.json`：

```json
{
  "enabled": true,
  "debug": false,
  "deathRecovery": {
    "enabled": true,
    "pathTimeoutSeconds": 15,
    "collectTicks": 40,
    "retries": 2,
    "respawnTimeoutTicks": 200,
    "postRespawnDelayTicks": 30
  },
  "potionRestock": {
    "enabled": true,
    "minPotions": 2,
    "withdrawSlots": 6,
    "cooldownSeconds": 30,
    "failureCooldownSeconds": 5,
    "emptyStashCooldownSeconds": 300,
    "omenSettleTicks": 5,
    "startupGraceTicks": 60,
    "openTimeoutTicks": 100,
    "contentSettleTicks": 10,
    "withdrawTimeoutTicks": 100,
    "closeTimeoutTicks": 60
  },
  "stash": {
    "enabled": false,
    "x": 0,
    "y": 64,
    "z": 0
  },
  "raidSpot": {
    "enabled": true,
    "x": -121563,
    "y": 36,
    "z": 82291,
    "tolerance": 1.0,
    "pathTimeoutSeconds": 10,
    "retryCooldownSeconds": 5
  }
}
```

### 击杀点回位（raidSpot）

bot 被击退 1–2 格就可能超出 KillAura 距离，导致 raid 卡住。开启后：

1. 只要 bot 不在 `raidSpot` 的 `tolerance` 范围内，就先暂停原生 `AutoOmen`；
2. 用低优先级 `PATHING` 租约走回击杀点（不会打断药水/食物补给或死亡回位）；
3. 到达后才恢复 `AutoOmen`，它才会喝药开下一轮。

`pathfinder.allowBreak=false` 时寻路不会挖方块；走不过去就超时/冷却重试，不会破坏农场。

完整模板见 [`config/raid-support/config.example.json`](../../config/raid-support/config.example.json)。

### 必填项

`stash.enabled=true` 且 `stash.x/y/z` 指向药水箱。**药水箱必须在攻击点 4.5 格内**，
`rightClickBlock` 才能在射程内直接点开，不会把 bot 带离站位。

### 生效方式

- 保存文件即热重载（约 0.2–0.5 秒）；
- `extauth` 式的命令开关：`raidSupport on/off`；
- 也可以直接改 `enabled`；
- 非法 JSON 会被拒绝，保留上一份可用配置。

---

## 命令

| 命令 | 说明 |
|---|---|
| `raidSupport` / `raidSupport status` | 开关、死亡状态、药水数量、raid 状态、冷却、原生模块检查、最近消息 |
| `raidSupport now` | 强制下一次 tick 尝试补给（仍检查袭击/药水/死亡回位） |
| `raidSupport scan [radius]` | 扫描附近箱子/桶/末影箱，输出坐标 |
| `raidSupport entities [radius]` | 扫描附近活体实体，排查 raid 怪是否在攻击范围 |
| `raidSupport bossbars` | 打印 bossbar 标题和 health，排查卡 raid |
| `raidSupport on` / `off` | 插件总开关，立即写入配置文件并同步模块 |
| `raidSupport reload` | 手动重读配置（文件监听的兜底） |

别名：`raidsupport`。

---

## 行为

### DeathRecovery

```text
IDLE
  ── ClientDeathEvent ──► WAIT_RESPAWN
WAIT_RESPAWN
  ── 复活 ──► WAIT_CHUNK（默认 30 tick，等区块/实体加载）
WAIT_CHUNK
  ──► PATHING（GoalNear(死亡点, 1)，超时 15s）
PATHING
  ── 到达/超时 ──► COLLECT（默认 40 tick，原地等待拾取）
COLLECT
  ├─ 背包有剑/甲 ──► DONE
  └─ 没有 ──► 换相邻点重试（默认 2 次）──► PATHING
```

设计取舍：

- **不用 `BARITONE.pickup()`**：`FollowProcess.ItemFollowTarget` 对掉落物没有半径过滤，
  会去捡已加载区块里的所有东西，容易跑出农场；这里只用 `GoalNear` 走到死亡点；
- **复活后延迟寻路**：重生瞬间区块未加载，直接判断会以为“地上没东西”；
- **每次死亡重置状态**，`DONE` 只用于状态展示。

### PotionRestock

```text
IDLE
  ── 无 raid && 药水 < minPotions && 冷却到 ──► SETTLING
SETTLING（禁用 AutoOmen，等它当前动作结束）
  ──► WAITING_OPEN（rightClickBlock + 等 openContainerId != 0）
WAITING_OPEN
  ──► SETTLING_CONTENT（等 SetContent 同步）
SETTLING_CONTENT
  ──► WITHDRAWING（提交 InventoryActionMacros.withdraw）
WITHDRAWING
  ──► WAITING_WITHDRAW（等 RequestFuture 完成）
WAITING_WITHDRAW
  ──► CLOSING（提交 CloseContainer）──► WAITING_CLOSE ──► IDLE
```

任意阶段检测到 **raid / 死亡 / 超时** → 立即关箱并中止；失败冷却默认 5 秒。

关键点：

- **补给期间禁用 AutoOmen**：`AbstractInventoryModule.switchToItem()` 换物品前会发
  `CloseContainer`，会把正在开的箱子关掉；结束后按原状态恢复；
- **不用固定 delay**：右键 future 完成 ≠ 箱子已打开；开箱瞬间内容可能为空；
  必须轮询 `getOpenContainerId()` 与内容，并在取出 `RequestFuture` 完成后再关箱；
- **优先级 13000**：高于 AutoArmor(12000) / AutoEat(11000) / AutoOmen(10000)，
  但 `InventoryManager` 同一时刻只允许一个请求，所以仍需等待/重试；
- **死亡回位期间不补给**：避免两个状态机同时抢 Baritone / 背包。

---

## 推荐的内置模块配置

本插件不修改这些配置，需要你在 ZenithProxy 侧确认：

```text
killAura on
killAura attackDelay 12
killAura tpsSync on
killAura raycast off
killAura targetPlayers off
killAura targetHostileMobs on
killAura switchWeapon on

autoOmen on
autoOmen mode effectAndRaid
autoOmen consumeFullOmenStack on

autoTotem on
autoTotem health 8

autoArmor on
autoRespawn on
autoEat on
antiAFK off
```

`antiAFK` 默认开启且会走位，会破坏固定点位，务必关闭。
`autoArmor` 默认关闭，死后不会自动穿甲，务必打开。

---

## 构建 / 运行

```bash
# 在仓库根
scripts/build-all.sh

# 单个插件
cd plugins-src/raid-support
./gradlew test
./gradlew run
```

`./gradlew run` 会生成 `run/config/raid-support/config.json`，日志应出现：

```text
Found Plugin: id: raid-support
Loading Plugin: raid-support
RaidSupport 0.1.0 loading (MC 26.3.0)
RaidSupport loaded. config: .../config/raid-support/config.json (hot reload on)
```

---

## 已知限制

- 死亡回位只按坐标寻路，**默认同一维度**；跨维度死亡不会恢复；
- 药水箱必须可右键到（射程内、无遮挡）；放太远会超时中止；
- 依赖 `autoRespawn` 开启；如果关闭，死亡回位会等到超时后放弃；
- 尚未在真实 5 波袭击农场跑满 24 小时；首次上线建议先 `raidSupport status`
  观察状态迁移，并先手动测试一次 `raidSupport now`。
