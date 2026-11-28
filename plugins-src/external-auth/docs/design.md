# 设计

> 上游基线：`rfresh2/ZenithProxy`，分支 `1.21.4`，提交 `084e5d78`（该分支的默认 HEAD）。
> 文中行号对应此次提交，上游变动后可能漂移，核对方法见 [upstream-notes.md](upstream-notes.md)。
>
> 26.3.0 迁移（0.6.0）：插件已按 26.3.0 重新编译，核心设计不变；本文的 1.21.4
> 行号和验证记录保留为历史基线。
>
> 0.7.0 变更：配置迁移到 `config/external-auth/config.json`，插件自己读写并监听文件，
> **不再使用 `PluginAPI.registerConfig`**（它的路径写死在 `plugins/config/`）。
> 认证、codec、join 逻辑不变；新增 `extauth on/off` 与文件热重载。

---

## 1. 两条链路

ZenithProxy 把「玩家 / 代理 / 目标服」串成两条独立的认证链路，**方向相反，查的服务器也相反**：

```
玩家客户端  <---->  [代理服务端 Proxy Server]  <---->  [代理客户端 Proxy Client]  <---->  目标 MC 服务器
                    (ServerSession)                    (ClientSession)
                          ▲                                    ▲
                          │                                    │
               hasJoined  │                                    │  joinServer
                          │                                    │
                     Mojang 或外部                       外部认证服务器
```

| 方法 | 唯一调用点 | 方向 | 该查谁 |
|---|---|---|---|
| `joinServer(...)` | `CHelloHandler.java:44` | 代理 → 目标服 | **外部认证服务器** |
| `hasJoined(...)` | `UserAuthTask.java:29` | 玩家 → 代理 | Mojang（正版控制者） |

两个方法**共用同一个单例** `SessionServerApi.INSTANCE`，而地址在构造器里写死（`:28`）。

这就推翻了「改一个 baseUrl 通吃」的想法：指向外部服务器后，正版控制者连代理时会被拿去问外部服务器，
查无此人 → `Failed to verify username.`

> **结论：两个方向必须分开路由。** 好在两个方法各只有一个调用点，分向路由不需要改任何调用方。

---

## 2. 为什么在 codec 层拦截

ZenithProxy 的网络包全部经过一个可插拔的 codec 链。`CodecRegistry.handleInbound()`：

```java
for (int i = 0; i < codecs.length; i++) {   // 按 priority 从高到低
    if (p == null) break;                   // ★ 返回 null 即短路，后续 codec 不再执行
    if (codec.getActivePredicate().test(session))
        p = codec.handleInbound(p, session);
}
```

内置 client codec 的 `priority = 0`（`PacketCodecRegistries.java:99-100`），在 LOGIN 状态挂着 `CHelloHandler`。

所以只要注册一个 `priority > 0` 的 client codec，处理完 `ClientboundHelloPacket` 后**返回 `null`**，
内置的 Mojang join 就永远不会执行——**零核心 diff**。

### 两个容易踩的点

1. **不要**给自己的 codec 设 `allowUnhandledInbound(false)`。
   这会把 LOGIN 阶段所有你没有注册 handler 的包（压缩、LoginFinished、cookie）全部吞掉。
   Builder 默认是 `true`，除非你显式改成 `false`，否则不会出问题。
2. **只有确认接管认证时才返回 `null`**。插件未启用 / 未配置、或者目标服是离线模式
   （`shouldAuthenticate=false`）时，必须返回原包交回上游——否则要么把登录流程吞掉，
   要么重写一遍上游已经写对的密钥交换。

### 可以直接复用的上游工具

| 能力 | 复用点 |
|---|---|
| 生成 AES secret | `SessionServerApi.INSTANCE.generateClientKey()`（public） |
| 算 serverId hash | `SessionServerApi.INSTANCE.getSharedSecret(...)`（public） |
| 加密启用 | `ClientSession.enableEncryption(key)` |
| 线程池 | `Globals.EXECUTOR` |

> **没有**复用 `com.zenith.feature.api.Api`：它的 `baseUrl` 是包私有、请求超时写死 12 秒，
> 而且会在类初始化时碰 `Globals` 的静态状态，让协议客户端无法脱离代理进程测试。
> 认证请求使用 ZenithProxy 已内置的 `net.lenni0451.commons.httpclient`（上游 `Authenticator` 用的也是它），
> 这样 SOCKS5 / SOCKS4 / HTTP 代理和 HTTP 代理认证都能直接复用，且不增加任何运行时依赖。

