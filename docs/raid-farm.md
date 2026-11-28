> **归档说明（2026-11-29）**：本文是袭击农场方案，尚未实现。
> 基础插件与仓库设施（`external-auth` 0.7.0、`config/<id>/`、热重载、开关）已完成；
> 下一步按第 3 节实现 `raid-support`。文中 `zenith-plugins` 指本仓库。
> 仓库实际结构以根 README 为准：插件源码在 `plugins-src/<id>/`，运行期 jar 在 `plugins/`；
> 第 4 节里的根目录布局是当时的规划，仅作历史参考。

# ZenithProxy 袭击农场落地方案 + 插件仓库规划

> 日期：2026-11-29
> 结论依据：
> - ZenithProxy 源码 `rfresh2/ZenithProxy` 分支 `1.21.4`，commit `f11584e`（2026-11-23）
> - 你的 mc-bot 工作副本 `faex1:/home/ws01/source/ws01.ltd/mc-bot`，commit `86fa707`（2026-11-20）
> - 你的认证插件 jar `K8:.../home2/plugins/ZenithProxyExternalAuth.jar`（id `external-auth` v0.6.0，mcVersions `26.3.0`）
> - 服务端 `K12:/opt/mcsmanager/daemon/data/InstanceData/af890737.../server.properties`（online-mode=true，无 Grim）
> - `雨云:/root/exe/drasl/config/config.toml`（Mojang fallback 已启用）

---

## 0. TL;DR

1. **用 ZenithProxy，不扩 mc-bot。** 需求里 4 项是 Zenith 原生能力（攻击 / 喝不祥之瓶 / 袭击判定 / 重生），只剩 2 项要写插件，约 200–250 行。
2. **仓库用「单仓库 + 每个插件独立 Gradle 工程」**，不要把每个新插件都开新仓库。
3. 外置登录插件**先原样搬进新仓库（不改一行代码）**，重建后对比 jar 行为，确认无误再切换部署；仓库里绝不提交 `plugins/config/*.json`（含密码/令牌）。

---

## 1. 为什么是 Zenith（结论与证据）

### 1.1 需求对照

| # | 需求 | ZenithProxy | mc-bot |
|---|---|---|---|
| 1 | 固定点位连续攻击 | ✅ `KillAura`，不移动，3 格内视线可达 | ❌ 无战斗代码 |
| 2 | 没袭击就喝不祥之瓶 | ✅ `AutoOmen` 认 `OMINOUS_BOTTLE` + 查 raid bossbar | ❌ 要写 |
| 3 | 判断是否在袭击中 | ✅ 已解析 `event.minecraft.raid`（排除 victory） | ⚠️ 可写 |
| 4 | 死亡自动重生 | ✅ `AutoRespawn`（默认开） | ✅ 已有 |
| 5 | 图腾/穿甲/换剑 | ✅ `AutoTotem` + `AutoArmor` + `KillAura.switchWeapon` | ❌ 要写 |
| 6 | 药水补给 | ❌ 要写（~120 行） | ✅ `restockFood` 可改 |
| 7 | 死亡回位捡装备 | ❌ 要写（~80 行） | ❌ 要写 |

### 1.2 源码级证据

| 事实 | 位置 |
|---|---|
| `AutoOmen` 的 itemPredicate 只认 `ItemRegistry.OMINOUS_BOTTLE`，并按 `consumeFullOmenStack` 决定是否连最后一瓶也喝 | `module/impl/AutoOmen.java:198-204` |
| 袭击状态来自 bossbar 的 `TranslatableComponent.key().startsWith("event.minecraft.raid") && !contains("victory")` | `AutoOmen.java:214-231` |
| 默认模式 `EFFECT_AND_RAID_INACTIVE` = 无 omen 效果且无袭击时才喝 | `Config.java:459-462` |
| KillAura 敌对名单含 PILLAGER / RAVAGER / VINDICATOR / EVOKER / VEX / WITCH | `KillAura.java:31-38` |
| KillAura 可达判定 = 实体交互距离（默认 3.0）+ 射线，**不移动** | `KillAura.java:315-320`、`Bot.java:1959` |
| `AutoArmor` 默认 `enabled=false`，必须手动开 | `Config.java:351-354` |
| `AntiAFK` 默认 `enabled=true` 且 `walk=true`（walkDistance 8，walkDelayTicks 400） | `Config.java:480-500` |
| `AutoRespawn` 默认开，延迟 100ms | `Config.java:582-584` |
| `AutoTotem` 默认开，`inGame=false`，healthThreshold 20 | `Config.java:380-385` |

