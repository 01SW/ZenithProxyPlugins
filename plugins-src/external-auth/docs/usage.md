# 使用文档

本文是 ZenithProxyExternalAuth 的完整使用说明。设计/协议细节见
[design.md](design.md) 与 [yggdrasil.md](yggdrasil.md)。

---

## 1. 前置条件

| 条件 | 说明 |
|---|---|
| ZenithProxy **java 通道** | native `linux` 版本不能加载插件。用 `channel set java 26.3.0` 或 java 发布包 |
| MC 版本匹配 | 插件编译时声明 `mcVersions = {26.3.0}`；版本不一致会被跳过（日志 `incompatible MC version`） |
| 目标服使用 authlib-injector | 目标服是 online-mode + 外置认证服务器；**offline-mode 服不需要本插件** |
| 能访问认证服务器 | 除非通过代理（见 §7） |
| 一个角色 | 多角色 Drasl 账户必须用**角色名**登录 |

---

## 2. 安装

1. 下载本插件 jar，放到运行目录的 `plugins/` 下。
2. **第一次启动** ZenithProxy。插件会加载并生成：

```
config/external-auth/config.json
```

3. 此时配置还是空的，插件**不会**接管登录，日志会提示：

```
external auth is enabled but not usable yet: apiBaseUrl is empty.
The plugin will leave authentication to ZenithProxy until this is fixed.
```

4. 按 §3 填配置，**保存即可**（插件自动热重载）；也可以执行 `extauth reload` 或重启代理。

> 仓库内提供了初始配置模板：[examples/external-auth.json](../examples/external-auth.json)
>
> ```bash
> mkdir -p config/external-auth
> cp examples/external-auth.json config/external-auth/config.json
> ```

---

## 3. 快速开始

### 3.1 配置认证服务器

编辑 `config/external-auth/config.json`：

```json
{
  "enabled": true,
  "apiBaseUrl": "https://login.example.com/authlib-injector",
  "username": "Alice",
  "password": ""
}
```

- `password` 留空，改用环境变量 `ZP_EXT_AUTH_PASSWORD`（推荐）
- `apiBaseUrl` 是 authlib-injector 根地址，**不要**带 `/authserver` 或 `/sessionserver`
- 多角色账户的 `username` 填**角色名**

### 3.2 配置目标服务器

这部分属于 ZenithProxy 本身的配置，位于 `config.json`：

```json
"client": {
  "server": { "address": "10.0.0.13", "port": 25565 },
  "autoConnect": true
}
```

也可以不改 `autoConnect`，启动后在终端 / Discord 用 `connect` 命令登录。

### 3.3 启动

```bash
ZP_EXT_AUTH_PASSWORD='你的密码' ./start.sh   # 具体启动脚本以你的部署为准
```

或先启动、再执行：

```
extauth reload
```

### 3.4 确认成功

日志应依次出现：

```
external auth: api=https://login.example.com/authlib-injector username=Alice ...
external auth: authenticated as Alice (<uuid>) ...
[hello] shouldAuthenticate=true ... externalAuth=takeover
[Terminal] Online
```

也可以执行：

```
extauth status
```

查看配置、token、代理、join 延迟与最后一次错误。

---

## 4. 配置项

```json
{
  "enabled": true,
  "apiBaseUrl": "",
  "username": "",
  "password": "",
  "clientToken": "",
  "httpTimeoutSeconds": 10,
  "autoRefreshToken": true,
  "persistToken": true,
  "useConnectionProxy": false,
  "logLoginPackets": true
}
```

| 字段 | 默认 | 说明 |
|---|---|---|
| `enabled` | `true` | 总开关；关闭时插件完全不介入登录 |
| `apiBaseUrl` | `""` | authlib-injector 根地址（误填 `/authserver`、`/sessionserver` 或尾部 `/` 会自动纠正） |
| `username` | `""` | 角色名（多角色账户必须用角色名） |
| `password` | `""` | 密码；建议留空并用环境变量 |
| `clientToken` | `""` | 可留空；留空时由服务端生成，refresh 仍可用 |
| `httpTimeoutSeconds` | `10` | 单次认证 HTTP 超时（秒），必须 ≥ 1 |
| `autoRefreshToken` | `true` | join 被 401/403 拒绝时 refresh，失败再完整认证并重试一次 |
| `persistToken` | `true` | 把 accessToken 存到 `config/external-auth/token.json`（0600） |
| `useConnectionProxy` | `false` | 认证请求跟随 ZenithProxy 的 `client.connectionProxy`（见 §7） |
| `logLoginPackets` | `true` | 打印 `[hello] ...` 联调日志；稳定后可关 |

---

## 5. 环境变量（Docker 友好）

所有字段都可以用环境变量覆盖。**非空环境变量优先级高于 JSON**，且不会被写回 configuration 文件。

