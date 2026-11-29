# 运行环境与首次配置

本目录已经是一个可直接启动的 ZenithProxy 工作目录：

```text
ZenithProxyPlugins/
├── ZenithProxy.jar                 # 官方 3.8.2+java.26.3.0 release（git 忽略）
├── launch_config.json              # 已关闭自动更新（git 忽略）
├── config.json                     # ZenithProxy 本体配置（git 忽略）
├── plugins/
│   ├── ZenithProxyExternalAuth-0.7.0.jar
│   ├── RaidSupport-0.1.0.jar
│   └── FoodRestock-0.1.0.jar
├── config/
│   ├── external-auth/config.json   # 需要填：外置认证
│   ├── raid-support/config.json    # 需要填：药水箱坐标
│   └── food-restock/config.json    # 需要填：食物箱坐标
└── run.sh                          # 启动脚本
```

这些运行期文件都在根 `.gitignore` 中，**不要提交**。

---

## 1. 填 `config.json` 的目标服务器

ZenithProxy 本体配置，至少改：

```json
"client": {
  "server": {
    "address": "你的服务器地址",
    "port": 25565
  },
  "autoConnect": false
}
```

`autoConnect` 建议先保持 `false`，启动后用 `connect` 命令手动连一次，确认无误再改 `true`。

---

## 2. 填 `config/external-auth/config.json`

```json
{
  "enabled": true,
  "apiBaseUrl": "https://你的认证服务器/authlib-injector",
  "username": "你的角色名",
  "password": "",
  "persistToken": true
}
```

- 密码建议用环境变量 `ZP_EXT_AUTH_PASSWORD`，不要写进文件；
- `apiBaseUrl` 不要带 `/authserver` 或 `/sessionserver`；
- 保存即热重载，也可以执行 `extauth reload` / `extauth status` 检查。

---

## 3. 填 `config/raid-support/config.json`

至少把药水箱坐标填上：

```json
"stash": {
  "enabled": true,
  "x": 100,
  "y": 64,
  "z": -20
}
```

要求：

- 箱子在攻击点 **4.5 格内且视线可达**，否则 `rightClickBlock` 会走过去开箱；
- 药水箱里放不祥之瓶；
- 其他参数先用默认值。

---

## 4. 填 `config/food-restock/config.json`

```json
"minFoodItems": 16,
"withdrawSlots": 1,
"stash": {
  "enabled": true,
  "x": 100,
  "y": 64,
  "z": -20
}
```

- 食物箱和药水箱可以共用同一个箱子；
- `foods` 空数组 = 任何 `FoodRegistry` 安全食物；
- 默认排除金苹果；
- 默认 `onlyWhenNoRaid=true`，袭击中不离开攻击点。

---

## 5. 启动

```bash
./run.sh
```

或者手动：

```bash
ZENITH_DISCORD_DISABLED=true java -jar ZenithProxy.jar
```

`run.sh` 默认在未配置 Discord 时设置 `ZENITH_DISCORD_DISABLED=true`，避免启动时卡在交互输入。

---

## 6. 首次启动后要确认的原生模块

在终端 / Discord 执行：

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

重点：

- `antiAFK` 默认开且会走位，会破坏固定点位，**必须 off**；
- `autoArmor` 默认关，死后不会自动穿甲，**必须 on**；
- `killAura.raycast off`：你之前遇到过 raycast 开启后静默不攻击。

`raidSupport status` 会显示这些模块的检查结果和 `Core Warning`。

---

## 7. 验证命令

```text
raidSupport status
foodRestock status
raidSupport scan 16      # 找附近箱子/桶，输出坐标
raidSupport scan 32      # 范围更大

raidSupport now
foodRestock now
```

`now` 只是请求下一次 tick 尝试；如果药水/食物已经足够、箱子没配置、raid 中，会返回 `Not Started` 和原因。

补给过程中/之后可以看 `status` 的 `Task Locks` 字段，确认两个插件没有同时占用容器/Baritone：

```text
Task Locks: CONTAINER=raid-support/potion-restock:30000, PATHING=...
```

---

## 8. 注意

- 所有 `config/*/config.json` 都含运行期坐标/账号信息，已被 git 忽略；
- 修改插件配置不需要重启，保存后 0.2–0.5 秒热重载；
- 修改 `config.json` 本体仍需重启（或用对应命令即时改内存值）；
- 真实袭击农场建议先跑一轮观察 `Death Recovery` / `Potion Restock` 状态，再跑长时间。