### 1.3 环境核查（本次实地确认）

| 项 | 值 | 影响 |
|---|---|---|
| `online-mode` | `true` | Zenith 自身只支持 msa/device_code/prism/offline（`Config.java:52-58`）→ 靠你的 external-auth 插件登录 |
| Drasl `FallbackAPIServers` | Mojang `EnableAuthentication=true` | 即使不用外置号，正版号也能进（备用路径） |
| `mods/` 是否有 Grim | **没有** | 协议层机器人不会被反作弊判定 |
| `difficulty` / `pvp` | `hard` / `true` | 战斗有意义，图腾有价值 |
| `white-list` | `false` | 新号直接进 |

### 1.4 你的认证插件（反查 jar 的结论）

```
id: external-auth   version: 0.6.0   mcVersions: ["26.3.0"]   mixins: []
包名: ltd.ws01.zenithproxy
入口: ExternalAuthPlugin.onLoad → registerModule(ExternalAuthModule) + registerCommand
网络: ExternalAuthHelloHandler 拦 ClientboundHelloPacket → Yggdrasil join
      HelloNameOverrideHandler 改 ServerboundHelloPacket 的 username
认证: YggdrasilClient / AuthSessionManager / TokenStore（token 落 config/external-auth/token.json）
```

这说明：**你完全有能力写 Zenith 插件**，新的打袭击插件照这个包结构、`mcVersions = {"26.3.0"}`、无 mixin 即可。

---

## 2. 农场运行方案（配置层）

### 2.1 模块配置清单

```text
killAura on
killAura attackDelay 12          # 0.6s，贴 1.6 攻速
killAura tpsSync on
killAura raycast off             # 你踩过：raycast 开会静默不攻击
killAura targetPlayers off
killAura targetHostileMobs on
killAura switchWeapon on

autoOmen on
autoOmen mode effectAndRaid      # 无 omen 且无袭击才喝
autoOmen consumeFullOmenStack on

autoTotem on
autoTotem health 8               # 默认 20 会常驻占副手；调低减少换手次数

autoArmor on                     # ★默认关闭，必须开，否则死后不穿甲
autoRespawn on
autoEat on
antiAFK off                      # ★默认开且 walk=on，会每 ~20 秒走 8 格，毁掉固定点位
```

### 2.2 运行循环

```
        ┌─────────────────────────────────────────┐
        │  站在攻击点（固定格），KillAura 自动打   │
        └───────────────┬─────────────────────────┘
                        │ 波次清空 / bossbar 消失
                        ▼
        ┌─────────────────────────────────────────┐
        │ AutoOmen：无 omen 效果且无袭击 → 喝一瓶  │
        └───────────────┬─────────────────────────┘
                        │ 30 秒倒计时（1.21.2+）
                        ▼
        ┌─────────────────────────────────────────┐
        │ 袭击开始（bossbar 出现），KillAura 继续  │
        └───────────────┬─────────────────────────┘
                        │ 死亡（极少数）
                        ▼
   AutoRespawn 重生 → DeathRecovery 走回死亡点 → 拾取 → AutoArmor/AutoTotem
                        │
                        └──→ 回到起点（AutoOmen 再喝）
```

### 2.3 布局建议