唯一不能复用、必须自己实现的是 `joinServer()` 里那个写死的 URL 和它背后的请求逻辑；
`authenticate` / `refresh` 上游也没有对外的等价方法。

---

## 3. 实现架构

```
ExternalAuthPlugin                 入口：配置 → AuthSessionManager → 模块 → 命令
├── ExternalAuthConfig             配置（config/external-auth/config.json）
├── ExternalAuthConfigLoader       extauth reload：读配置并覆盖字段（不替换实例）
├── ExternalAuthEnv                环境变量覆盖层（Docker 友好，配置只读快照）
├── AuthSessionManager             有效配置 / 懒认证 / token 缓存 / join 重试 / 状态统计
├── auth.YggdrasilClient           authenticate / refresh / join（lenni0451 httpclient）
│   ├── auth.AuthSession           accessToken + clientToken + profile（不可变）
│   ├── auth.ProxySettings         HTTP / SOCKS4 / SOCKS5 代理设置
│   ├── auth.TokenStore            accessToken 落盘（config/<id>/token.json，0600）
│   └── auth.YggdrasilException    区分「被拒绝（401/403）」和「不可达 / 超时 / 解析失败」
├── ExternalAuthModule             enabledSetting() 恒 true；注册 codec
│   └── PacketHandlerCodec         id="external-auth", priority=10, LOGIN
│       ├── inbound  ClientboundHelloPacket  → ExternalAuthHelloHandler
│       └── outbound ServerboundHelloPacket  → HelloNameOverrideHandler
└── ExternalAuthCommand            extauth status | test | refresh | reload | reset
```

### ExternalAuthHelloHandler 的实际逻辑

```java
public ClientboundHelloPacket apply(ClientboundHelloPacket p, ClientSession session) {
    if (!active) return p;                 // 未启用/未配置：交回上游，行为与没装一致
    if (!p.isShouldAuthenticate()) return p; // 离线目标服：上游 CHelloHandler 自己能走完

    SecretKey key = SessionServerApi.INSTANCE.generateClientKey();   // 复用上游工具
    EXECUTOR.execute(() -> {                                         // 阻塞 HTTP 必须离开事件循环
        try {
            AuthSession auth = manager.getOrAuthenticate();          // 有缓存就直接用
            String sharedSecret = SessionServerApi.INSTANCE
                .getSharedSecret(p.getServerId(), p.getPublicKey(), key); // 复用上游 hash 算法
            manager.join(auth, sharedSecret);                        // 403 → refresh/重认证 → 重试一次
            session.send(new ServerboundKeyPacket(p.getPublicKey(), key, p.getChallenge()),
                         f -> session.enableEncryption(key));
        } catch (YggdrasilException e) {
            session.disconnect("External auth failed: " + e.getMessage()); // 预期失败：不附带堆栈
        }
    });
    return null;   // ★ 短路内置 handler，Mojang join 不会执行
}
```

> **不要自己重写离线分支**。上游 `CHelloHandler:23-27` 在 `shouldAuthenticate=false` 时能正常走完，
> 重复实现只会多一处出 bug 的地方。

### 为什么还要改写 outbound `ServerboundHelloPacket`

目标服收到 hello 后，用包里的 **username** 去问它自己的 sessionserver `hasJoined`。
而 `MinecraftProtocol` 是在 `Proxy#logIn()` 时用 `CONFIG.authentication.username` 构造的，
那时插件可能还没认证完（或者用户把配置填成了账户用户名）。

`HelloNameOverrideHandler` 在 hello 发出的最后一刻（outbound 方向 priority 低的先执行，
所以我们的 10 在最后）把名字和 UUID 换成认证服务器认定的档案，把 `Failed to verify username`
这类错误挡在登录之前。它是保险，不是主路径：`AuthSessionManager` 在认证成功后已经把
`config.json` 的 username / offlineUUID 改对了。

### 身份如何对上

`Authenticator.login()` 在 `accountType == OFFLINE` 时（`:60-66`）用
`CONFIG.authentication.offlineUUID`（为空则随机）+ `CONFIG.authentication.username` 构造 profile，
而且**不发任何网络请求**。所以插件在 `onLoad()` 里把这两项写成外部服务器的账号值即可，
登录时会直接采用。

插件启动时（`applyStartupIdentity`）写入的是配置里的角色名和一个由名字推导的
稳定离线 UUID（`md5("OfflinePlayer:" + name)`，与原版离线模式一致）；
认证成功后（`applyIdentity`）再覆盖成认证服务器返回的真实 UUID。

