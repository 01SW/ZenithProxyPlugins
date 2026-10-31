# Docker 镜像使用指南（普通用户）

本文面向**拿到镜像后只想运行**的人。你不需要源码、不需要安装 Java/Gradle，也不需要
自己往 `plugins/` 放 jar。

镜像里已经包含：

- **ZenithProxy 3.8.0**（`java` 通道，对应 Minecraft **26.3.0**）
- **ZenithProxyExternalAuth 0.6.0**（外置登录插件）

---

## 1. 先理解两个地址

这是最容易搞混的地方：

| 谁连谁 | 地址 |
|---|---|
| 你的 Minecraft 客户端 → 代理 | `服务器IP:25565`（下面的 `-p` 映射） |
| 代理/bot → 目标 Minecraft 服务器 | `MC_SERVER_ADDRESS:MC_SERVER_PORT` |

- `MC_SERVER_ADDRESS` 是 **bot 要连的目标服**，不是代理自己的地址。
- 你自己进代理仍然用 **Mojang 正版账号**；这个插件只负责 bot 登录目标服。
- 如果你没有正版账号，也可以不连代理，直接用 Discord 或容器终端控制 bot。

---

## 2. 准备镜像

如果你拿到的是 `.tar` 文件：

```bash
docker load -i ws01-zenithproxy-external-auth-3.8.0-0.6.0.tar
```

如果镜像在镜像仓库：

```bash
docker pull ws01/zenithproxy-external-auth:26.3
```

确认镜像存在：

```bash
docker images | grep zenithproxy
```

> 下面命令里的镜像名统一是 `ws01/zenithproxy-external-auth:26.3`。

---

## 3. 填写参数

新建一个 `zenithproxy.env` 文件，把下面内容改成你的：

```dotenv
# bot 要连的目标服
MC_SERVER_ADDRESS=10.0.0.13
MC_SERVER_PORT=25565
MC_AUTO_CONNECT=true

# 外置认证服务器 / 账号
ZP_EXT_AUTH_API_URL=https://login.example.com/authlib-injector
ZP_EXT_AUTH_USERNAME=Alice
ZP_EXT_AUTH_PASSWORD=你的密码
ZP_EXT_AUTH_PERSIST_TOKEN=true

# Discord 可选：要用就三个都填，不用就整段留空
# ZENITH_DISCORD_TOKEN=
# ZENITH_DISCORD_CHANNEL_ID=
# ZENITH_DISCORD_ROLE_ID=
```

```bash
chmod 600 zenithproxy.env
```

### 参数说明

| 参数 | 必填 | 默认 | 说明 |
|---|---|---|---|
| `MC_SERVER_ADDRESS` | 是 | — | bot 要连的目标服地址 |
| `MC_SERVER_PORT` | 否 | `25565` | 目标服端口 |
| `MC_AUTO_CONNECT` | 否 | `false` | `true` = 启动后自动连目标服 |
| `ZP_EXT_AUTH_API_URL` | 是 | — | authlib-injector 根地址，**不要**带 `/authserver` 或 `/sessionserver` |
| `ZP_EXT_AUTH_USERNAME` | 是 | — | **角色名**，不是账户登录名（多角色账户尤其注意） |
| `ZP_EXT_AUTH_PASSWORD` | 是 | — | 密码；只放在这个文件里，不要发出去 |
| `ZP_EXT_AUTH_PERSIST_TOKEN` | 否 | `true` | 保存 token，重建容器不用重新认证 |
| `ZP_EXT_AUTH_LOG_LOGIN_PACKETS` | 否 | `true` | 稳定后可以设 `false` 少打日志 |
| `ZENITH_DISCORD_TOKEN` | 否 | — | Discord bot token；不用 Discord 就留空 |
| `ZENITH_DISCORD_CHANNEL_ID` | 否 | — | Discord 频道 ID，要和 token 一起填 |
| `ZENITH_DISCORD_ROLE_ID` | 否 | — | Discord 角色 ID，要和 token 一起填 |

`ZP_EXT_AUTH_API_URL` 一般问目标服管理员，或者看服务端 `authlib-injector` 的启动参数；
它通常以 `/authlib-injector` 结尾。

> 目标服需要是 **online-mode + authlib-injector**（Drasl / Blessing Skin / LittleSkin 等）。
> 如果目标服是 **offline-mode**，不需要这个插件，插件会原样放行。

> 不用 Discord 时，三个 `ZENITH_DISCORD_*` 都留空即可，镜像会自动以无头模式运行。

---

## 4. 启动容器

用 `docker run`：

```bash
docker run -d -it \
  --name zenithproxy \
  --restart unless-stopped \
  -p 25565:25565 \
  -v zenithproxy-data:/opt/ZenithProxy \
  --env-file zenithproxy.env \
  ws01/zenithproxy-external-auth:26.3
```

参数解释：

| 参数 | 作用 |
|---|---|
| `-d` | 后台运行 |
| `-it` | 保留终端，之后可以 `docker attach` 执行 `extauth status` 等命令 |
| `--name zenithproxy` | 给容器起个名字，方便 logs/attach/stop |
| `--restart unless-stopped` | 异常退出自动重启，手动 stop 后不重启 |
| `-p 25565:25565` | 把代理的 25565 映射到宿主 25565；玩家连宿主这个端口 |
| `-v zenithproxy-data:/opt/ZenithProxy` | 配置、日志、token 持久化；**不要删这个 volume** |
| `--env-file zenithproxy.env` | 读取上面填的参数 |

如果宿主 25565 已被占用，改成：

```bash
-p 25566:25565
```

