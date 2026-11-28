# Docker 部署：镜像自带 ZenithProxy 与插件

> **普通用户 / 只需要运行镜像？** 看 [docker-user.md](docker-user.md)：只需要准备一个
> 环境变量文件、执行一条 `docker run` 或 `docker compose up -d`。
>
> 本文面向构建者/维护者，说明 Dockerfile、版本固定、volume 实现、构建参数和升级方式。

本仓库的 `Dockerfile` 会构建一个**开箱即用**的镜像：

- 基础运行环境是 Java 25（Alpine 3.23），对应 ZenithProxy 的 `java` 通道；
- 镜像内已经包含官方 launcher、**固定版本**的 ZenithProxy jar，以及从本仓库源码编译的
  `ZenithProxyExternalAuth` 插件；
- 第一次启动不需要联网下载代理，也不需要手动把 jar 放进 `plugins/`。

> 当前固定组合：**ZenithProxy 3.8.0（`java` 通道，MC 26.3.0）+ 插件 0.7.0**。
> 玩家客户端版本由代理自带 ViaVersion 处理；bot 连目标服按 26.3.0 原生协议。

> 与官方镜像的区别：官方的 `ghcr.io/rfresh2/zenithproxy:latest-alpine` 只带 launcher，
> 首次启动时才下载 ZenithProxy。本镜像在构建阶段就把代理 jar 和插件固化进镜像。
> 官方镜像的制作方式见 <https://github.com/rfresh2/ZenithProxyDocker>。

---

## 1. 镜像里有什么

| 路径 | 内容 | 是否随容器重建丢失 |
|---|---|---|
| `/opt/zenith` | 只读载荷：launcher、`launcher/ZenithProxy.jar`、`launch_config.json`、插件 jar、LICENSE/NOTICE | 不会（在镜像层里） |
| `/opt/ZenithProxy` | 运行目录，也是声明的 `VOLUME`：`config.json`、`plugins/`、`log/`、token | 默认会；挂载 volume 后持久化 |
| `/opt/ZenithProxy/launch` | 官方 launcher（从 `/opt/zenith` 复制） | 挂载后持久化 |
| `/opt/ZenithProxy/launcher/ZenithProxy.jar` | 代理本体（java 通道） | 挂载后持久化 |
| `/opt/ZenithProxy/launch_config.json` | 版本、release channel、自动更新开关 | 挂载后持久化 |
| `/opt/ZenithProxy/plugins/ZenithProxyExternalAuth.jar` | 本插件（每次启动与镜像内副本比对同步） | 挂载后持久化 |
| `/opt/ZenithProxy/config/external-auth/config.json` | 插件配置（首次加载自动生成） | 挂载后持久化 |
| `/opt/ZenithProxy/config/external-auth/token.json` | 明文 bearer token（`persistToken=true` 时） | 挂载后持久化 |

**为什么运行目录和镜像载荷分开？** Docker 的 bind mount 会遮住镜像里同一路径的内容。
如果把 launcher / 代理 jar 直接放在 `/opt/ZenithProxy`，用户一旦
`-v ./data:/opt/ZenithProxy`，镜像里的文件就全被遮住，容器起不来。
`docker/entrypoint.sh` 会在启动时把 `/opt/zenith` 里**缺失**的文件补到运行目录，
因此 named volume、bind mount、空目录都能工作。

---

## 2. 设计取舍

| 选择 | 原因 |
|---|---|
| `java` 通道 + 官方 Alpine launcher | 插件只支持 `java` 通道；Alpine 版是官方为 Java 通道提供的 launcher，镜像更小 |
| 保留 launcher，而不是直接 `java -jar` | 复用官方的 `--unattended` / `--env-config` 环境变量、Java 探测、更新与重启逻辑；直接跑 jar 会丢掉这些 |
| 构建时下载并校验代理 jar | 满足“镜像自带本体”；固定 `ZENITH_VERSION`，并用 SHA-256 校验 |
| 插件在镜像构建阶段从源码编译 | 镜像与仓库源码一致，不依赖开发机上的 `build/libs` |
| 默认关闭自动更新 | 镜像固定一个经过验证的上游版本；上游在同一 MC 通道内更新仍可能改动插件 API。需要跟随时再显式打开 |
| entrypoint 负责补文件 | bind mount 遮住镜像内容时仍能启动；同时不覆盖用户已有的配置/更新 |
| 每次启动同步插件 jar | 重建镜像后 `docker compose up -d` 即自动升级插件，不需要手动删旧 jar |

自动更新默认值写在 `docker/launch_config.json` 里：

```json
"auto_update": false,
"auto_update_launcher": false
```