| 环境变量 | 对应字段 | 类型 / 示例 |
|---|---|---|
| `ZP_EXT_AUTH_ENABLED` | `enabled` | `true` / `false` |
| `ZP_EXT_AUTH_API_URL` | `apiBaseUrl` | `https://login.example.com/authlib-injector` |
| `ZP_EXT_AUTH_USERNAME` | `username` | `Alice` |
| `ZP_EXT_AUTH_PASSWORD` | `password` | 密码（建议用 secret 注入） |
| `ZP_EXT_AUTH_CLIENT_TOKEN` | `clientToken` | 可选 |
| `ZP_EXT_AUTH_HTTP_TIMEOUT_SECONDS` | `httpTimeoutSeconds` | `10` |
| `ZP_EXT_AUTH_AUTO_REFRESH_TOKEN` | `autoRefreshToken` | `true` / `false` |
| `ZP_EXT_AUTH_PERSIST_TOKEN` | `persistToken` | `true` / `false` |
| `ZP_EXT_AUTH_USE_CONNECTION_PROXY` | `useConnectionProxy` | `true` / `false` |
| `ZP_EXT_AUTH_LOG_LOGIN_PACKETS` | `logLoginPackets` | `true` / `false` |

规则：

- 空字符串 / 只有空白的环境变量视为**未设置**，继续使用 JSON 值
- 布尔值接受 `true/false`、`1/0`、`yes/no`、`on/off`（大小写不敏感）
- 非法的布尔值 / 超时值会被忽略，并打印一条 warning，继续使用 JSON 值
- 密码**不做 trim**（前后空格可能是有效字符）
- 启动日志会打印 `external auth: env overrides: ...`（只列变量名，不打印值）
- `extauth status` 的 `Env Overrides` 字段可以看到当前生效的环境变量
- 环境变量只在进程启动时读取；`extauth reload` 只重新读 JSON，改环境变量需要重启进程/容器
- 密码变量不做 trim；其余变量会去掉首尾空白
- **开发模式注意**：`./gradlew run` 的 JavaExec 任务不会把 shell 里的 `ZP_EXT_AUTH_*`
  透传给子进程（Gradle 任务环境）。要测试环境变量，请直接启动 ZenithProxy jar；
  Docker / 生产环境直接启动不受影响

### 纯环境变量示例

`config/external-auth/config.json` 保持默认/为空即可：

```bash
export ZP_EXT_AUTH_API_URL='https://login.example.com/authlib-injector'
export ZP_EXT_AUTH_USERNAME='Alice'
export ZP_EXT_AUTH_PASSWORD='********'
export ZP_EXT_AUTH_PERSIST_TOKEN='true'
./start.sh
```

---

## 6. token 缓存

`persistToken=true` 时，认证/refresh 成功后会写入：

```
config/external-auth/token.json
```

- 权限尽量设为 `0600`（POSIX）
- 启动时校验 `apiBaseUrl` / `username` / 显式 `clientToken`，匹配才恢复
- 恢复成功后**跳过 authenticate**，直接进入连接流程（仍会在每次连接时 join）
- token 被目标服 / 认证服务器拒绝：自动 refresh → 完整认证 → 重试一次
- 损坏 / 版本不支持 / 缺字段 / 配置不匹配：自动丢弃并重新认证
- 不需要时设 `persistToken=false`，或执行 `extauth reset`

> 文件里是**明文 bearer token**。共享目录、备份、容器镜像中注意不要泄露；
> Docker 场景请把 `config/external-auth/` 放在持久化 volume 中，并限制目录权限。

---

## 7. 走代理（可选）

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

- 两个开关都打开才生效；缺一个会直连，并在启动日志中说明原因
- 支持 `HTTP` / `SOCKS4` / `SOCKS5`
- **SOCKS 代理不支持用户名密码**（JDK 传输层限制），需要认证请用 HTTP 代理
- `client.connectionProxy` 本来也用于 bot 连目标服；开启后两条连接都会走代理
- `extauth status` 的 `Proxy` 字段显示当前设置

---

## 8. 命令

命令可在终端、Discord、游戏内执行（具体权限由 ZenithProxy 命令系统控制）。

| 命令 | 说明 |
|---|---|
| `extauth status` | 配置、token、代理、认证 / join 延迟、最后一次错误。不发网络请求 |
| `extauth test` | 强制重新认证，验证地址 / 账号 / 密码 |
| `extauth refresh` | refresh token，失败则完整重新认证 |
| `extauth on` / `off` | 运行期开关；立即写入 JSON。关闭时恢复接管前的认证身份 |
| `extauth reload` | 手动重读 `config/external-auth/config.json`（文件监听的兜底）；凭证变化时才丢弃旧 token |
| `extauth reset` | 丢弃内存 token 并删除 token 文件 |

