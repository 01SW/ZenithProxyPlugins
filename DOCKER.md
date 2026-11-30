# Docker 镜像

这是包含 **ZenithProxy + 三个插件** 的单镜像：

- ZenithProxy `3.8.2`（`java` 通道，MC `26.3.0`）
- `external-auth` 0.7.0
- `raid-support` 0.1.0
- `food-restock` 0.1.0

镜像内已经固化了代理 jar、launcher 和插件，容器启动不需要再从 GitHub 下载。

## 构建

```bash
docker build -t ws01/zenithproxy-suite:26.3 .
```

或者：

```bash
docker compose build
```

构建阶段会用 Gradle 编译三个插件，首次构建需要访问 Maven/Gradle 仓库，之后有 Docker 层缓存。

当前镜像：

```text
ws01/zenithproxy-suite:26.3        （主 tag）
ws01/zenithproxy-suite:3.8.2-26.3  （固定版本 tag）
ws01/zenithproxy-suite:latest
```

## 快速启动

```bash
cp .env.example .env
# 编辑 .env：目标服、外链认证、药水箱/食物箱坐标
docker compose up -d
docker compose logs -f
```

从零启动时 `.env` 至少需要：

```dotenv
MC_SERVER_ADDRESS=YOUR_SERVER_ADDRESS
MC_SERVER_PORT=25565
MC_AUTO_CONNECT=true

ZP_EXT_AUTH_API_URL=https://login.example.com/authlib-injector
ZP_EXT_AUTH_USERNAME=YourCharacterName
ZP_EXT_AUTH_PASSWORD=...

ZP_RAID_STASH_X=100
ZP_RAID_STASH_Y=64
ZP_RAID_STASH_Z=-20

ZP_FOOD_STASH_X=100
ZP_FOOD_STASH_Y=63
ZP_FOOD_STASH_Z=-20
```

> **不要把 `.env` 提交到 git**，里面是密码。仓库只提交 `.env.example`。
>
> 如果复用已有的 `config.json` / `config/`（见下文 bind mount），这些变量可以留空，
> 插件会直接从挂载的文件读取。

## 环境变量

### ZenithProxy 本体

| 变量 | 写入/作用 |
|---|---|
| `MC_SERVER_ADDRESS` | `client.server.address` |
| `MC_SERVER_PORT` | `client.server.port` |
| `MC_AUTO_CONNECT` | `client.autoConnect` |
| `ZENITH_CONFIG_<path>` | 任意 `config.json` 字段，路径用 `_` 分隔，例如 `ZENITH_CONFIG_client_extra_autoOmen_enabled=true` |
| `ZENITH_DISCORD_DISABLED` | 无 Discord 时设为 `true`，镜像默认已处理 |
| `ZP_AUTO_UPDATE` | `true` 允许 launcher 跟随上游同 MC 通道更新；默认关闭 |

### external-auth

| 变量 | 作用 |
|---|---|
| `ZP_EXT_AUTH_API_URL` | authlib-injector 根地址 |
| `ZP_EXT_AUTH_USERNAME` | 角色名 |
| `ZP_EXT_AUTH_PASSWORD` | 密码（建议只放 `.env`） |
| `ZP_EXT_AUTH_PERSIST_TOKEN` | 是否持久化 token，默认 `true` |

### raid-support

| 变量 | 作用 |
|---|---|
| `ZP_RAID_ENABLED` | 插件总开关 |
| `ZP_RAID_STASH_X/Y/Z` | 药水箱坐标；三个都给时自动 `stash.enabled=true` |
| `ZP_RAID_STASH_ENABLED` | 显式覆盖 stash 开关 |
| `ZP_RAID_MIN_POTIONS` | 低于多少瓶补货 |
| `ZP_RAID_WITHDRAW_SLOTS` | 单次取多少个槽位 |
| `ZP_RAID_SPOT_X/Y/Z` | 击杀点坐标；三个都给时自动启用 raidSpot |
| `ZP_RAID_SPOT_ENABLED` | 显式覆盖击杀点回位开关 |

### food-restock

| 变量 | 作用 |
|---|---|
| `ZP_FOOD_ENABLED` | 插件总开关 |
| `ZP_FOOD_STASH_X/Y/Z` | 食物箱坐标；三个都给时自动 `stash.enabled=true` |
| `ZP_FOOD_STASH_ENABLED` | 显式覆盖 stash 开关 |
| `ZP_FOOD_MIN_FOOD_ITEMS` | 低于多少食物补货 |
| `ZP_FOOD_WITHDRAW_SLOTS` | 单次取多少个槽位 |
| `ZP_FOOD_ONLY_WHEN_NO_RAID` | 袭击中是否允许离开攻击点 |

环境变量只覆盖**内存中的配置**，不写回 JSON；文件热重载后会重新应用。

## 数据持久化

`/opt/ZenithProxy` 是运行目录，compose 默认使用 named volume：

```yaml
volumes:
  - zenithproxy:/opt/ZenithProxy
```

里面会生成：

```text
/opt/ZenithProxy/
├── config.json
├── launch_config.json
├── plugins/
│   ├── ZenithProxyExternalAuth.jar
│   ├── RaidSupport.jar
│   └── FoodRestock.jar
├── config/
│   ├── external-auth/config.json
│   ├── raid-support/config.json
│   └── food-restock/config.json
└── log/
```

如果想直接使用仓库里已有的配置，可以改成 bind mount（`docker-compose.yml` 里已经留了注释）：

```yaml
volumes:
  - zenithproxy:/opt/ZenithProxy
  - ./config.json:/opt/ZenithProxy/config.json
  - ./config:/opt/ZenithProxy/config
```

这会复用当前裸机运行的核心 `config.json`、三个插件配置和 token，**不需要重新调参**。
注意 `config.json` / `config/*/config.json` 里可能包含账号、token、箱子坐标，不要提交。

如果从零开始，只用 `.env`，则核心模块（`killAura` / `autoOmen` / `antiAFK` 等）需要在容器终端里再用命令配置一次，或通过 `ZENITH_CONFIG_*` 注入。

## 操作容器

```bash
# 看日志
docker compose logs -f

# 进入代理终端（Ctrl-p Ctrl-q 脱离，不要 Ctrl-C）
docker compose attach zenithproxy

# 重启
docker compose restart

# 重新构建并升级插件
docker compose up -d --build

# 停止
docker compose down
```

进入终端后可以执行：

```text
extauth status
raidSupport status
foodRestock status
raidSupport bossbars
```

## 镜像更新

代码改动后：

```bash
docker compose up -d --build
```

entrypoint 会：

- 从镜像补齐缺失的 launcher / `ZenithProxy.jar` / `launch_config.json`；
- 把新的三个插件 jar 同步到 volume 的 `plugins/`；
- 保留已有的 `config.json`、插件配置和 token。

镜像固定代理版本，默认不自动更新。只有显式设置 `ZP_AUTO_UPDATE=true` 才会让 launcher 跟随上游。