> 注意：真正连上目标服后，`CLoginFinishedHandler.java:17` 会用**目标服返回的档案**覆盖
> `CACHE.getProfileCache()`，所以最终显示的是目标服认定你的那个身份。写 `offlineUUID`
> 是为了保证登录完成前的一致性，不是外观的决定因素。

---

## 4. 关键决策

### 4.1 做插件，不改核心

| | **插件（选定）** | 改核心 |
|---|---|---|
| 上游文件改动 | **0** | 3~4 |
| merge 冲突 | **0** | 持续 |
| 升级方式 | 什么都不用做 | 重新 rebase + 重新发布 artifact |

`Authenticator` 是认证相关里最活跃的文件（55 次提交，最近 2026-08）。
把改动放在稳定的地方（codec 链 / `CHelloHandler`，15 次提交、2025-04 后没动过），
把活跃的地方留给上游。

### 4.2 泛化到 Yggdrasil，而不是写死 Drasl

Drasl、Blessing Skin、LittleSkin、Elysium 走的是**同一套** Yggdrasil / authlib-injector 接口。
把 base URL 和账号做成配置项，成本几乎为零，换服务端时不用重写。

> 不叫 `ZenithProxyYggdrasil` 的原因：ZenithProxy 内置认证**本身就是** Yggdrasil/Mojang 协议，
> 用协议名无法区分「内置」和「新增」。真正的差异点是**认证源在外部**。

### 4.3 模块恒为启用，不接配置开关

codec 是在 `Module#enable()` 里注册的（`Module.java:76-81`），而 `registerModule` 会立刻
`syncEnabledFromConfig()` → `enabledSetting()`。

**模块一旦被禁用，codec 就不会注册，外置登录会"静默消失"**，现象是登录时被 `AUTH_REQUIRED`
断开——和账号密码错误长得完全不一样，极难排查。

所以 `ExternalAuthModule.enabledSetting()` 直接 `return true`，开关只放在配置字段里供逻辑判断，
不参与模块启停。

### 4.4 服务端侧（控制者外置）：评估结论是不做

> **决策（2026-10-31）：不做。** 控制者继续使用 Mojang 正版账号登录代理，
> 插件不注册任何 mixin，核心保持零 diff。下面保留评估过程，供未来需求变化时参考。

给 `SessionServerApi` 加「按方向路由的 baseUrl」看起来只是 30 行，但它有一个隐藏成本：

> 插件模板依赖的是**已发布**的 `com.zenith:ZenithProxy:<mc>-SNAPSHOT`。
> 你改了核心，已发布的 artifact 里没有新方法，**插件对着它编译不过**。

必须 `publishToMavenLocal` 或自建仓库发布一份改过的核心。后果是**每次上游升级都要重新发布核心 artifact**，
插件才能编译——把「插件跟上游走」变成了「一整套自定义构建管线」。

而 mixin 失败并不静默：`ProxyLaunchWrapper.java:53-55` 设了 `FailStrategy.THROW`，
失败时 `SharedApplicationClassLoader.disableTransformers()` 会发 Discord embed，
标题就是 **"Plugin Mixin Failure"**，并禁用插件。

**所以：核心零 diff + 插件 mixin > 核心补丁。**

### 4.5 服务端侧回退必须按状态码判断，不能按「查不到」

⚠️ 这是唯一一个会变成安全问题的细节。

`SessionServerApi.hasJoined()` 对**任何**失败都返回 `Optional.empty()`：

```java
if (response.statusCode() != 200) { ... return Optional.empty(); }  // :73-80  含 5xx / 429
} catch (Exception e) { ... return Optional.empty(); }              // :82-85  含超时
```

「Mojang 挂了 / 被限流」和「查无此人」在代码里是同一个值。

如果按「Mojang 查不到就去问外部服务器」实现回退，那么 **Mojang 一抖动，所有人都会回退到外部服务器**——
这时在外部服务器注册了同名账号的人，就能顶替正版玩家。

正确做法：**只有在服务端明确表示「没有这个会话」时才回退**——Mojang 返回 204，
Drasl 的 `hasJoined` 失配返回 403，部分实现用 404；因此安全状态白名单是 **204 / 403 / 404**。
超时 / 5xx / 429 一律直接拒绝，不回退。

代码里专门有 `body.startsWith("<!DOCTYPE html>")` 判限流的分支（`:48`、`:74`），
说明 Mojang 限流是常态而非理论风险。

