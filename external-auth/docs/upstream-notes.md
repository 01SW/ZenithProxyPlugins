# 上游坐标与升级核对

本插件依赖 ZenithProxy 的内部 API（`com.zenith.*`），这些不是稳定契约。
本文记录**我们依赖了哪些位置**，以及**上游升级时要重新核对什么**。

> 基线：`rfresh2/ZenithProxy`，分支 `26.3.0`，提交 `9b97eeb`（2026-10-31，该分支 HEAD）。
> 0.5.0 时代的行号来自 1.21.4 的 `084e5d78`；26.3.0 以**类名 + 方法名**为准，
> 0.6.0 已在该分支的发布物上编译、加载并注册 codec。
> 复核方法：
> ```bash
> git clone https://github.com/rfresh2/ZenithProxy.git
> cd ZenithProxy && git log --oneline -1        # 确认提交
> ```

---

## 1. 依赖的坐标

| 关注点 | 位置 | 我们为什么依赖它 |
|---|---|---|
| 插件初始化早于登录 | `Proxy.java:199` | 保证 `onLoad` 里改配置/注册 codec 一定早于第一次登录 |
| 登录入口 | `Proxy.java:625` | `logIn()`，`onLoad` 的相对时间锚点 |
| 自动加白名单的条件 | `Proxy.java:641` | `accountType != OFFLINE` 才加，我们必然走 OFFLINE |
| 认证分派 | `Authenticator.java:59` | OFFLINE 分支不发网络请求，直接用 config 里的 profile |
| HELLO 处理 + Mojang join | `CHelloHandler.java:44` | **核心拦截目标** |
| OFFLINE 断开分支 | `CHelloHandler.java:23-27` | `shouldAuthenticate=true` 时直接断，必须短路 |
| 离线分支正常路径 | `CHelloHandler.java:52-55` | `shouldAuthenticate=false` 时上游能自己处理，我们放行 |
| 目标服档案回写 | `CLoginFinishedHandler.java:17` | 覆盖 `ProfileCache`，决定最终显示身份 |
| codec 短路语义 | `CodecRegistry.java:62` `handleInbound()` | 返回 `null` 即 break，是零 diff 的理论基础 |
| codec outbound 顺序 | `CodecRegistry.java:75` `handleOutgoing()` | **低优先级先执行**，我们的 10 排在最后，改写 hello 才不会被覆盖 |
| 内置 client codec 优先级 | `PacketCodecRegistries.java:99-100` | `priority = 0`，我们必须 `> 0` |
| 模块注册 codec | `Module.java:44` / `:76-81` | `registerClientPacketHandlerCodec()` 在 `enable()` 里注册 |
| 模块启停 | `Module.java:129` | `syncEnabledFromConfig()` → `enabledSetting()` |
| hello 名称来源 | `ClientSession.java:197` `send(new ServerboundHelloPacket(...))` | 名字来自 `MinecraftProtocol` 的 profile，即 `logIn()` 时的 config |
| 重连重建协议 | `Proxy.java:473` `connect()` → `logIn()` | 每次重连都会重新构造 profile，改 config 才对下一次生效 |
| 离线身份 | `Authenticator.java:60-66` | `offlineUUID`（为空则随机）+ `username`，不发网络请求 |
| 离线 UUID 算法 | `UUID.nameUUIDFromBytes` | 插件用 `md5("OfflinePlayer:"+name)` 保持稳定 |
| 启动顺序 | `Proxy.java:199` / `:201` | 插件初始化 → 保存 config → 连接；插件在 onLoad 里改 config 是安全窗口 |
| 配置保存 | `Globals.java:179` `saveConfigAsync()` | `@Locked`，可以在任意线程调用，不会写坏 config.json |
| 连接代理配置 | `Config.java:667` `ConnectionProxy` | 认证请求可选走它（SOCKS5 / SOCKS4 / HTTP） |
| 代理类型枚举 | `mcprotocollib` `ProxyInfo.Type` | 上游配置里的 `HTTP` / `SOCKS4` / `SOCKS5` |
| HTTP 传输库 | `net.lenni0451.commons.httpclient:1.9.2` | ZenithProxy 已内置（`Authenticator` 同款），插件复用它做代理传输，不新增运行时依赖 |
| 玩家验证 | `UserAuthTask.java:29` | 服务端侧 `hasJoined`；控制者外置**已明确不做**，仅作位置记录 |
| 服务端 serverId | `ServerSession.java:143` | 恒返回 `""` |
| sessionserver 地址写死 | `SessionServerApi.java:28` | 客户端侧 `joinServer` 写死 Mojang；插件不碰它 |
| `Api.baseUrl` 包私有 | `Api.java:14` | 子包访问不到，所以补丁必须自带 `requestTo()` |
| 白名单按名字查 | `PlayerListsManager.java:106-114` | 三级回退，外部账号一律查不到 → 必须按 UUID 加 |
| 聊天签名可用性 | `ChatCache.java:62` | 证书为 null 时返回 false，只打 warning，不会崩 |
| 控制者登录发档案 | `SLoginFinishedOutgoingHandler.java:206` | 控制者看到的是 bot 的档案 |
| mixin 失败处理 | `ProxyLaunchWrapper.java:53-55` + `SharedApplicationClassLoader.java:33-52` | `FailStrategy.THROW` + 醒目报错，不是静默 |

