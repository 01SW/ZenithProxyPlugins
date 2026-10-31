# ZenithProxyExternalAuth

为 [ZenithProxy](https://github.com/rfresh2/ZenithProxy) 提供**外置登录**能力的官方插件形态扩展。

> ZenithProxy plugin that lets the bot authenticate against an external Yggdrasil-compatible
> auth server (Drasl / Blessing Skin / LittleSkin / 任何实现了 authlib-injector 规范的服务器)
> instead of Microsoft / Mojang.

---

## 状态

**0.1.0 — 脚手架阶段。**

已完成：

- ✅ 插件可在 ZenithProxy 上加载，注册配置 / 模块 / 命令
- ✅ 注册 LOGIN 阶段的 client codec，捕获 `ClientboundHelloPacket` 并以**探针**形式记录
- ✅ 探针原样放行数据包，**不改变任何行为**（装上跟没装一样，可安全试用）
- ✅ `extauth status` 命令

未完成：

- ⬜ 向外部认证服务器换取 accessToken
- ⬜ 接管 hello 包，向外部认证服务器 `join`，短路内置 Mojang 流程
- ⬜ token 缓存与失败重试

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
ZenithProxyExternalAuth 0.1.0 loading (MC 1.21.4)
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
  "logLoginPackets": true
}
```

| 字段 | 说明 |
|---|---|
| `enabled` | 总开关 |
| `apiBaseUrl` | authlib-injector 兼容的 API 根，**不含** `/authserver` 或 `/sessionserver` |
| `username` | 角色名。多角色账户必须填**角色名**，不是账户用户名 |
| `password` | 建议留空，改用环境变量 `ZP_EXT_AUTH_PASSWORD` |
| `clientToken` | 可留空 |
| `httpTimeoutSeconds` | join 在登录关键路径上，不宜过长 |
| `logLoginPackets` | 联调用，打印捕获到的 hello 包 |

> 明文密码会落在 `plugins/config/external-auth.json`。请 `chmod 600`，并确保不要提交到仓库。

---

## 命令

| 命令 | 说明 |
|---|---|
| `extauth status` | 显示启用状态、配置完整性、API 地址 |

---

## 构建

```bash
./gradlew build          # jar 在 build/libs/
./gradlew run            # 带插件跑一个本地 ZenithProxy（生成 run/ 目录）
```

要求 JDK 25 工具链（`javaReleaseVersion = 21`，产物兼容 21+）。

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