| 物件 | 位置 | 原因 |
|---|---|---|
| 攻击点 | 怪物落点正上方/正旁（你已定） | KillAura 3 格内命中 |
| 床 | 攻击点侧后 3–5 格，隔一格墙 | 重生后有 2–4 秒裸奔窗口，避免立刻被贴脸 |
| 药水箱 | **攻击点 4.5 格内**（能射线看到） | `rightClickBlock` 在射程内直接点，补给 1–2 秒，不破坏站位 |
| 备用装备箱 | 同药水箱 | 死亡掉落后若没捡回，可从这里补 |

---

## 3. 插件设计：RaidSupport（约 200–250 行）

### 3.1 三个组件

| 组件 | 职责 |
|---|---|
| `DeathRecoveryModule` | 记录死亡坐标 → 重生后走回 → 等待拾取 → 校验 |
| `PotionRestockModule` | 无袭击且药水不足 → 临时禁用 AutoOmen → 开箱取药 → 关箱 → 恢复 |
| `RaidSupportCommand` | `status` / `now` / `off`，便于现场排障 |

### 3.2 状态机

```
DeathRecovery:
  IDLE ──ClientDeathEvent──► WAIT_RESPAWN
  WAIT_RESPAWN ──isAlive()──► WAIT_CHUNK (30 ticks)
  WAIT_CHUNK ──► PATHING (GoalNear(deathPos,1), 超时 15s)
  PATHING ──到达/超时──► COLLECT (40 ticks，站着自动吸)
  COLLECT ──► VERIFY（背包里有剑/甲？）──否──► PATHING（换相邻格再试，最多 2 次）
  VERIFY ──是──► IDLE

PotionRestock:
  IDLE ──(无 raid && count(OMINOUS_BOTTLE) < min && cooldown 到)──► DISABLE_OMEN
  DISABLE_OMEN ──► OPEN（rightClickBlock）
  OPEN ──getOpenContainerId != 0──► WAIT_CONTENT（40 ticks）
  WAIT_CONTENT ──内容非空──► WITHDRAW（InventoryActionMacros.withdraw）
  WITHDRAW ──RequestFuture 完成──► CLOSE
  CLOSE ──► ENABLE_OMEN ──► COOLDOWN(30s)
  （任何阶段检测到 raid bossbar → 立即中止 → ENABLE_OMEN → 回 IDLE）
```

### 3.3 关键 API（均已核实存在）

| 用途 | API |
|---|---|
| 死亡事件 | `ClientDeathEvent`（`event/client/ClientDeathEvent`） |
| 当前坐标 | `CACHE.getPlayerCache().getX()/getY()/getZ()` |
| 是否存活 | `CACHE.getPlayerCache().getThePlayer().isAlive()` |
| 寻路 | `BARITONE.pathTo(new GoalNear(x,y,z,1))` → `PathingRequestFuture` |
| 右键方块（含寻路） | `BARITONE.rightClickBlock(x,y,z)` |
| 打开容器 id | `CACHE.getPlayerCache().getInventoryCache().getOpenContainerId()` |
| 容器对象 | `...getInventoryCache().getOpenContainer()` |
| 一键取出 | `InventoryActionMacros.withdraw(cid, Predicate<ItemStack>, maxSlots)` |
| 关箱 | `new CloseContainer(cid)` 提交给 `INVENTORY` |
| 找背包物品 | `InventoryUtil.searchPlayerInventory(pred)` 返回槽位，-1 为无 |
| 临时停喝 | `MODULE.get(AutoOmen.class).disable()` / `.setEnabled(true)` |
| raid 判定 | 遍历 `CACHE.getBossBarCache().getBossBars()`，看 `TranslatableComponent.key()` 是否 `event.minecraft.raid` 且不含 `victory` |

### 3.4 代码骨架

> 与 11-28 那份补货文档同源，这里只保留本方案必需部分；编译前请按 `26.3.0-SNAPSHOT` 校对签名。