> 0.6.0 实际编译/测试所用依赖：
> `com.zenith:ZenithProxy:26.3.0-SNAPSHOT`（`26.3.0-20261029.021448-4`）。
> 上面的行号对应该发布物的 sources jar；与文档开头的 `084e5d78` 相比有少量漂移，
> 以**类名 + 方法名**为准。
>
> Docker 镜像固定的运行时版本是 `3.8.0+java.26.3.0`（见 `Dockerfile` 的
> `ZENITH_VERSION` / `ZENITH_MC_VERSION`）；0.6.0 插件已在它上面完成加载和 codec 注册验证。
> 26.3.0 真实目标服的登录仍建议在部署环境实机确认。
> 升级镜像的上游版本时要重新跑本节/第 2 节的核对清单。

---

## 2. 升级核对清单

上游发新版时按顺序跑：

```bash
# 1. 有哪些相关文件变了
git diff --stat <old>..<new> -- \
  src/main/java/com/zenith/network/client/handler/incoming/CHelloHandler.java \
  src/main/java/com/zenith/network/codec/ \
  src/main/java/com/zenith/module/api/Module.java \
  src/main/java/com/zenith/network/client/Authenticator.java \
  src/main/java/com/zenith/network/client/ClientSession.java \
  src/main/java/com/zenith/feature/api/sessionserver/SessionServerApi.java \
  src/main/java/com/zenith/Globals.java
```

```bash
# 2. 编译（这里会替你抓出签名变更）
./gradlew build

# 3. 协议客户端单元测试（不依赖代理进程）
./gradlew test
```

```bash
# 4. 起一个实例，确认 codec 真的注册上了
./gradlew run
#   → 日志应出现 "ZenithProxyExternalAuth ... loading"
#   → 连一次服，应出现 "[hello] shouldAuthenticate=... externalAuth=takeover|passthrough"
```

### 必须人工确认的几件事

1. `CHelloHandler` 里 `joinServer` 的调用点是否还在、参数是否还是 `(uuid, accessToken, sharedSecret)`。
2. `PacketCodecRegistries` 里内置 client codec 的优先级是否仍是 `0`——若上游抬高到 ≥ 10，
   我们需要相应调整（outbound 方向是**低优先级先执行**，语义相反，别搞混）。
3. `CONFIG.authentication.offlineUUID` / `username` 是否仍被 `Authenticator` 的 OFFLINE 分支采用，
   以及 `ServerboundHelloPacket` 是否仍只有 `(username, profileId)` 两个字段。
4. `CONFIG.client.connectionProxy` 的字段名、`ProxyInfo.Type` 的枚举值是否改变
   （认证代理依赖它们；编译期会抓出签名变更，枚举改名不会）。

### 分支滚动

上游默认分支随 MC 版本滚动（`1.21.5`、`26.1.x`…）。跨版本时至少需要：

- 改 `gradle.properties` 的 `mc`
- 重编插件

若上游改了 `Module` / `PacketHandlerCodec` 的签名，编译期就会失败，**这比运行期静默失效好得多**——
这也是不选核心补丁的原因之一。

---

## 3. 插件约束（容易忘）

| 约束 | 规则 | 违反后果 |
|---|---|---|
| `plugin_id` | `[a-z][a-z0-9-_]{0,63}` | 插件加载失败 |
| `plugin_version` | `[0-9]+\.[0-9]+\.[0-9]+`（**纯三段**） | 加载失败 |
| `mcVersions` | 必须包含当前 MC 版本或 `*` | 插件被跳过，日志有 "incompatible MC version" |
| `codec id` | 全局唯一 | 重复注册被静默忽略（`CodecRegistry.register` 按 id 去重） |
| `codec priority` | 必须 `> 0` 才能排在内置之前 | 拦截不生效，Mojang join 照常执行 |

> ⚠️ 别把代理核心的版本格式（`3.8.0+java.26.3.0`）套到插件上。
> `X.Y.Z+channel` 是**代理自动更新器**的要求（`RestAutoUpdater.java:82`），与插件无关，
> 插件用带 `+` 的版本会直接加载失败。

---

## 4. 已验证但暂未使用的能力

| 能力 | 位置 | 备注 |
|---|---|---|
| 插件 mixin | `Plugin.mixins()` + `ProxyLaunchWrapper` | java 通道开箱即用；native 镜像不行 |
| `FailStrategy.THROW` | `ProxyLaunchWrapper.java:53` | mixin 写错会响亮报错并禁用插件 |
| `PluginLoadTestTask` | `buildSrc/` | 上游自己的插件加载测试任务，可借鉴做 CI |
| `plugins.blockCommandsUntilLoaded` | `Config.java:901` | 命令阻塞等到插件加载完 |

---

## 5. 合规

ZenithProxy 是 **AGPL-3.0**。本插件以 class 形式链接进同一进程，属于衍生作品，
因此同样使用 AGPL-3.0，源码公开。

- 不要往仓库提交任何账号密码
- 插件配置在运行目录 `plugins/config/external-auth.json`，不在仓库里
- 若要给他人分发编译好的 jar，请一并提供源码