**补充（2026-10-31 实测）**：Mojang `hasJoined` 对「没有该会话」返回的是 **204 No Content**，
不是 404。如果将来实现回退，安全状态白名单应是 **204 / 403 / 404**；
5xx / 429 / 超时一律不回退。当前版本不走服务端侧，此条仅作记录。

---

### 4.6 token 落盘：只做缓存，不替代密码

`persistToken=true` 时，认证成功/refresh 成功会把 token 写入
`config/external-auth/token.json`（尽量 0600、原子写入）。

- 启动时先尝试恢复；API 地址、认证用户名、显式 `clientToken` 任一不匹配就丢弃
- 恢复成功后仍需要配置完整（尤其是密码）才能启用插件：token 只省掉 authenticate，
  一旦 join 被拒还是要 refresh / 重新认证
- token 是明文 bearer credential，因此提供 `persistToken=false` 和 `extauth reset` 两个出口
- 损坏 / 版本不支持 / 缺字段的文件会被删掉并重新认证，不会阻止启动

### 4.7 认证代理：复用 `client.connectionProxy`

`useConnectionProxy=true` 且 `config.json` 里 `client.connectionProxy.enabled=true` 时，
认证请求走同一套代理。实现分两条执行器：

| 代理类型 | lenni executor | 说明 |
|---|---|---|
| 直连 | `HTTP_CLIENT`（默认） | JDK 11 `HttpClient` |
| HTTP | `HTTP_CLIENT` | 支持代理用户名密码、HTTPS CONNECT |
| SOCKS4 / SOCKS5 | `URL_CONNECTION` | JDK `HttpClient` **不支持** SOCKS，必须换执行器 |

已知限制：JDK 的 SOCKS 传输没有接入代理用户名密码，因此 **SOCKS 代理不支持认证**；
需要认证请用 HTTP 代理。代理开关只影响认证请求，不影响 bot → 目标服的连接。

---

### 4.8 环境变量覆盖层：Docker 友好

`ZP_EXT_AUTH_*` 与 JSON 字段一一对应（见 `ExternalAuthEnv`）。设计要点：

- 只生成**有效配置快照**，不修改 `PluginManager` 持有的原始配置，也不会把环境变量写回 JSON
- 非空环境变量优先；空值忽略；非法布尔 / 整数打 warning 后回退 JSON
- 启动和 `extauth reload` 时重建快照；环境变量本身需要重启进程才能改变
- `extauth status` 的 `Env Overrides` 显示哪些变量生效（只显示名字，不显示密码）

---

## 5. 实施计划

| 步骤 | 内容 | 状态 |
|---|---|---|
| 0 | 确认目标服是 online-mode + authlib-injector，还是 offline-mode | 部署侧确认 |
| 1 | curl 打通外部认证三条链路（见 [yggdrasil.md](yggdrasil.md)） | 可选：`extauth test` 已覆盖 |
| 2 | **spike**：插件能加载 + 打出捕获的 hello 包 | ✅ 0.1.0 |
| 3 | Yggdrasil 客户端：authenticate + token 缓存 | ✅ 0.2.0 |
| 4 | HelloHandler 接管认证 + codec 短路 | ✅ 0.2.0 |
| 5 | 错误提示、失败分类、重连行为 | ✅ 0.2.0（`extauth status` + 单元测试覆盖协议层） |
| 6 | 白名单按 UUID 加 | 文档已写（§6.4），属于部署操作 |
| 7 | 真实 Drasl + 真实目标服联调 | ✅ 0.2.0（Drasl 4.0.1 + 1.21.4 online-mode，登录后 `Online`） |
| 8 | 控制者外置登录（服务端侧） | ❌ 明确不做（2026-10-31 决定） |
| 9 | 配置热重载 + 认证/join 延迟观测 | ✅ 0.3.0 |
| 10 | token 落盘（重启跳过 authenticate） | ✅ 0.4.0 |
| 11 | 认证请求走 `client.connectionProxy`（SOCKS5 / SOCKS4 / HTTP） | ✅ 0.4.0 |
| 12 | 纯环境变量配置 + 使用文档 + 初始配置模板 | ✅ 0.5.0 |
| 13 | 26.3.0 通道迁移（编译/加载/codec 注册） | ✅ 0.6.0 |

> 0.6.0 起支持 MC 26.3.0；0.5.0 的“bot 侧功能完成”结论继续有效，没有必须做的待办。

> 步骤 0 最关键：如果目标服是 **offline-mode**，`accountType=OFFLINE` + 填个名字就能直接进，
> 本插件完全不需要。

