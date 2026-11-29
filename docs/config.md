# 配置与开关约定

本仓库所有插件共用一套配置规则，目标是：

- 所有配置集中在仓库/运行目录的 `config/` 下，**一个插件一个文件夹**；
- 每个插件独立开关，改文件立即生效；
- 运行期可以像 ZenithProxy 内置模块一样用命令修改，也可以直接编辑 JSON；
- 密码、token 不进入 git。

---

## 1. 路径

```text
config/
├── README.md
├── external-auth/
│   ├── config.example.json      # 入库：模板
│   ├── config.json              # 不入库：运行时配置（含密码）
│   └── token.json               # 不入库：token 缓存（0600）
└── <plugin-id>/
    └── config.json
```

- 根目录默认是 `<工作目录>/config`，与 ZenithProxy 的 `config.json` 同级；
- 可用 `ZP_PLUGIN_CONFIG_DIR` 覆盖根目录（容器、测试）；
- 目录名必须等于插件 `@Plugin(id=...)`；
- 插件首次启动时自动创建目录和默认 `config.json`；
- 旧路径迁移：external-auth 首次加载时若发现
  `plugins/config/external-auth.json` / `plugins/config/external-auth-token.json`，
  会**复制**到新位置（旧文件保留，便于回滚），之后只读写新位置。

## 2. `enabled` 开关

每个插件 `config.json` 顶层都有：

```json
{ "enabled": true }
```

语义（以 external-auth 为例）：

| 值 | 行为 |
|---|---|
| `true` + 配置完整 | 插件接管对应功能 |
| `true` + 配置不完整 | 插件加载但不接管，日志/`status` 给出缺什么 |
| `false` | 插件加载但完全不介入；external-auth 会把登录交回 ZenithProxy 内置流程 |

实现方式不是卸载插件（ZenithProxy 没有这个 API），而是：

- 模块/命令常驻；
- 每个实际动作前检查 `enabled`；
- external-auth 的 codec 常驻，hello 包检查 `enabled` 后决定接管还是 passthrough。

> 运行时 `off` 只影响**之后**的登录；当前已建立的连接不会断。
> external-auth 会在关闭时把 `config.json` 里的 `authentication` 恢复成插件接管前的快照
> （accountType / username / offlineUUID），下次重连就走内置认证。

## 3. 热重载

插件对 `config/<id>/` 注册 `java.nio.file.WatchService`：

- 监听到 `config.json` 的 `CREATE` / `MODIFY`（含编辑器「临时文件 + rename」）；
- 去抖 200 ms 后读取；
- 内容与插件自己刚写入的字节相同 → 忽略（避免自己触发自己）；
- JSON 非法 / 配置不可用 → 记 warning，**保留当前配置**；
- 合法 → 逐字段覆盖到插件持有的实例，按需失效 token、重新认证、重设身份。

延迟通常在 0.2–0.5 秒。命令 `extauth reload` 仍然可用，效果相同。

## 4. 命令

| 插件 | 命令 | 说明 |
|---|---|---|
| external-auth | `extauth status` | 当前开关、配置、token、认证/join 统计 |
| | `extauth on` / `extauth off` | 运行期开关，立即保存到 JSON |
| | `extauth reload` | 手动重读 JSON |
| | `extauth test` / `refresh` / `reset` | 认证诊断 |
| raid-support | `raidSupport status` | 死亡回位/补给状态、药水数量、raid 状态、冷却 |
| | `raidSupport on` / `raidSupport off` | 运行期开关，立即保存到 JSON |
| | `raidSupport reload` | 手动重读 JSON |
| | `raidSupport now` | 强制下一次 tick 尝试补给 |
| food-restock | `foodRestock status` | 食物数量、饥饿值、状态、冷却、任务锁 |
| | `foodRestock on` / `foodRestock off` | 运行期开关，立即保存到 JSON |
| | `foodRestock reload` | 手动重读 JSON |
| | `foodRestock now` | 强制下一次 tick 尝试补食物 |

命令修改后立即 `save()`，不依赖 ZenithProxy 退出时统一保存
（`registerConfig` 的保存机制不覆盖插件自管配置）。

## 5. 环境变量

外置登录支持 `ZP_EXT_AUTH_*`（见 [external-auth/docs/usage.md](../plugins-src/external-auth/docs/usage.md)）：

- 优先级：非空环境变量 > JSON；
- 环境变量**不会**写回 JSON；
- `extauth on/off` 改的是 JSON 的 `enabled`，如果设置了 `ZP_EXT_AUTH_ENABLED`，
  有效值仍以环境变量为准，`status` 会列出 env overrides。

## 6. 安全

- `config.json` 可能含明文密码，`save()` 会尽量设 `0600`；
- `token.json` 是明文 bearer token，`0600`；
- 根 `.gitignore` 已排除 `config/*/config.json`、`config/*/token.json`；
- 只把 `config.example.json` 入库；
- 日志不会打印密码或 token，只打印「来源」（config / env）。

## 7. 给新插件的实现清单

1. 用 `PluginPaths.configFile(pluginId)` 定位文件；
2. 用 `JsonConfigFile<T>`（`shared/`）做 `loadOrCreate` / `save` / `watch`；
3. 配置类顶层放 `public boolean enabled = true;`；
4. `watch` 回调里先校验，再 `copyInto` 到稳定实例；
5. 提供 `<命令> on|off|reload|status`；
6. 在 `config/<plugin-id>/` 放 `config.example.json`；
7. 在 README 的插件表里登记。