```java
package ltd.ws01.zenithproxy.raid;

import com.zenith.plugin.api.*;
import ltd.ws01.zenithproxy.raid.module.*;
import ltd.ws01.zenithproxy.raid.command.RaidSupportCommand;

@Plugin(id = "raid-support", version = "0.1.0",
        description = "Raid farm support: death recovery + potion restock",
        authors = {"ws01"}, mcVersions = {"26.3.0"})
public class RaidSupportPlugin implements ZenithProxyPlugin {
    public static RaidSupportConfig CONFIG;
    @Override public void onLoad(PluginAPI api) {
        CONFIG = api.registerConfig("raid-support", RaidSupportConfig.class);
        api.registerModule(new DeathRecoveryModule());
        api.registerModule(new PotionRestockModule());
        api.registerCommand(new RaidSupportCommand());
    }
}
```

```java
public class RaidSupportConfig {
    public boolean deathRecovery = true;
    public int deathPathTimeoutSeconds = 15;
    public int collectTicks = 40;
    public int deathRetries = 2;

    public boolean potionRestock = true;
    public int minPotions = 2;
    public int withdrawSlots = 6;
    public int restockCooldownSeconds = 30;
    public Stash stash = new Stash();

    public static class Stash {
        public int x, y, z;
        public boolean enabled = false;
    }
}
```

```java
public class DeathRecoveryModule extends Module {
    private enum State { IDLE, WAIT_RESPAWN, WAIT_CHUNK, PATHING, COLLECT, DONE }
    private State state = State.IDLE;
    private int ticks = 0, retries = 0;
    private double dx, dy, dz;

    @Override public boolean enabledSetting() { return RaidSupportPlugin.CONFIG.deathRecovery; }

    @Override public List<EventConsumer<?>> registerEvents() {
        return List.of(
            of(ClientDeathEvent.class, e -> {
                dx = CACHE.getPlayerCache().getX();
                dy = CACHE.getPlayerCache().getY();
                dz = CACHE.getPlayerCache().getZ();
                state = State.WAIT_RESPAWN; ticks = 0; retries = 0;
                info("died at [{}, {}, {}], recovery armed", (int) dx, (int) dy, (int) dz);
            }),
            of(ClientBotTick.class, this::tick),
            of(ClientBotTick.Stopped.class, e -> state = State.IDLE)
        );
    }

    private void tick(ClientBotTick e) {
        if (state == State.IDLE || state == State.DONE) return;
        ticks++;
        switch (state) {
            case WAIT_RESPAWN -> {
                if (CACHE.getPlayerCache().getThePlayer().isAlive()) { state = State.WAIT_CHUNK; ticks = 0; }
                else if (ticks > 200) { warn("respawn timeout"); state = State.IDLE; }
            }
            case WAIT_CHUNK -> {
                if (ticks >= 30) {
                    BARITONE.pathTo(new GoalNear((int) dx, (int) dy, (int) dz, 1));
                    state = State.PATHING; ticks = 0;
                }
            }
            case PATHING -> {
                if (!BARITONE.isActive()) { state = State.COLLECT; ticks = 0; }
                else if (ticks > RaidSupportPlugin.CONFIG.deathPathTimeoutSeconds * 20) {
                    BARITONE.stop(); state = State.COLLECT; ticks = 0;
                }
            }
            case COLLECT -> {
                if (ticks >= RaidSupportPlugin.CONFIG.collectTicks) {
                    if (hasGear() || retries >= RaidSupportPlugin.CONFIG.deathRetries) {
                        info("recovery done, gear={}", hasGear());
                        state = State.DONE;   // 由下一次死亡重置
                    } else {
                        retries++;
                        BARITONE.pathTo(new GoalNear((int) dx + 1, (int) dy, (int) dz, 1));
                        state = State.PATHING; ticks = 0;
                    }
                }
            }
            default -> { }
        }
    }

    private boolean hasGear() {
        return InventoryUtil.searchPlayerInventory(s ->
            s != null && ItemRegistry.REGISTRY.get(s.getId()).name().endsWith("_sword")) != -1;
    }
}
```