需要让 launcher 跟随上游 `java.26.3.0` 构建时，设置 `ZP_AUTO_UPDATE=true`。
注意：这会让 launcher 在 volume 里替换代理 jar，插件兼容性由你自行承担。

---

## 3. 快速开始

以下命令在 `plugins-src/external-auth/` 目录执行：

```bash
cp .env.example .env
# 编辑 .env：目标服地址、外置认证地址、角色名、密码
docker compose up -d --build
docker compose logs -f
```

首次构建需要访问 GitHub Releases、Maven Central、`maven.2b2t.vc`、
`plugins.gradle.org` 和 `services.gradle.org`（Gradle 发行版与依赖）。构建完成后，
**容器启动本身不需要**再访问 GitHub 下载代理。

日志里应能看到：

```text
[zenith-entrypoint] restoring launch from the image
[zenith-entrypoint] restoring ZenithProxy.jar from the image
[zenith-entrypoint] installing bundled plugin ZenithProxyExternalAuth.jar
...
[Plugin] Found Plugin:
  id: external-auth
[Plugin.external-auth] ZenithProxyExternalAuth 0.7.0 loading (MC 26.3.0)
[Module] client codec 'external-auth' registered (priority 10, LOGIN: hello inbound + hello outbound)
[Plugin.external-auth] external auth: api=... username=... ...
```

进入终端执行 `extauth status`：

```bash
docker compose attach zenithproxy
# 输入：extauth status
# 退出 attach 而不停容器：Ctrl-p Ctrl-q
```

> 在 attach 状态下按 `Ctrl-C` 会结束代理进程。请用 `Ctrl-p Ctrl-q` 脱离。
> 没有使用固定 `container_name`，所以多实例时可以用不同的 compose project name
> （`docker compose -p bot2 up -d`）并存。

没有 Discord 账号也没关系：**首次启动**（还没有 `config.json`）时，没有提供
`ZENITH_DISCORD_TOKEN` 会自动设置 `ZENITH_DISCORD_DISABLED=true`，代理以无头模式运行。
已有 `config.json` 时请用 `ZENITH_CONFIG_discord_enable` 或直接编辑该文件来切换。

---

## 4. 配置

### 4.1 外置认证（插件）

插件完全支持环境变量，配置优先级：**非空环境变量 > `config/external-auth/config.json`**。
最常用的三个：

| 变量 | 说明 |
|---|---|
| `ZP_EXT_AUTH_API_URL` | authlib-injector 根地址，例如 `https://login.example.com/authlib-injector`，不要带 `/authserver` |
| `ZP_EXT_AUTH_USERNAME` | **角色名**（多角色账户不要填账户登录名） |
| `ZP_EXT_AUTH_PASSWORD` | 密码；放在 `.env` / secret 里，不要写进 compose 文件 |

