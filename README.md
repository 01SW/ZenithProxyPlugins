# ZenithProxyPlugins

[ZenithProxy](https://github.com/rfresh2/ZenithProxy) 的个人插件集。
单仓库维护，**每个插件是一个独立的 Gradle 工程**，可以单独构建、单独发版、单独部署。

当前目标运行时：

| 项 | 值 |
|---|---|
| ZenithProxy | 3.8.2（`java` 通道） |
| Minecraft | 26.3.0 |
| Java | 25 |
| Gradle | 各插件自带 wrapper（9.8.2） |

> 只支持 `java` 通道。native `linux` 版本不能加载外部插件。

---

## 插件列表

| 插件 | 版本 | 说明 | 配置 / 命令 |
|---|---|---|---|
| [external-auth](plugins-src/external-auth/) | 0.7.0 | 外置登录：用 Drasl / authlib-injector 账号完成 bot 的 `authenticate` + `join`，替代 Mojang 登录 | `config/external-auth/config.json`；`extauth status\|on\|off\|reload\|test\|refresh\|reset` |
| [raid-support](plugins-src/raid-support/) | 0.1.0 | 袭击农场：死亡回位捡装备 + 不祥之瓶补给 | `config/raid-support/config.json`；`raidSupport status\|now\|on\|off\|reload` |
| [food-restock](plugins-src/food-restock/) | 0.1.0 | 食物补给：背包食物不足时从指定箱子取一组食物 | `config/food-restock/config.json`；`foodRestock status\|now\|on\|off\|reload` |

---

## 目录结构

```text
ZenithProxyPlugins/
├── README.md
├── plugins-src/                # 插件源码：一个插件一个子目录
│   ├── external-auth/          # 外置登录（独立 Gradle 工程 + 自带 gradlew）
│   │   ├── build.gradle.kts
│   │   ├── gradle.properties   # plugin_id / plugin_version / mc
│   │   └── src/main/java/...
│   ├── raid-support/           # 袭击农场
│   │   ├── build.gradle.kts
│   │   ├── gradle.properties
│   │   └── src/main/java/...
│   └── food-restock/           # 食物补给
│       ├── build.gradle.kts
│       ├── gradle.properties
│       └── src/main/java/...
├── shared/                     # 多个插件共用的少量源码（编译进各插件 jar）
│   └── src/main/java/ltd/ws01/zenithproxy/suite/...
├── config/                     # 统一配置根目录：一个插件一个子目录
│   ├── README.md
│   ├── external-auth/
│   │   └── config.example.json
│   ├── raid-support/
│   │   └── config.example.json
│   └── food-restock/
│       └── config.example.json
├── plugins/                    # 运行时插件 jar（ZenithProxy 固定读取，git 忽略）
├── scripts/
│   ├── build-all.sh
│   └── install.sh
└── docs/
    ├── plugin-loading.md       # ZenithProxy 插件加载/配置/热重载机制（含源码依据）
    ├── config.md               # 本仓库的配置与开关约定
    ├── repo-layout.md          # 为什么这样分目录、怎么加新插件
    └── raid-farm.md            # 袭击农场方案（已实现为 raid-support）
```

> **为什么插件源码在 `plugins-src/` 而不是根目录？**
> 根目录只放仓库级设施（`shared/`、`config/`、`docs/`、`scripts/` 等），
> 新增插件只会在 `plugins-src/` 下多一个目录，不会让根目录膨胀。
> `plugins/` 是 ZenithProxy 写死的**运行时** jar 目录，和源码严格分开。

---

## 构建

```bash
# 全部插件
scripts/build-all.sh

# 单个插件
cd plugins-src/external-auth && ./gradlew build
```

产物：

```text
plugins-src/external-auth/build/libs/ZenithProxyExternalAuth-0.7.0.jar
```

构建脚本默认把 Gradle 缓存放在仓库内 `.gradle-home/`（已被 git 忽略），
避免污染 `~/.gradle`，也方便在只读家目录 / CI 里构建。

### 测试

```bash
cd plugins-src/external-auth && ./gradlew test
```

单元测试不联网、不启动代理进程。

---

## 部署

ZenithProxy 的工作目录布局（`config/` 与 `plugins/` 都相对于**启动时的工作目录**）：

```text
<ZenithProxy 工作目录>/
├── config.json                    # ZenithProxy 本体配置
├── launch_config.json
├── plugins/
│   ├── ZenithProxyExternalAuth-0.7.0.jar
│   ├── RaidSupport-0.1.0.jar
│   └── FoodRestock-0.1.0.jar
└── config/
    ├── external-auth/
    │   ├── config.json            # 插件配置（含密码，勿提交）
    │   └── token.json             # 可选 token 缓存（0600）
    ├── raid-support/config.json
    └── food-restock/config.json
```

本地运行环境已经就绪（`ZenithProxy.jar` + 三个插件 jar + 生成的配置文件），
首次配置见 [SETUP.md](SETUP.md)，启动：

```bash
./run.sh
```

### Docker

镜像包含 ZenithProxy + 三个插件，推荐用 Docker 部署：

```bash
cp .env.example .env
# 编辑 .env：目标服、外置认证、药水箱/食物箱坐标
docker compose up -d --build
docker compose logs -f
```

镜像名：`ws01/zenithproxy-suite:26.3`。完整变量、volume、attach 与升级方式见
[DOCKER.md](DOCKER.md)。

安装到其他工作目录：

```bash
scripts/install.sh /path/to/zenithproxy-workdir
# 等价于：
cp plugins-src/*/build/libs/*.jar /path/to/zenithproxy-workdir/plugins/
```

首次启动会生成空的 `config/external-auth/config.json`，填入
`apiBaseUrl` / `username` / `password`（或使用环境变量）后**保存即可**（0.2–0.5 秒自动热重载），
也可以执行 `extauth reload` 或重启。详见 [external-auth/docs/usage.md](plugins-src/external-auth/docs/usage.md)。

---

## 配置与开关

- **一个插件一个文件夹**：`config/<plugin-id>/config.json`；
- **每个插件都有 `enabled`**：`true` / `false`，改文件即生效；
- **热重载**：插件监听自己的配置文件，保存后自动重载；非法配置会被拒绝，保留上一份可用值；
- **命令**：每个插件提供自己的开关命令，例如 `extauth on` / `extauth off`；
- **环境变量优先**：非空 `ZP_EXT_AUTH_*` 覆盖 JSON 值（不写回文件）。

完整的路径规则、生效时机、安全约定见 [docs/config.md](docs/config.md)。

---

## 重要限制（调研结论）

这些是 ZenithProxy 本身的硬约束，不是本仓库的选择：

1. **插件目录不可配置**：`PluginManager.PLUGINS_PATH = Path.of("plugins")`，只扫描本层 jar，
   不递归。放在 `plugins/foo/bar.jar` 不会被发现。
2. **插件配置目录不可配置**：`registerConfig()` 固定写到 `plugins/config/<name>.json`，
   自定义 `ConfigSerializer` 只能换格式，不能换目录。
3. **没有「按插件」的开关**：只有全局 `plugins.enabled`（改完要重启）。
   按插件的开关必须由插件自己在运行时实现。
4. **配置没有文件监听**：ZenithProxy 本体和 `registerConfig` 都是启动时读一次；
   运行期通过命令改的是内存值，退出时统一保存。直接编辑 JSON 不会自动生效，
   除非插件自己实现重载（本仓库的插件会实现）。

源码位置、行号和完整推导见 [docs/plugin-loading.md](docs/plugin-loading.md)。

---

## 新增插件

1. 在 `plugins-src/<plugin-id>/` 下新建目录，复制一个现有插件的 wrapper 与 `build.gradle.kts`；
2. `gradle.properties` 改 `plugin_name` / `plugin_id` / `plugin_version`；
3. 在 `config/<plugin-id>/` 放 `config.example.json`；
4. 用 `shared/` 里的配置工具读写 `config/<plugin-id>/config.json`，实现 `enabled` 与热重载；
5. `scripts/build-all.sh` 会自动发现新目录。

详细步骤与取舍见 [docs/repo-layout.md](docs/repo-layout.md)。

---

## 文档

- [docs/plugin-loading.md](docs/plugin-loading.md) — 插件发现、类加载、配置路径、运行时开关的源码级结论
- [docs/config.md](docs/config.md) — 配置目录、热重载、开关语义
- [docs/task-coordination.md](docs/task-coordination.md) — 多插件容器/寻路优先级、抢占与恢复
- [docs/repo-layout.md](docs/repo-layout.md) — 仓库结构与构建方式
- [docs/raid-farm.md](docs/raid-farm.md) — 袭击农场落地方案（已实现为 `raid-support`）
- [external-auth/README.md](plugins-src/external-auth/README.md) — 外置登录插件说明
- [raid-support/README.md](plugins-src/raid-support/README.md) — 袭击农场插件说明
- [food-restock/README.md](plugins-src/food-restock/README.md) — 食物补给插件说明