```java
public class PotionRestockModule extends Module {
    private int ticks = 0;
    private boolean busy = false;
    private long cooldownUntil = 0L;

    @Override public boolean enabledSetting() { return RaidSupportPlugin.CONFIG.potionRestock; }
    @Override public int getPriority() { return 13000; }   // 高于 AutoArmor(12000)：补给这 1–2 秒内不让别的模块插队

    @Override public List<EventConsumer<?>> registerEvents() {
        return List.of(of(ClientBotTick.class, this::tick));
    }

    private void tick(ClientBotTick e) {
        if (busy) return;
        if (System.currentTimeMillis() < cooldownUntil) return;
        if (raidActive()) return;                       // 袭击中绝不补给
        if (countPotions() >= RaidSupportPlugin.CONFIG.minPotions) return;
        var stash = RaidSupportPlugin.CONFIG.stash;
        if (!stash.enabled) return;
        busy = true;
        var omen = MODULE.get(AutoOmen.class);
        omen.disable();                                  // 否则它会 CloseContainer 打断取货
        try {
            BARITONE.rightClickBlock(stash.x, stash.y, stash.z)
                .addExecutedListener(f -> EXECUTOR.execute(this::withdrawAsync));
        } catch (Exception ex) {
            omen.setEnabled(true);
            busy = false;
        }
    }

    private void withdrawAsync() {
        var omen = MODULE.get(AutoOmen.class);
        EXECUTOR.schedule(() -> {
            int cid = CACHE.getPlayerCache().getInventoryCache().getOpenContainerId();
            if (cid != 0) {
                var actions = InventoryActionMacros.withdraw(
                    cid, s -> s != null && s.getId() == ItemRegistry.OMINOUS_BOTTLE.id(),
                    RaidSupportPlugin.CONFIG.withdrawSlots);
                if (!actions.isEmpty()) {
                    INVENTORY.submit(InventoryActionRequest.builder()
                        .owner(this).priority(getPriority()).actions(actions).build());
                }
            }
        }, 1, TimeUnit.SECONDS);
        EXECUTOR.schedule(() -> {
            int cid = CACHE.getPlayerCache().getInventoryCache().getOpenContainerId();
            if (cid != 0) {
                INVENTORY.submit(InventoryActionRequest.builder()
                    .owner(this).priority(getPriority())
                    .actions(List.of(new CloseContainer(cid))).build());
            }
            omen.setEnabled(true);
            cooldownUntil = System.currentTimeMillis() + RaidSupportPlugin.CONFIG.restockCooldownSeconds * 1000L;
            busy = false;
        }, 4, TimeUnit.SECONDS);
    }

    private boolean raidActive() {
        for (var bar : CACHE.getBossBarCache().getBossBars().values())
            if (isRaidComponent(bar.getTitle())) return true;
        return false;
    }

    private boolean isRaidComponent(Component c) {
        if (c instanceof TranslatableComponent t) {
            var k = t.key();
            return k.startsWith("event.minecraft.raid") && !k.contains("victory");
        }
        for (var child : c.children()) if (isRaidComponent(child)) return true;
        return false;
    }

    private int countPotions() {
        int n = 0;
        for (var s : CACHE.getPlayerCache().getPlayerInventory())
            if (s != null && s.getId() == ItemRegistry.OMINOUS_BOTTLE.id()) n += s.getAmount();
        return n;
    }
}
```

> 说明：上面的 `withdrawAsync` 用固定延迟（1s / 4s）只是把时序写短，**生产实现必须改成轮询**：
> ① 每 tick 检查 `getOpenContainerId() != 0` 才继续（右键 future 完成 ≠ 箱子已开，见 3.5 第 1 条）；
> ② 等容器上半区出现非空物品再取（开箱瞬间内容是空的，要等 `SetContent`）；
> ③ 持有 `INVENTORY.submit(...)` 返回的 `RequestFuture`，`isCompleted()` 之后才发 `CloseContainer`（否则 `hasActiveRequest()` 会拒绝关箱）。
> 骨架只表达结构，不要直接上线。

### 3.5 五个必须知道的坑