完整变量表见 [usage.md §5](usage.md#5-环境变量docker-友好)。其他常用项：

```yaml
ZP_EXT_AUTH_PERSIST_TOKEN: "true"          # token 落盘，重建容器不重新 authenticate
ZP_EXT_AUTH_HTTP_TIMEOUT_SECONDS: "10"
ZP_EXT_AUTH_LOG_LOGIN_PACKETS: "false"     # 稳定后可以关掉 hello 日志
ZP_EXT_AUTH_USE_CONNECTION_PROXY: "false"  # 需要走客户端代理时再开
```

`config/external-auth/config.json` 会在第一次加载插件时自动生成。只使用环境变量时
不需要提前创建它，密码也不会被写回该文件。

环境变量只在进程启动时读取：改完 `.env` 后执行 `docker compose up -d` 重建容器；
`extauth reload` 只重新读取 JSON，不会重新读取环境变量。

### 4.2 目标服务器（ZenithProxy 自身）

镜像的默认 `CMD` 是 `--unattended --env-config`，所以 `ZENITH_CONFIG_<path>` 会被
launcher 写进 `config.json`。路径用 `_` 表示层级，大小写敏感。

普通用户可以用简写（entrypoint 会自动转成对应的 `ZENITH_CONFIG_*`，显式值优先）：

```yaml
environment:
  MC_SERVER_ADDRESS: "10.0.0.13"
  MC_SERVER_PORT: "25565"
  MC_AUTO_CONNECT: "true"
```

完整映射：

| 变量 | 写入 `config.json` |
|---|---|
| `ZENITH_CONFIG_client_server_address` | `client.server.address` |
| `ZENITH_CONFIG_client_server_port` | `client.server.port` |
| `ZENITH_CONFIG_client_autoConnect` | `client.autoConnect` |
| `ZENITH_CONFIG_discord_enable` | `discord.enable` |
| `ZENITH_CONFIG_server_bind_port` | `server.bind.port` |

注意：launcher 每次启动都会用这些环境变量**重写**对应字段；不要同时手工改这些字段，
否则会被覆盖。没有设置 `MC_SERVER_*` / `ZENITH_CONFIG_*` 时，`config.json` 使用代理
默认值（目标 `2b2t.org`、`autoConnect=false`），可以在 volume 里直接编辑。

如果你覆盖了镜像的 `CMD`（例如改成 `--setup`），需要自己把 `--env-config` 带上，
否则 `ZENITH_CONFIG_*` 不会生效。

### 4.3 Discord

| 场景 | 做法 |
|---|---|
| 不用 Discord（推荐先用这个跑通） | 首次启动不设置 `ZENITH_DISCORD_TOKEN`；entrypoint 自动 `ZENITH_DISCORD_DISABLED=true` |
| 启用 Discord | 同时设置 `ZENITH_DISCORD_TOKEN`、`ZENITH_DISCORD_CHANNEL_ID`、`ZENITH_DISCORD_ROLE_ID` |
| 强制关闭 | 显式设置 `ZENITH_DISCORD_DISABLED=true` |

`ZENITH_DISCORD_DISABLED` 主要作用于 launcher 的首次 unattended setup；如果 volume
里已经有 `config.json`，切换 Discord 请用 `ZENITH_CONFIG_discord_enable=true/false`
（会写入 `discord.enable`），或直接编辑 volume 里的 `config.json`。

### 4.4 端口

默认代理监听 `0.0.0.0:25565`，compose 映射 `25565:25565`。如果通过
`ZENITH_CONFIG_server_bind_port` 改了监听端口，记得同步改 `ports`。

---

## 5. volume 与权限

推荐用 named volume（compose 里已经配好）：

```yaml
volumes:
  - zenithproxy:/opt/ZenithProxy
```

也支持 bind mount：

```yaml
volumes:
  - ./data:/opt/ZenithProxy
```

entrypoint 会把缺失的 launcher、代理 jar、`launch_config.json`、插件 jar 复制进
`./data`。已有文件**不会被覆盖**（插件 jar 除外，见下）。

行为细节：

- 只复制“缺失或空”的文件；已有 `launch` / `ZenithProxy.jar` / `launch_config.json`
  视为用户状态，不会被镜像版本覆盖。
- 插件 jar 每次启动都会和镜像内副本比较内容；不同则替换。旧版本遗留下来的
  `ZenithProxyExternalAuth-<version>.jar` 会被删除，避免同一个 plugin id 加载两次。
  不想让 entrypoint 管插件：设置 `ZP_PLUGIN_AUTOSYNC=false`。
- 容器默认以 root 运行；bind mount 的宿主目录会由容器用户写入（rootless Docker
  下通常显示为 `nobody`）。如果宿主机用户需要读写，自行 `chown` 或使用 named volume。
- token 文件权限尽量为 `0600`，里面是**明文 bearer token**。备份/同步 volume 时注意。
- 想彻底重置（包括 token、配置、日志）：`docker compose down -v`（会删除 volume）。

---

## 6. 更新

### 6.1 更新插件 / 重建镜像

```bash
git pull
docker compose up -d --build
```

entrypoint 检测到插件 jar 内容变化后会自动替换；`config.json`、token、日志都保留。
如果只是重启（镜像没变），插件同步是 no-op。

### 6.2 更新 ZenithProxy 本体

镜像默认固定版本。升级流程：

1. 修改 `docker-compose.yml` 里 `build.args.ZENITH_VERSION`（以及必要时的 `ZENITH_MC_VERSION`）。
2. 重新构建镜像。
3. 删掉 volume 里的旧代理 jar 和旧 `launch_config.json`，让 entrypoint 从新镜像补：
   ```bash
   docker compose run --rm -T --entrypoint sh zenithproxy \
     -c 'rm -f /opt/ZenithProxy/launcher/ZenithProxy.jar /opt/ZenithProxy/launch_config.json'
   docker compose up -d --force-recreate
   ```

`--force-recreate` 确保 entrypoint 重新执行、把新镜像里的文件补进 volume；只删文件后
`docker compose up -d` 可能认为容器已经是最新的而不重启。

> 为什么不能自动覆盖？因为 volume 里的代理 jar 可能已经被 launcher 自动更新过，
> entrypoint 不能判断它比镜像新还是旧。保留“已有文件不覆盖”是更安全的行为。

如果开启了 `ZP_AUTO_UPDATE=true`，上游更新会落在 volume 里；想回到镜像固定版本，
同样删除上面两个文件后重启。

### 6.3 构建参数

| 参数 | 默认值 | 说明 |
|---|---|---|
| `ZENITH_VERSION` | `3.8.0` | 上游 release 版本；对应 tag `3.8.0+java.26.3.0` |
| `ZENITH_MC_VERSION` | `26.3.0` | 必须与插件 `gradle.properties` 的 `mc` 一致，否则插件会被跳过 |
| `ZENITH_JAR_SHA256` | `217d17fd14025d11be2c7321ae6b0baf7213ee47ad435ce9180e2921d602ceba` | 代理 jar 的 SHA-256；升级版本时请更新，传空字符串可跳过校验 |
| `ZENITH_LAUNCHER_TAG` | `launcher-v3` | 官方 launcher release tag |

直接构建（Docker 构建上下文是 **`plugins-src/external-auth/` 目录**，不是仓库根）：

```bash
cd plugins-src/external-auth   # 如果从 ZenithProxyPlugins 仓库根开始
docker build \
  --build-arg ZENITH_VERSION=3.8.0 \
  --build-arg ZENITH_MC_VERSION=26.3.0 \
  -t ws01/zenithproxy-external-auth:26.3 .
```

多架构（launcher 会按 `TARGETARCH` 选择 `amd64` / `aarch64`）：

```bash
docker buildx build --platform linux/amd64,linux/arm64 \
  -t ws01/zenithproxy-external-auth:26.3 --push .
```

构建阶段会从本仓库源码执行 `./gradlew build`（包含单元测试）。Gradle 依赖通过
BuildKit cache mount 缓存在 `/root/.gradle`，重复构建会快很多。首次构建还需要下载
Gradle 发行版和依赖；`Dockerfile` 对网络抖动做了 3 次重试。

> 插件构建使用的是 `build.gradle.kts` 里的
> `com.zenith:ZenithProxy:26.3.0-SNAPSHOT`。上游在同一 MC 分支更新 API 时，
> 插件可能编译失败，或编译通过但和镜像固定的代理版本不兼容。升级
> `ZENITH_VERSION` 时请同时验证插件的加载与登录。

---

## 7. 排错

| 现象 | 原因 / 处理 |
|---|---|
| 日志只有 `Potential Plugins Found`，没有 `Plugin Loaded` | 用了 native `linux` 通道。本镜像强制 `ZENITH_PLATFORM=java`；如果你自己覆盖了 entrypoint/CMD，改回来 |
| `plugins` 目录里没有插件 jar | 检查 `[zenith-entrypoint]` 日志；`ZP_PLUGIN_AUTOSYNC=false` 会跳过同步 |
| 插件被跳过：`incompatible MC version` | 镜像的 `ZENITH_MC_VERSION` 与插件 `mcVersions` 不一致；重建镜像或改回 `26.3.0` |
| `external auth is enabled but not usable yet: apiBaseUrl is empty` | `ZP_EXT_AUTH_API_URL` / `USERNAME` / `PASSWORD` 没设全；改完重启容器（环境变量不会热重载） |
| `authenticate failed: HTTP 403 ... Invalid credentials` | 密码错，或 `ZP_EXT_AUTH_USERNAME` 填了账户名而不是角色名 |
| `AUTH_REQUIRED` 断开 | 插件未加载 / `ZP_EXT_AUTH_ENABLED=false` / 配置不完整 / 误用了 native 通道 |
| `Failed to verify username` | 目标服 `hasJoined` 查不到；确认用户名是角色名，插件会在 hello 中改写 |
| `permission denied` 写 `config/external-auth` | bind mount 的 UID/GID 不匹配；用 named volume 或以 root 运行/调整宿主权限 |
| 容器启动后立刻退出 | 看 `docker compose logs`；常见是 Discord 三个变量只给了一个，或 `ZP_AUTO_UPDATE` 非法（退出码 64） |
| 启动时仍去 GitHub 下载 | 删掉了 `launch_config.json` 或 `launcher/ZenithProxy.jar`，launcher 只能重新下载；恢复镜像内副本或重新创建 volume |
| `HTTP 404 ... HTML page` | `ZP_EXT_AUTH_API_URL` 少了/多了 `/authlib-injector` |

更完整的认证排错见 [usage.md §10](usage.md#10-故障排查)。

---

## 8. 安全与许可

- 不要把 `ZP_EXT_AUTH_PASSWORD` 写进 `docker-compose.yml` 或提交 `.env`；
  `.env` 已在 `.gitignore` 中。生产环境可以用 Docker secret 配合入口脚本导出为环境变量，
  或由外部注入。
- `external-auth-token.json` 是明文 bearer token，拿到它等价于拿到该账号的 join 能力。
- 镜像包含两个 AGPL-3.0 作品（ZenithProxy 与 ZenithProxyExternalAuth）；
  `/opt/zenith/LICENSE` 和 `/opt/zenith/NOTICE` 随镜像分发。再分发镜像时请保留，
  并按 AGPL 提供对应源码。
