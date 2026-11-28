# ZenithProxyExternalAuth

为 [ZenithProxy](https://github.com/rfresh2/ZenithProxy) 提供**外置登录**能力的官方插件形态扩展。

> ZenithProxy plugin that lets the bot authenticate against an external Yggdrasil-compatible
> auth server (Drasl / Blessing Skin / LittleSkin / 任何实现了 authlib-injector 规范的服务器)
> instead of Microsoft / Mojang.

---

## 状态

**0.7.0 — 支持 MC 26.3.0；配置迁到仓库根 `config/external-auth/`，支持文件热重载与运行期开关。**

已完成：

- ✅ 已迁移到 ZenithProxy **3.8.2 + MC 26.3.0**（`java` 通道）；编译、单元测试、插件加载与 codec 注册验证通过
- ✅ 插件可加载，注册配置 / 模块 / 命令
- ✅ 用户名密码 → `authenticate` 换取 accessToken，进程内缓存（启动时后台预热）
- ✅ 每次重连都重新 `join`：AES secret 每次新生成，`serverId` hash 每次都不同
- ✅ 真正接管 hello 包，返回 `null` **短路内置 Mojang 流程**
- ✅ token 被拒（401 / 403）时 `refresh` → 失败再完整认证 → 重试一次；
      超时 / 5xx **不重试**
- ✅ outbound 改写 `ServerboundHelloPacket` 的 username，保证目标服 `hasJoined`
      查的是外部角色名
- ✅ 失败原因区分「被服务端拒绝 / 认证服务器不可达 / 配置错误」
- ✅ `extauth status | on | off | test | refresh | reload | reset`
- ✅ 配置文件自动热重载（`WatchService`，保存即生效），`extauth reload` 作为兜底
- ✅ 配置统一放在 `config/external-auth/config.json`（首次启动自动生成；旧 `plugins/config/*.json` 自动迁移）
- ✅ 运行期 `extauth on/off`；关闭时恢复 ZenithProxy 接管前的认证身份
- ✅ status 显示认证 / join 延迟与最后一次 join 时间
- ✅ token 落盘（`config/external-auth/token.json`，0600），重启跳过 authenticate
- ✅ 认证请求可走 ZenithProxy 的 `client.connectionProxy`（SOCKS5 / SOCKS4 / HTTP）
- ✅ 纯环境变量配置（`ZP_EXT_AUTH_*`），适合 Docker / 容器；环境变量优先于 JSON
- ✅ 自带 ZenithProxy 本体 + 插件的 Docker 镜像（`docker compose up -d --build`）
- ✅ 初始配置模板放在仓库：[examples/external-auth.json](examples/external-auth.json)
- ✅ 52 个单元测试（不联网、不依赖代理进程；含 HTTP / SOCKS5 代理转发、配置热重载测试）
- ✅ 0.5.0 曾在真实 Drasl（4.0.1）+ 真实 1.21.4 online-mode 目标服上完成登录验证
      （`Online`，加密握手与 Drasl `join` 均通过）；26.3.0 的实机目标服登录待部署侧确认

### 范围

本插件只负责 **代理 → 目标服务器** 这一条认证链路（bot 自己的登录）。
你作为玩家登录代理（controller / spectator）仍然走 ZenithProxy 原有的 **Mojang `hasJoined`**，
不受本插件影响，也不需要在本插件里配置。

> 「让控制者也使用外置账号」已评估并**明确不做**：它需要 mixin 改写服务端侧的验证逻辑，
> 而控制者继续使用正版账号已经能满足管理需求。分析保留在
> [design.md §4.4 / §4.5](docs/design.md) 作为参考。

使用文档：[docs/usage.md](docs/usage.md) · 设计：[docs/design.md](docs/design.md)

---

## 它解决什么问题

ZenithProxy 内置四种认证方式：`MSA` / `DEVICE_CODE` / `PRISM` / `OFFLINE`。
前三种走 Microsoft 账号，第四种是**完全不认证**。

但很多私服用 [authlib-injector](https://github.com/yushijinhun/authlib-injector) 把认证指向了自建服务器
（[Drasl](https://github.com/unmojang/drasl)、Blessing Skin、LittleSkin…）。这种情况下 bot 两边都不通：

| 方案 | 为什么不行 |
|---|---|
| 正版账号（MSA） | 目标服问的是自己的认证服务器，查无此人 |
| `OFFLINE` | 目标服要求加密握手 + `join`，`OFFLINE` 直接 `AUTH_REQUIRED` 断开 |

本插件补上的就是中间那块：**用外部认证服务器的账号，走完整的加密握手流程**。

---

## 工作原理（一句话）

注册一个优先级 `> 0` 的 client codec，拦截「代理 → 目标服务器」方向的 `ClientboundHelloPacket`，
自己向外部认证服务器完成 `join`，然后**返回 `null` 短路**内置的 Mojang 流程。

**上游核心零 diff**，`git merge upstream` 永不冲突，升级不需要重新编译插件之外的东西。

```
玩家客户端  <---->  [代理服务端]  <---->  [代理客户端]  <---->  目标服务器
                        ▲                   │
                        │                   └── hello → 外部 authenticate + join
                        └── hasJoined → Mojang（不受本插件影响）
```

---

## 安装

> 只支持 `java` 通道。`linux` 原生通道无法加载插件。

```bash
# 切到 java 通道（版本号与你的代理一致）
channel set java 26.3.0
```

把 jar 放进 ZenithProxy 启动目录下的 `plugins/`，重启：

```bash
plugins download <你的 jar 发布地址>
# 或手动放入 plugins/ 目录
```

加载后日志里会出现：

```
ZenithProxyExternalAuth 0.7.0 loading (MC 26.3.0)
client codec 'external-auth' registered (priority 10, LOGIN: hello inbound + hello outbound)
ZenithProxyExternalAuth loaded. config: /<workdir>/config/external-auth/config.json (hot reload on)
```

确认状态：

```
extauth status
```

> 注意：**只放 jar 不会自动登录**。第一次启动只生成空配置，需要填
> `apiBaseUrl` / `username` / 密码（或设置环境变量）；保存后会自动重载（0.2–0.5 秒），
> 也可以执行 `extauth reload`。
> 完整步骤见 [docs/usage.md](docs/usage.md)。

### Docker（镜像自带代理与插件）

仓库提供 `Dockerfile` / `docker-compose.yml`，构建出的镜像已经包含：

- 官方 launcher 和固定版本的 ZenithProxy（`java` 通道，**不是** native `linux`）
- 从本仓库源码编译的插件 jar

当前镜像固定 **ZenithProxy 3.8.0（java 通道，MC 26.3.0）+ 插件 0.7.0**，
镜像名为 `ws01/zenithproxy-external-auth:26.3`。

> **普通用户**（拿到镜像只需要运行）：直接看
> [docs/docker-user.md](docs/docker-user.md)，里面只有“填哪些参数、怎么启动、怎么排查”。
> 构建参数、volume 实现、升级细节看 [docs/docker.md](docs/docker.md)。

仓库内构建/开发时（命令在 `plugins-src/external-auth/` 目录执行）：

```bash
cp .env.example .env      # 填目标服、外置认证地址、角色名、密码
docker compose up -d --build
docker compose logs -f
```

默认用 named volume 持久化 `/opt/ZenithProxy`（配置、日志、插件 token 都在里面）。
设计取舍、构建参数、bind mount、升级和排错见 [docs/docker.md](docs/docker.md)。

---

## 配置

首次加载后生成 `config/external-auth/config.json`：

```json
{
  "enabled": true,
  "apiBaseUrl": "https://drasl.example.com/authlib-injector",
  "username": "Alice",
  "password": "",
  "clientToken": "",
  "httpTimeoutSeconds": 10,
  "autoRefreshToken": true,
  "persistToken": true,
  "useConnectionProxy": false,
  "logLoginPackets": true
}
```

| 字段 | 说明 |
|---|---|
| `enabled` | 总开关。关闭时插件完全不介入登录流程 |
| `apiBaseUrl` | authlib-injector 兼容的 API 根，**不含** `/authserver` 或 `/sessionserver`（误填会自动纠正） |
| `username` | 角色名。多角色账户必须填**角色名**，不是账户用户名 |
| `password` | 建议留空，改用环境变量 `ZP_EXT_AUTH_PASSWORD` |
| `clientToken` | 可留空；留空时服务端生成，refresh 仍可用 |
| `httpTimeoutSeconds` | join 在登录关键路径上，不宜过长（默认 10） |
| `autoRefreshToken` | join 被 401/403 拒绝时 refresh / 重新认证并重试一次 |
| `persistToken` | 把 accessToken 存到 `config/external-auth/token.json`（0600），重启时跳过 authenticate |
| `useConnectionProxy` | 认证 HTTP 跟随 `client.connectionProxy`（还需在 `config.json` 里启用代理） |
| `logLoginPackets` | 联调用，打印捕获到的 hello 包 |

> 明文密码会落在 `config/external-auth/config.json`。请 `chmod 600`，并确保不要提交到仓库。

### 环境变量（Docker）

所有字段都可以用 `ZP_EXT_AUTH_*` 环境变量覆盖，**非空环境变量优先于 JSON**，
并且不会写回配置文件。最常用的三个：

```bash
export ZP_EXT_AUTH_API_URL='https://drasl.example.com/authlib-injector'
export ZP_EXT_AUTH_USERNAME='Alice'
export ZP_EXT_AUTH_PASSWORD='********'
```

完整变量表（`ZP_EXT_AUTH_ENABLED` / `CLIENT_TOKEN` / `HTTP_TIMEOUT_SECONDS` /
`PERSIST_TOKEN` / `USE_CONNECTION_PROXY` / `LOG_LOGIN_PACKETS` 等）和 Docker 示例见
[docs/usage.md](docs/usage.md)。

### token 缓存文件

`persistToken=true`（默认）时，认证成功后会把 token 写到
`config/external-auth/token.json`，权限尽量设为 `0600`：

```json
{
  "version": 1,
  "apiBaseUrl": "https://drasl.example.com/authlib-injector",
  "username": "directly",
  "accessToken": "…",
  "clientToken": "…",
  "profileId": "e4b5463c-04dc-4bf3-b2c4-4fca100d8269",
  "profileName": "directly",
  "authenticatedAt": 1793430988403
}
```

- 启动时如果 API 地址、认证用户名、显式 `clientToken` 都匹配，会直接恢复会话，**不再请求 authenticate**
- token 被目标服拒绝时仍会走 refresh → 完整认证的兜底
- 文件是明文 bearer token，拿到它等价于拿到该账号的 join 能力：
  不想要就设 `persistToken=false`，或用 `extauth reset` 删除
- 修改配置后 token 不匹配会自动丢弃，不需要手动删

### 认证走代理

如果机器必须通过代理才能访问认证服务器：

```json
// config.json
"client": {
  "connectionProxy": {
    "enabled": true,
    "type": "SOCKS5",
    "host": "127.0.0.1",
    "port": 7890
  }
}
```

```json
// config/external-auth/config.json
"useConnectionProxy": true
```

- 支持 `SOCKS5` / `SOCKS4` / `HTTP`，已用真实 HTTPS 认证服务器验证
- 两个开关都打开才生效；缺一个会直连，并在启动日志里说明
- **SOCKS 代理不支持用户名密码**（JDK 传输层限制）；需要认证请用 `HTTP` 代理
- 代理只影响认证请求，不影响 bot 连目标服的连接（后者本来就走 `client.connectionProxy`）

### 会自动改写 `config.json`

配置完整时，插件在登录前会把 `config.json` 的认证部分对齐到外部账号：

```json
"authentication": {
  "accountType": "offline",
  "username": "<角色的真实名字>",
  "offlineUUID": "<外部档案 UUID>"
}
```

`username` / `offlineUUID` 在 `authenticate` 成功后还会再被服务端返回的档案覆盖一次。
**不需要手动改 `accountType`**；手动把它改回微软登录反而会让插件无法工作。

改完这个文件后**保存即可**（插件会监听 `config/external-auth/`，0.2–0.5 秒内生效），
也可以在 Discord / 终端执行 `extauth reload`。
只有 API / 账号 / 密码 / clientToken / 代理等凭证字段变化时才会丢弃缓存 token 并后台重新认证；
单纯改 `enabled` 或日志开关不会让你重新登录。

---

## 命令

| 命令 | 说明 |
|---|---|
| `extauth status` | 配置、token 缓存、join 统计、最后一次错误。不发网络请求 |
| `extauth on` / `off` | 运行期开关；立即写入 JSON。关闭时恢复接管前的认证身份 |
| `extauth test` | 强制重新认证，验证 API 地址与账号密码 |
| `extauth refresh` | refresh token，失败则完整重新认证 |
| `extauth reload` | 手动重读 `config/external-auth/config.json`（文件监听的兜底） |
| `extauth reset` | 丢弃缓存，下次登录重新认证 |

`test` / `refresh` 会访问外部认证服务器，异步执行，不阻塞命令线程；`reload` 在后台触发认证。

---

## 故障排查

先跑 `extauth status`，再看日志。常见现象：

| 日志 / 现象 | 原因 |
|---|---|
| `external auth is enabled but not usable yet: apiBaseUrl is empty` | 没填配置。插件会放行，由代理报 `AUTH_REQUIRED` |
| `authenticate failed: HTTP 403 ForbiddenOperationException: Invalid credentials…` | 用户名或密码错；多角色账户可能填了账户名 |
| `authenticate succeeded but the server selected no profile (available profiles: …)` | 用提示里列出的角色名重试 |
| `cannot reach https://…` / `timed out` | 认证服务器不可达，或机器无法出网 |
| `join rejected … renewing token` | token 失效，插件会自动 refresh 后重试一次 |
| `HTTP 404 … HTML page` | `apiBaseUrl` 填错（常见：多写/少写 `/authlib-injector`） |
| `Failed to get profile and skin for uuid … Status code: 204` | **正常**：ZenithProxy 去 Mojang 查 bot 皮肤，外部账号当然查不到，不影响登录。可设 `server.updateServerIcon=false` 消除（Discord 头像/昵称同理） |
| 登录后立刻被目标服踢：`Failed to verify username` | 目标服 `hasJoined` 查不到。检查 `username` 是否角色名；插件会在 hello 中自动改写为认证档案名 |
| `AUTH_REQUIRED` 断开 | 插件未加载 / `enabled=false` / 配置不完整 |
| 改了配置但行为没变 | 执行 `extauth reload`；再 `extauth status` 看 Problem 字段 |
| `readable by other users; consider chmod 600` | token 文件权限过宽，`chmod 600 config/external-auth/token.json` |
| `persisted token does not match current config, discarding` | 正常：API / 用户名 / clientToken 变了，旧 token 已删除并会重新认证 |
| `useConnectionProxy=true but client.connectionProxy.enabled=false` | 两个开关都要开；见"认证走代理" |
| 认证超时，但 `curl` 能通 | 检查代理是否支持 HTTPS CONNECT；SOCKS 代理不支持账号密码 |

---

## 构建

```bash
./gradlew build          # 编译 + 单元测试；jar 在 build/libs/
./gradlew test           # 只跑单元测试
./gradlew run            # 带插件跑一个本地 ZenithProxy（生成 run/ 目录）
```

要求 JDK 25 工具链（`javaReleaseVersion = 25`，产物需要 Java 25；26.3 代理本身也要求 25）。
Gradle 会通过 foojay resolver 自动下载 JDK 25；离线环境请自行准备并在 `~/.gradle/gradle.properties`
里配置 `org.gradle.java.installations.paths`。

---

## 文档

| 文档 | 内容 |
|---|---|
| [docs/usage.md](docs/usage.md) | **使用文档**：安装、环境变量、token、代理、排错 |
| [docs/docker-user.md](docs/docker-user.md) | **Docker 用户指南**：拿到镜像后怎么启动、填什么参数 |
| [docs/docker.md](docs/docker.md) | **Docker 构建/维护**：镜像内容、volume、构建参数、升级 |
| [docs/design.md](docs/design.md) | 架构、拦截原理、关键决策、实施计划 |
| [docs/yggdrasil.md](docs/yggdrasil.md) | 外部认证接口约定 + Drasl 对接细节 + curl 验证 |
| [docs/upstream-notes.md](docs/upstream-notes.md) | 上游源码关键位置索引、升级核对清单 |
| [examples/external-auth.json](examples/external-auth.json) | 初始配置模板 |

---

## 许可

AGPL-3.0。与 ZenithProxy 保持一致。

插件以 Java class 形式链接进 ZenithProxy 进程，属于 AGPL 意义上的衍生作品，因此同样采用 AGPL-3.0。