1. **`BARITONE.pickup()` 会跑出农场。** `FollowProcess.ItemFollowTarget`（`:204-227`）对 item 实体**没有半径过滤**，会把已加载区块里所有掉落物都当目标。死亡回收只能用 `GoalNear(死亡点,1)`。
2. **AutoOmen 会关掉你正在开的箱子。** `AbstractInventoryModule.switchToItem()` 在换物品前先 `CloseContainer`（`:114-117`）。所以补给期间必须 `disable()` AutoOmen，`finally` 里恢复。
3. **重生后有 2–4 秒裸奔窗口。** 背包清空、甲和剑都在地上；若床紧贴攻击点，可能二次死亡。床位隔墙 3–5 格。
4. **重生瞬间区块未加载，实体不可见。** 必须等 20–30 tick 再寻路/判断拾取，否则会以为"地上没东西"直接结束。
5. **袭击中禁止补给。** `AutoOmen` 在你走开时不会喝（有 raid 就不喝），但你会离开攻击点、怪会跟过来。状态机每个阶段都要先检查 bossbar。

### 3.6 优先级怎么取

| 模块 | 默认优先级 |
|---|---|
| AutoArmor | 12000 |
| AutoEat | 11000 |
| AutoOmen | 10000 |
| KillAura | 8000 |
| 本插件补给 | 13000（最高，仅在补给那 1–2 秒占用） |

数值越大越优先（`InventoryManager.java:41-43`），且**同一时刻只允许一个库存请求**，所以补给完成后要立刻释放，别长期占用。

### 3.7 验收清单

- [ ] 手动 `.raidSupport status` 能看到药水数量、raid 状态、上次死亡坐标
- [ ] 空手站桩，`killAura` 能清完 5 波（记录是否有怪停在 3 格外）
- [ ] 药水清零后，插件在 30 秒内补满并恢复 AutoOmen
- [ ] 补给途中人为触发袭击（`/raid` 或喝一瓶），插件立即中止且不卡死
- [ ] 死亡后 15 秒内走回点位、捡回剑与甲、KillAura 继续工作
- [ ] 连续 24 小时：无卡死、无重复开箱、无坐标泄露日志

---

## 4. 仓库规划：要不要一个"插件集"仓库？

### 4.1 三种方案对比

| 方案 | 结构 | 优点 | 缺点 | 适用 |
|---|---|---|---|---|
| A. 每个插件一个仓库 | `ZenithProxyExternalAuth/`、`ZenithProxyRaidSupport/`… | 与官方模板 1:1，构建零风险；版本完全独立；方便单独开源 | 仓库数量膨胀；共享代码要么复制要么发 maven；升 MC 要逐个改 | 插件少、互不相关、要给别人用 |
| B. 单仓库 + Gradle 多模块 | 根 `settings.gradle.kts` include 各子项目 | 共享代码最方便；一次构建全部；统一 CI | `zenithproxy.plugin.dev` 是按单项目设计的（`ZenithProxyDevExtension` 只有 `runDirectory`/`buildConstants`），多项目下 `run` 任务与产物路径要自己调，**未验证**，容易浪费时间 | 插件多、有大量共享代码 |
| C. 单仓库 + 每插件独立 Gradle 工程 | 每个子目录自带 `build.gradle.kts` + `gradlew` | 零兼容风险（每个都像今天的模板）；仍是一个仓库；可独立构建/打 tag | `gradle/wrapper` 重复（每份约 60KB）；共享代码要用 `includeBuild` 或复制 | **推荐：2–5 个插件、单人维护** |

### 4.2 推荐结构

```
zenith-plugins/                      # 新仓库：git.ws01.ltd/ws01/zenith-plugins
├── README.md                        # 插件清单、安装方法、MC 版本矩阵
├── .gitignore                       # build/ run/ plugins/ *.jar（wrapper 除外）
├── docs/
│   ├── raid-farm.md                 # 本文档
│   └── repo-layout.md
├── scripts/
│   ├── build-all.sh                 # for d in */; do (cd $d && ./gradlew build); done
│   └── release.sh                   # 打 tag + 收集 jar 到 dist/
├── external-auth/                   # 从旧仓库原样搬入（v0.6.0）
│   ├── build.gradle.kts
│   ├── gradle.properties            # plugin_name/plugin_id/mc/maven_group
│   ├── gradlew  gradle/wrapper/
│   └── src/main/java/ltd/ws01/zenithproxy/...
└── raid-support/                    # 本次要写的（v0.1.0）
    ├── build.gradle.kts
    ├── gradle.properties            # plugin_name=RaidSupport, plugin_id=raid-support
    ├── gradlew  gradle/wrapper/
    └── src/main/java/ltd/ws01/zenithproxy/raid/...
```