---

## 9. Docker 部署

> **普通用户只需要运行镜像**：直接看
> **[docs/docker-user.md](docker-user.md)**（填参数、`docker run` / compose、排错）。
> 本节和 [docs/docker.md](docker.md) 面向构建/维护。

仓库自带 `Dockerfile` / `docker-compose.yml`，构建出的镜像**已经包含 ZenithProxy 本体和本插件**，
不需要手动下载代理或往 `plugins/` 放 jar。快速开始：

```bash
cp .env.example .env
# 编辑 .env：目标服、外置认证地址、角色名、密码
docker compose up -d --build
docker compose logs -f
```

默认使用 named volume 持久化 `/opt/ZenithProxy`（`config.json`、`plugins/`、token、日志），
`ZP_EXT_AUTH_*` 环境变量直接生效；目标服可以用 `MC_SERVER_ADDRESS` / `MC_SERVER_PORT` /
`MC_AUTO_CONNECT`（镜像会转成对应的 `ZENITH_CONFIG_*`），也可以直接写后者。

完整说明见 **[docs/docker.md](docker.md)**：

- 镜像内容与设计取舍（为什么保留官方 launcher、为什么默认关闭自动更新）
- bind mount / named volume / entrypoint 的补文件行为
- 升级插件与 ZenithProxy 本体、构建参数与多架构
- 容器场景的排错表

> 镜像固定 `java` 通道和一个 ZenithProxy 版本（默认 `3.8.0+java.26.3.0`）。
> 需要跟随上游更新时再设置 `ZP_AUTO_UPDATE=true`，并自行承担插件兼容性风险。

---

## 10. 故障排查

| 现象 | 原因 / 处理 |
|---|---|
| 日志 `external auth is enabled but not usable yet: ...` | 配置不完整。填 `apiBaseUrl` / `username` / 密码，或设置对应环境变量，然后 `extauth reload` 或重启 |
| `authenticate failed: HTTP 403 ... Invalid credentials` | 账号密码错；多角色账户用了账户名而不是角色名 |
| `authenticate succeeded but the server selected no profile (available profiles: ...)` | 用提示中的角色名作为 `username` |
| `cannot reach ...` / `timed out` | 认证服务器不可达；检查网络 / 代理设置 |
| `join rejected ... renewing token` | token 失效，插件会自动 refresh / 重新认证 |
| `HTTP 404 ... HTML page` | `apiBaseUrl` 填错（多写/少写 `/authlib-injector`） |
| `persisted token does not match current config, discarding` | API / 用户名 / clientToken 变了，旧 token 已丢弃，会重新认证 |
| `readable by other users; consider chmod 600` | token 文件权限过宽 |
| `Failed to get profile and skin ... Status code: 204` | 正常：ZenithProxy 去 Mojang 查 bot 皮肤，外部 UUID 查不到；不影响登录。可设 `server.updateServerIcon=false` |
| 登录后被目标服踢：`Failed to verify username` | 目标服 `hasJoined` 查不到。检查 `username` 是否角色名；插件会在 hello 中自动改写为认证档案名 |
| `AUTH_REQUIRED` 断开 | 插件未加载 / `enabled=false` / 配置不完整 / 用了 native 通道 |
| 插件没加载 / `incompatible MC version` | 不是 java 通道，或代理 MC 版本与插件 `mcVersions` 不匹配 |
| `useConnectionProxy=true but client.connectionProxy.enabled=false` | 两个代理开关都要打开 |
| 认证超时但 `curl` 正常 | 检查代理是否支持 HTTPS CONNECT；SOCKS 代理不支持账号密码 |

---

## 11. FAQ

**把 jar 放进 `plugins/` 就能自动登录吗？**
不能。第一次启动只生成空配置，必须填 `apiBaseUrl` / `username` / 密码（或设置环境变量），
保存即可（自动热重载），也可以 `extauth reload` 或重启。

**控制者（玩家）也能用外置账号登录代理吗？**
不能。本插件的范围是「代理 → 目标服」这一条链路。玩家登录代理仍走 Mojang `hasJoined`；
控制者继续用正版账号即可。详见 design.md §4.4。

**目标服是 offline-mode 还需要插件吗？**
不需要。offline-mode 不会下发 `shouldAuthenticate=true`，插件会原样放行。

**可以同时配置多个外置账号吗？**
一个插件实例对应一个 bot 身份。切换账号：修改 `username`/密码后保存（自动重载）或 `extauth reload`，
插件会丢弃旧 token 并重新认证。

**token 文件可以拷贝到别的机器吗？**
技术上可以，但它是明文 bearer token；不要这样做，重新认证一次更安全。

**密码可以只放在环境变量里吗？**
可以，`ZP_EXT_AUTH_PASSWORD` 优先级高于 JSON，且不会被写回配置文件。
