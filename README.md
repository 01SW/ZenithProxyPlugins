# ZenithProxyExternalAuth

为 [ZenithProxy](https://github.com/rfresh2/ZenithProxy) 提供**外置登录**能力的官方插件形态扩展。

> ZenithProxy plugin that lets the bot authenticate against an external Yggdrasil-compatible
> auth server (Drasl / Blessing Skin / LittleSkin / 任何实现了 authlib-injector 规范的服务器)
> instead of Microsoft / Mojang.

---

## 状态

**0.2.0 — 可用。**

已完成：

- ✅ 插件可加载，注册配置 / 模块 / 命令
- ✅ 用户名密码 → `authenticate` 换取 accessToken，进程内缓存（启动时后台预热）
- ✅ 每次重连都重新 `join`：AES secret 每次新生成，`serverId` hash 每次都不同
- ✅ 真正接管 hello 包，返回 `null` **短路内置 Mojang 流程**
- ✅ token 被拒（401 / 403）时 `refresh` → 失败再完整认证 → 重试一次；
      超时 / 5xx **不重试**
- ✅ outbound 改写 `ServerboundHelloPacket` 的 username，保证目标服 `hasJoined`
      查的是外部角色名
- ✅ 失败原因区分「被服务端拒绝 / 认证服务器不可达 / 配置错误」
- ✅ `extauth status | test | refresh | reset`
- ✅ Yggdrasil 协议客户端单元测试（11 个，不联网、不依赖代理进程）
- ✅ 已在真实 Drasl（4.0.1）+ 真实 1.21.4 online-mode 目标服上完成登录验证
      （`Online`，加密握手与 Drasl `join` 均通过）

未做（按需再加）：

- ⬜ 服务端侧：正版控制者与外部账号**并存**（需要 mixin，见 [design.md §4.4](docs/design.md)）
- ⬜ token 落盘（当前仅内存：进程重启后多一次 HTTP，但不会有明文 token 文件）
- ⬜ 认证请求不跟随 ZenithProxy 的 `client.connectionProxy`，需要能直连认证服务器

设计见 [docs/design.md](docs/design.md)。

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
channel set java 1.21.4
```

把 jar 放进 ZenithProxy 启动目录下的 `plugins/`，重启：

```bash
plugins download <你的 jar 发布地址>
# 或手动放入 plugins/ 目录
```

加载后日志里会出现：

```
ZenithProxyExternalAuth 0.2.0 loading (MC 1.21.4)
client codec 'external-auth' registered (priority 10, LOGIN: hello inbound + hello outbound)
ZenithProxyExternalAuth loaded. config: plugins/config/external-auth.json
```

确认状态：

```
extauth status
```

---

## 配置

首次加载后生成 `plugins/config/external-auth.json`：

```json
{
  "enabled": true,
  "apiBaseUrl": "https://drasl.example.com/authlib-injector",
  "username": "Alice",
  "password": "",
  "clientToken": "",
  "httpTimeoutSeconds": 10,
  "autoRefreshToken": true,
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
| `logLoginPackets` | 联调用，打印捕获到的 hello 包 |

> 明文密码会落在 `plugins/config/external-auth.json`。请 `chmod 600`，并确保不要提交到仓库。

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

---

## 命令

| 命令 | 说明 |
|---|---|
| `extauth status` | 配置、token 缓存、join 统计、最后一次错误。不发网络请求 |
| `extauth test` | 强制重新认证，验证 API 地址与账号密码 |
| `extauth refresh` | refresh token，失败则完整重新认证 |
| `extauth reset` | 丢弃缓存，下次登录重新认证 |

`test` / `refresh` 会访问外部认证服务器，异步执行，不阻塞命令线程。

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

---

## 构建

```bash
./gradlew build          # 编译 + 单元测试；jar 在 build/libs/
./gradlew test           # 只跑 Yggdrasil 协议客户端测试
./gradlew run            # 带插件跑一个本地 ZenithProxy（生成 run/ 目录）
```

要求 JDK 25 工具链（`javaReleaseVersion = 21`，产物兼容 21+）。
Gradle 会通过 foojay resolver 自动下载 JDK 25；离线环境请自行准备并在 `~/.gradle/gradle.properties`
里配置 `org.gradle.java.installations.paths`。

---

## 文档

| 文档 | 内容 |
|---|---|
| [docs/design.md](docs/design.md) | 架构、拦截原理、关键决策、实施计划 |
| [docs/yggdrasil.md](docs/yggdrasil.md) | 外部认证接口约定 + Drasl 对接细节 + curl 验证 |
| [docs/upstream-notes.md](docs/upstream-notes.md) | 上游源码关键位置索引、升级核对清单 |

---

## 许可

AGPL-3.0。与 ZenithProxy 保持一致。

插件以 Java class 形式链接进 ZenithProxy 进程，属于 AGPL 意义上的衍生作品，因此同样采用 AGPL-3.0。