构建方式与今天完全一样：

```bash
cd raid-support && ./gradlew build      # 产物 build/libs/RaidSupport-0.1.0.jar
```

### 4.3 为什么不建议"每个插件一个仓库"

1. **插件是同一产品的功能切片，不是独立产品。** 它们共享：MC 版本（26.3.0）、Java 25 工具链、Gradle 版本、发布流程、部署目录。拆成多仓库等于把这些重复 N 遍。
2. **升级 MC 时最痛。** 26.3 → 26.4 要改 `gradle.properties` 的 `mc` 和 `@Plugin.mcVersions`，还要重编、重测、重发。单仓库一次提交就完成；多仓库要开 N 个 PR、打 N 个 tag。
3. **共享代码会自然出现。** 这次就会遇到：`与 Bossbar/容器/背包交互` 的辅助方法，下个插件（自动农场、自动钓鱼）还会用。单仓库可以先复制，成熟后再抽 `shared/`；多仓库只能发 maven 或复制。
4. **单人维护，仓库数量是负担。** Gitea 上每多一个仓库就多一份权限、CI、README、Issues 的维护成本，收益几乎为零。

### 4.4 什么时候才该拆出去

| 场景 | 是否拆 |
|---|---|
| 插件要单独开源 / 给别人用 / 上架 | 拆（例如 external-auth 若想公开，可保留独立镜像） |
| 插件绑定不同 MC 版本线（如一个 1.21.4 一个 26.3） | 拆 |
| 插件有独立维护者 / 独立发布节奏 | 拆 |
| 只是"功能不同"、"想分开看" | **不拆**，放同一仓库子目录 |

### 4.5 external-auth 怎么迁（低风险步骤）

它在登录关键路径上，**迁移必须是纯搬运，不改一行代码**：

```bash
# 1. 新仓库初始化
git init zenith-plugins && cd zenith-plugins
git remote add origin git@git.ws01.ltd:ws01/zenith-plugins.git

# 2. 用 subtree 保留历史（推荐，能保留 0.6.0 的提交记录）
git subtree add --prefix=external-auth \
  https://git.ws01.ltd/ws01/ZenithProxyExternalAuth.git master

# 3. 原样构建，对比 jar
cd external-auth && ./gradlew clean build
sha256sum build/libs/*.jar
# 与线上 jar 对比：类列表一致、zenithproxy.plugin.json 的 id/version 一致

# 4. 先在一台非生产实例（如 K8 的 home2）替换测试，确认能登录
# 5. 确认后再替换其他实例；旧仓库打 tag 归档，保留只读
```

**回滚**：旧 jar 一直留在 `plugins/` 旁边（改名 `.bak`），出问题 `mv` 回来重启即可。

**绝对不要提交**：`config/external-auth/config.json`（含密码）、`config/external-auth/token.json`（含令牌）、`run/`、`build/`。`.gitignore` 里写死：

```gitignore
**/build/
**/run/
**/plugins/
**/.gradle/
**/*.jar
!**/gradle/wrapper/gradle-wrapper.jar
**/data/
**/*token*.json
```

### 4.6 版本与发布规范

| 项 | 约定 |
|---|---|
| 插件版本 | 各自 `gradle.properties` 的 `plugin_version`，语义化 |
| Git tag | `<plugin-id>-v<version>`，如 `external-auth-v0.6.0`、`raid-support-v0.1.0` |
| 产物命名 | 由 `plugin_name` 决定，如 `RaidSupport-0.1.0.jar` |
| 发布 | Gitea Release 附 jar + 一段"适配 MC 版本 / 是否需要重启"说明 |
| MC 版本 | `gradle.properties` 的 `mc` 与 `@Plugin(mcVersions=...)` 必须一致 |