---

## 6. 已知风险

### 6.1 重连（最容易漏）

ZenithProxy 的 `AutoReconnect` 会让 bot 反复重连，而**每次重连都会走一遍 hello**：

- AES secret 每次新生成 → `serverId` hash 每次都不同 → **每次重连都必须重新 join**
- 所以不能「启动时 join 一次就完事」，必须挂在每次 hello 上
- token 要在启动时认证一次并缓存，只在被拒（403）时才 refresh
- join 失败必须区分「token 问题」和「外部服务器不可达」，否则现象是「每次重连都失败」，
  和普通网络断线混在一起无法定位

**0.2.0 的实现**：`AuthSessionManager` 负责以上全部；`join` 只对 401/403 走
「refresh → 失败则完整认证 → 重试一次」，超时 / 5xx 直接抛错，并在日志和
`extauth status` 的 `Last Error` 里保留原因。

### 6.2 token 过期

Drasl 默认 `TokenExpireSec = 0`，token 到 2038 年才过期。
但如果目标部署改了 `TokenStaleSec`，`join` 走 `StalePolicyDeny`，被判 stale 会直接 403。
**0.2.0 已实现 refresh**：配置项 `autoRefreshToken`（默认开）。refresh 失败会回退到完整认证；
完整认证也失败时才真正断开，并把原因写进日志和 `extauth status` 的 `Last Error`。
关掉这个开关则 403 直接失败（需要手动 `extauth refresh`）。

### 6.3 认证耗时 vs 目标服登录超时

`join` + 认证都发生在目标服的登录超时窗口内（原版约 30 秒）。正常路径只有一次
`join`（token 已预热），失败路径最坏是 authenticate → join 403 → refresh → join，约 2~3 次请求。
如果 `httpTimeoutSeconds` 设得很大且认证服务器很慢，目标服可能先踢人（现象是连接被关闭，
而日志里仍是认证请求进行中）。**联调时先看 `extauth test` 是否秒回**，再排查代理侧。

### 6.4 白名单

- **目标服**的白名单（如果开启了）：bot 的外部账号必须按 UUID 加。
  `PlayerList.add(username)` 会走 `getProfileFromUsername` → `MojangApi` → `CraftheadApi`
  → `MCCompanionApi`（`PlayerListsManager.java:111-114`），三级都查不到外部账号；
  更糟的是**若有同名 Mojang 账号，会写入错误 UUID**，之后永远连不上
- **代理**自己的白名单只处理控制者。控制者是正版账号，用 `whitelist add <名字>` 即可，Mojang 查得到
- bot 自己的外部账号**不需要**进代理白名单——白名单管的是「谁能连进代理」，bot 是代理自己的客户端

### 6.5 OFFLINE 的副作用

- 跳过自动加白名单（`Proxy.java:641` 的条件里有 `!= OFFLINE`）
- 没有 player certificates → 聊天无签名，目标服须 `enforce-secure-profile=false`（真实服验证时确实是这个分支）
- 控制者客户端可能看到默认皮肤（正版客户端验不了外部服务器的纹理签名）
- 登录时会打一条 `Failed to get profile and skin for uuid: … Status code: 204`：
  ZenithProxy 拿 bot 的 UUID 去问 **Mojang** 要皮肤（server icon / Discord 头像），外部 UUID 当然查不到。
  不影响登录；设 `server.updateServerIcon=false` 可消除这条错误。
- 一条 "Offline accounts will not receive user support" 噪音日志

### 6.6 不要给客户端装 authlib-injector

外部认证发生在 ZenithProxy 内部，与你的客户端无关。
装了反而会让客户端去查外部服务器，而代理问的是 Mojang → 登不进。
控制者用正常的正版客户端即可，不需要装 authlib-injector。

### 6.7 凭据文件与代理

- `config/external-auth/token.json` 是**明文 bearer token**，权限应为 0600；
  插件会在权限过宽时告警。共享目录 / 备份 / 容器镜像里要注意别把它带出去
- `config/external-auth/config.json` 里的明文密码同理；推荐环境变量 `ZP_EXT_AUTH_PASSWORD`
- 认证代理只是**客户端出站**：代理挂掉时 authenticate / refresh / join 都会失败，
  表现为 `External auth failed: cannot reach …`；`extauth status` 会显示当前代理
- SOCKS 代理不支持用户名密码（见 §4.7），配了也会被忽略；需要认证请用 HTTP 代理