玩家就连 `服务器IP:25566`。

---

## 5. 确认是否启动成功

```bash
docker ps
docker logs -f zenithproxy
```

正常日志里应有：

```text
[Plugin.external-auth] ZenithProxyExternalAuth 0.6.0 loading (MC 26.3.0)
[Module] ... client codec 'external-auth' registered ...
[Plugin.external-auth] external auth: api=https://... username=Alice ...
[Proxy] ZenithProxy started!
```

如果 `MC_AUTO_CONNECT=true`，再等一会应看到连接目标服 / 排队 / `Online` 的日志。
如果设了 `false`，进终端执行 `connect`。

---

## 6. 在容器里执行命令

```bash
docker attach zenithproxy
```

然后输入：

```text
extauth status
```

退出 attach 但**不停止**容器：

```text
Ctrl-p Ctrl-q
```

> 不要按 `Ctrl-C`，那会结束代理进程。

常用命令：

| 命令 | 作用 |
|---|---|
| `extauth status` | 看当前配置、token、登录统计 |
| `extauth test` | 立刻测试外置账号密码 |
| `extauth reload` | 重读插件 JSON 配置 |
| `extauth reset` | 清掉 token，下次重新认证 |

如果你启动时没加 `-it`，`attach` 无法输入命令。数据不会丢，删掉容器后用同样的
`-v zenithproxy-data:/opt/ZenithProxy` 加 `-it` 重新启动即可。

---

## 7. 用 Compose 启动（可选）

不想记长命令，可以把下面保存为 `compose.yaml`，和 `zenithproxy.env` 放在同一目录：

```yaml
services:
  zenithproxy:
    image: ws01/zenithproxy-external-auth:26.3
    container_name: zenithproxy
    ports:
      - "25565:25565"
    volumes:
      - zenithproxy-data:/opt/ZenithProxy
    env_file:
      - zenithproxy.env
    stdin_open: true
    tty: true
    restart: unless-stopped

volumes:
  zenithproxy-data:
    # 固定名字，和上面 docker run 的 -v zenithproxy-data 用同一个 volume
    name: zenithproxy-data
```

```bash
docker compose up -d
docker compose logs -f
docker compose attach zenithproxy
```

`stdin_open` 和 `tty` 是为了让 `docker compose attach` 能输入命令，别删。

---

## 8. 日常维护

```bash
# 停止 / 启动
docker stop zenithproxy
docker start zenithproxy

# 看日志
docker logs -f zenithproxy

# 删除容器（数据还在 zenithproxy-data）
docker rm -f zenithproxy
```

- **改参数**：编辑 `zenithproxy.env` 后，删除容器并用同样的 `-v` 重新 `docker run`
  （Compose 用户执行 `docker compose up -d --force-recreate`）。
- **清 token**：attach 后执行 `extauth reset`。
- **彻底重置**：`docker volume rm zenithproxy-data`，然后重新启动。配置、token、日志都会没。
- **升级镜像**：加载/拉取新镜像后，删除旧容器，用同样的 volume 重新启动。插件会自动
  更新；如果新镜像升级了 ZenithProxy 本体，建议先备份/重置 volume，或按镜像提供方
  的升级说明操作。

---

## 9. 常见问题

| 现象 | 处理 |
|---|---|
| `docker compose` 报没有设置 `ZP_EXT_AUTH_PASSWORD` | 没创建 `zenithproxy.env` 或没填密码 |
| 容器启动后马上退出 | `docker logs zenithproxy` 看原因；Discord 三个变量只填了一个也会退出 |
| 日志提示 `external auth is enabled but not usable yet` | `ZP_EXT_AUTH_API_URL` / 用户名 / 密码没填全 |
| `Invalid credentials` | 密码错，或用户名填了账户名而不是角色名 |
| `AUTH_REQUIRED` | 插件没加载或外置认证参数不完整 |
| `Failed to verify username` | 目标服验证不到角色；确认 `ZP_EXT_AUTH_USERNAME` 是角色名 |
| `cannot reach ...` | 容器访问不到认证服务器；检查网络/DNS/代理 |
| `port is already allocated` | 宿主 25565 被占用；把 `-p 25565:25565` 改成 `-p 25566:25565` |
| `extauth status` 提示没有交互终端 | 启动时没加 `-it`；删容器后加 `-it`，保留原 volume 重启 |
| 玩家连不上代理 | 检查 `-p` 映射、防火墙、代理是否 `Running` |
| 玩家能连但 bot 连不上目标服 | 检查 `MC_SERVER_ADDRESS` / `MC_SERVER_PORT`，以及目标服是否在线 |

---

## 10. 版本说明

- 镜像内代理：**ZenithProxy 3.8.0**，`java` 通道，Minecraft **26.3.0**。
- 插件：**ZenithProxyExternalAuth 0.6.0**，声明支持 MC **26.3.0**。
- 玩家客户端版本：代理自带 ViaVersion，启动日志通常显示支持 **1.7.2 ~ 26.3** 的客户端
  连代理。
- bot 连目标服：按 **26.3.0** 原生协议；目标服最好也是 26.3.0。
- 插件本身只会在 26.3.0 通道加载；换到其他 MC 通道需要重新编译镜像，不是改个环境变量
  就能完成。

> 已验证：镜像在 `3.8.0+java.26.3.0` 上能加载插件并注册 `external-auth` codec。
> 真实 26.3 目标服登录请在部署后用 `extauth status` 和日志确认。

更深入的构建、volume 实现、升级步骤见 [docker.md](docker.md)；认证细节见
[usage.md](usage.md)。