### 4.7 MC 升级检查清单（26.3 → 26.4）

1. 确认 `com.zenith:ZenithProxy:26.4-SNAPSHOT` 已发布；
2. 各子目录 `gradle.properties` 改 `mc=26.4`，`@Plugin.mcVersions` 改 `26.4`；
3. `./scripts/build-all.sh`；
4. 起一个 `./gradlew run` 的本地实例，确认插件加载日志无 `mcVersions` 警告；
5. 打 tag、发 Release、替换线上 jar、重启。

### 4.8 CI 草图（Gitea Actions）

```yaml
name: build
on: [push, pull_request]
jobs:
  build:
    runs-on: ubuntu-latest
    strategy:
      matrix:
        plugin: [external-auth, raid-support]
    steps:
      - uses: actions/checkout@v4
      - uses: actions/setup-java@v4
        with: { distribution: temurin, java-version: '25' }
      - run: cd ${{ matrix.plugin }} && ./gradlew build --no-daemon
      - uses: actions/upload-artifact@v4
        with:
          name: ${{ matrix.plugin }}
          path: ${{ matrix.plugin }}/build/libs/*.jar
```

> 单人自用可以不接 CI，但 `scripts/build-all.sh` 至少要有，避免"改了 A 忘了编 B"。

---

## 5. 实施顺序（建议）

| 步骤 | 内容 | 预计 |
|---|---|---|
| 1 | 建 `zenith-plugins` 仓库，subtree 迁入 external-auth，原样重建对比 | 1 小时 |
| 2 | 在 K8 非生产实例验证 external-auth 新版能登录 | 30 分钟 |
| 3 | 30 分钟农场测试：KillAura 能否清完 5 波（重点看 3 格外的怪） | 30 分钟 |
| 4 | 写 `raid-support`：DeathRecovery + PotionRestock + 命令 | 1 天 |
| 5 | 本地 `./gradlew run` + 本地 26.3 测试服验证 | 半天 |
| 6 | 上农场跑 24 小时，盯：卡波、二次死亡、补给失败 | 1 天 |

---

## 附录 A：源码速查

```
ZenithProxy 1.21.4 (f11584e)
module/impl/AutoOmen.java:198-231          OMINOUS_BOTTLE + raid bossbar 判定
module/impl/KillAura.java:31-38,315-320    敌对名单 / 3 格可达
module/impl/AutoArmor.java                 自动穿甲（默认关）
module/impl/AutoRespawn.java               死亡重生
module/impl/AbstractInventoryModule.java:114-117  换物品前 CloseContainer
feature/pathfinder/process/FollowProcess.java:204-227  ItemFollowTarget 无半径过滤
feature/inventory/InventoryManager.java:41-43         优先级仲裁
feature/inventory/util/InventoryActionMacros.java:48  withdraw
util/config/Config.java:351-500,582        各模块默认值
plugin/api/PluginAPI.java                  registerModule/registerCommand/registerConfig

服务端
K12:.../server.properties                  online-mode=true, difficulty=hard, 无 Grim
雨云:/root/exe/drasl/config/config.toml    Mojang fallback EnableAuthentication=true
```

## 附录 B：本次核查过的外部命令（摘要）

- `unzip -l ZenithProxyExternalAuth.jar` → id/version/mcVersions/包结构
- `javap` → 插件类与 handler 签名
- `curl maven.2b2t.vc` → `zenithproxy.plugin.dev` 1.2.0，实现 `com.zenith:ZenithProxyDevGradle:1.2.0`，`apply(Project)` 单项目设计
- `grep server.properties` / `ls mods` → 认证与反作弊现状
- `grep drasl config.toml` → 正版回退开关

---

*本文档由小Q整理；代码骨架为结构示意，编译前需按目标 MC 版本校对 API 签名。*
