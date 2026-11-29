# AGENTS.md — ZenithProxyPlugins

> 本文件是给 AI / 自动化协作者的仓库级约定。**默认只改工作区，不自动 `git commit`、不 `git push`**；
> 只有用户明确要求时才提交。提交前必须完成构建、测试与敏感信息检查。
>
> 最后核对：2026-11-29。运行时基线：**ZenithProxy 3.8.2（`java` 通道）+ Minecraft 26.3.0**。

---

## 1. 项目身份

ZenithProxyPlugins 是 [ZenithProxy](https://github.com/rfresh2/ZenithProxy) 的**个人插件集**：

- 单仓库维护，**每个插件是 `plugins-src/<plugin-id>/` 下的独立 Gradle 工程**；
- 不 fork / 不修改 ZenithProxy 本体，所有扩展都通过官方 `PluginAPI`（`@Plugin`、`Module`、`Command`）完成；
- 当前插件：`external-auth`（0.7.0，外置登录）、`raid-support`（0.1.0，袭击农场）、`food-restock`（0.1.0，食物补给）；
- 规划插件：暂无；袭击农场方案见 `docs/raid-farm.md`；
- 插件只支持 ZenithProxy 的 `java` 通道；native `linux` 通道不能加载外部 jar。

### 运行时与工具链

| 项 | 值 |
|---|---|
| ZenithProxy | 3.8.2（构建基线；Docker 镜像固定 3.8.2） |
| Minecraft | 26.3.0 |
| Java | 25（插件 class 版本必须匹配） |
| Gradle | 每个插件自带 wrapper（9.8.2） |
| 构建插件 | `zenithproxy.plugin.dev` 1.2.+ |
| 测试 | JUnit 5，不联网、不启动代理进程 |
| 配置格式 | JSON（Gson） |

---

## 2. 仓库布局与职责边界

```text
ZenithProxyPlugins/
├── AGENTS.md                    # 本文件
├── README.md                    # 用户入口：插件清单、构建、部署
├── DOCKER.md                    # 多插件 Docker 镜像使用说明
├── Dockerfile                   # 根镜像：编译三个插件 + 固定 ZenithProxy
├── docker/                      # entrypoint / launch_config / NOTICE
├── docker-compose.yml           # 持久化 volume + 环境变量示例
├── .env.example                 # Docker 环境变量模板
├── plugins-src/                 # 所有插件源码（新增插件只在这里加目录）
│   ├── external-auth/
│   │   ├── build.gradle.kts
│   │   ├── gradle.properties    # plugin_name / plugin_id / plugin_version / mc
│   │   ├── gradlew, gradle/wrapper/
│   │   ├── src/main/java/ltd/ws01/zenithproxy/...
│   │   ├── src/test/java/...
│   │   ├── docs/                # 插件自己的设计/使用文档
│   │   ├── examples/            # 配置模板
│   │   └── Dockerfile ...       # 可选的插件自包含镜像
│   ├── raid-support/
│   │   ├── build.gradle.kts
│   │   ├── gradle.properties
│   │   ├── src/main/java/ltd/ws01/zenithproxy/raid/...
│   │   ├── src/test/java/...
│   │   └── README.md
│   └── food-restock/
│       ├── build.gradle.kts
│       ├── gradle.properties
│       ├── src/main/java/ltd/ws01/zenithproxy/food/...
│       └── README.md
├── shared/                      # 多插件共用源码（编译进各插件 jar）
│   ├── src/main/java/ltd/ws01/zenithproxy/suite/config/
│   │   ├── PluginPaths.java     # config/<id>/ 路径约定
│   │   └── JsonConfigFile.java  # 原子读写 + WatchService 热重载
│   └── src/test/java/...
├── config/                      # 运行期配置：config/<plugin-id>/config.json
│   ├── external-auth/config.example.json
│   ├── raid-support/config.example.json
│   └── food-restock/config.example.json
├── plugins/                     # 运行期 jar（ZenithProxy 写死读取，git 忽略）
├── scripts/
│   ├── build-all.sh
│   └── install.sh
└── docs/
    ├── plugin-loading.md        # 插件加载/配置/热重载源码调研
    ├── config.md                # 配置与开关约定
    ├── repo-layout.md
    └── raid-farm.md             # 袭击农场方案（实现记录）
```

职责边界：

| 目录 | 只放什么 | 不放什么 |
|---|---|---|
| `plugins-src/` | 插件源码、构建脚本、测试、插件文档 | 运行期配置、jar 产物 |
| `shared/` | 无状态工具类；唯一例外是 `TaskCoordinator` 的租约单例 | 单插件业务逻辑、其他可变静态状态 |
| `config/` | 运行期配置、`config.example.json` | 真实密码/token 的入库 |
| `plugins/` | 最终 jar | 源码、目录嵌套的 jar |
| `docs/` | 仓库级文档 | 插件私有文档（放插件自己的 `docs/`） |

---

## 3. ZenithProxy 插件机制的硬约束

以下结论来自 ZenithProxy `3.8.2+26.3.0` 源码，详细推导见 [`docs/plugin-loading.md`](docs/plugin-loading.md)。

| 约束 | 事实 | 对开发的直接影响 |
|---|---|---|
| 插件目录不可配置 | `PluginManager.PLUGINS_PATH = Path.of("plugins")` | jar 必须放**工作目录**的 `plugins/`，相对 CWD |
| 不递归扫描 | 只处理 `plugins/` 本层 `*.jar` | `plugins/sub/a.jar` 不会被加载 |
| 元数据必需 | jar 内需 `zenithproxy.plugin.json` | 由 `zenithproxy.plugin.dev` 构建生成，勿手写 |
| `mcVersions` 必须匹配 | 与当前 `MC_VERSION`（`26.3.0`）比对 | 不匹配会被**静默跳过**，只留一行日志 |
| 全局插件开关 | 只有 `config.json` 的 `plugins.enabled` | 改完要重启；不要拿它当单插件开关 |
| 无单插件开关 API | 没有 unregister module/command | 插件始终加载；开关由业务逻辑在运行时判断 |
| 配置路径写死 | `registerConfig` → `plugins/config/<name>.json` | 想用根 `config/` 就必须自己读写配置 |
| 无配置热重载 | ZenithProxy 没有 `WatchService` | 直接改 JSON 默认不生效，需插件自己监听 |
| 共享类加载器 | 所有插件 jar 进入同一个 `SharedApplicationClassLoader` | 插件间可互相引用；同名类只加载一份 |
| 仅 java 通道 | native 镜像不能加载插件 | 构建/部署文档必须注明 |

**本仓库的应对方式：**

- 插件配置**不使用** `registerConfig`，由插件自己读写 `config/<plugin-id>/config.json`；
- 每个插件配置顶层带 `enabled`，由插件在动作发生处判断；
- 用 `JsonConfigFile` 的 `WatchService` 实现保存即热重载；
- 多个插件会争用 `Baritone` / `InventoryManager` 时，用 `suite/task/TaskCoordinator` 发租约；
- `external-auth` 的 codec 常驻，关闭时对每个 hello 包 passthrough，而不是卸载 codec。

---

## 4. 架构心智模型

### 4.1 仓库层

```text
plugins-src/<id>/build.gradle.kts
  └─ sourceSets 额外引入 ../../shared/src/main/java
       └─ 编译进本插件 jar（部署时仍是一个插件一个 jar）
```

因此：

- `shared/` 修改后必须**重建所有插件**（`scripts/build-all.sh`），否则不同 jar 内嵌的共享类版本会漂移；
- `shared/` 中**禁止可变静态状态**（单例、缓存、计数器），否则“由哪个 jar 的那份类提供”不可预测；
  唯一例外是 `suite/task/TaskCoordinator` 的跨插件租约单例，必须保持它只做租约、不带缓存；
- 插件之间不要互相 `compileOnly` 依赖；需要共享就放 `shared/`。

### 4.2 external-auth 运行时链路

```text
ZenithProxy 启动
  → ProxyLaunchWrapper 扫描 plugins/*.jar
    → ExternalAuthPlugin.onLoad(PluginAPI)
      1. ExternalAuthConfigStore：迁移旧路径、读取/生成 config/external-auth/config.json
      2. AuthSessionManager：环境变量覆盖层、token 缓存、认证状态
      3. registerModule(ExternalAuthModule)：注册 LOGIN 阶段 client codec（priority 10）
      4. registerCommand(ExternalAuthCommand)：extauth ...
      5. CONFIG_STORE.watch(...)：文件热重载
      6. applyStartupIdentity()：把 CONFIG.authentication 对齐成外置账号
      7. restorePersistedToken()：有缓存则跳过 authenticate
      8. warmUpAsync()：后台预热，提前暴露配置/网络问题
```

登录时：

```text
目标服 ClientboundHelloPacket
  → ExternalAuthHelloHandler
      ├─ !auth.isActive() → 原样返回（passthrough，走 ZenithProxy 内置认证）
      └─ active → 生成 AES key → 外部 authenticate + join
                → ServerboundKeyPacket + enableEncryption
                → return null 短路内置 Mojang 流程
```

关键点：

- **codec 必须常驻**：`ExternalAuthModule.enabledSetting()` 恒为 `true`；不要在 `enabled=false` 时卸载模块，
  否则 `extauth on` 无法运行期恢复；
- **每次 hello 都重新 join**：AES secret / serverId 每次连接都变，不能只 join 一次；
- **outbound hello 会改写用户名**：`HelloNameOverrideHandler` 保证目标服 `hasJoined` 查的是真实角色名；
- **关闭时恢复身份**：`extauth off` 会把 `accountType` / `username` / `offlineUUID` 恢复成插件接管前的快照，
  否则会留下 `OFFLINE` + 外置角色名，内置认证也登不上。

### 4.3 配置 / 开关 / 热重载

```text
config/<plugin-id>/config.json
{
  "enabled": true,
  ...
}
```

- 路径约定由 `PluginPaths` 统一（`config` 根可用 `ZP_PLUGIN_CONFIG_DIR` 覆盖，相对工作目录）；
- 首次启动自动创建目录与默认配置；
- 保存走 `JsonConfigFile.save()`：临时文件 + 原子 move + `0600`；
- 监听 `config.json` 的 `CREATE` / `MODIFY`，去抖 200 ms；
- 非法 JSON / 不可用配置 → 告警并**保留上一份可用配置**；
- 插件自己写入的字节会被监听器忽略，避免自触发循环；
- `external-auth` 的旧路径 `plugins/config/external-auth*.json` 会在首次加载时**复制**到新位置；
  旧文件保留，便于回滚；
- 环境变量 `ZP_EXT_AUTH_*` 优先级高于 JSON，且**不写回** JSON。

---

## 5. 代码规范

### 5.1 通用

- Java 25；缩进 4 空格；行宽尽量 ≤ 120；
- 包名沿用 `ltd.ws01.zenithproxy` / `ltd.ws01.zenithproxy.<plugin>`；
- 类的职责单一；配置、认证、网络 handler、命令、模块分开；
- 新增依赖前先确认 ZenithProxy 运行时已提供（Gson、Adventure、SLF4J、Netty、MCProtocolLib 等），
  不要为了小功能引入新的第三方库；
- 不修改 ZenithProxy 本体，不复制其内部实现到插件里（除非是公开 API 的薄封装）。

### 5.2 命名

| 元素 | 规范 | 示例 |
|---|---|---|
| 插件 id | 小写、连字符，匹配 `[a-z][a-z0-9-_]{0,63}` | `external-auth`、`raid-support` |
| 插件主类 | `<Name>Plugin` | `ExternalAuthPlugin` |
| 配置类 | `<Name>Config` | `ExternalAuthConfig` |
| 配置存储 | `<Name>ConfigStore` | `ExternalAuthConfigStore` |
| 模块 | `<Name>Module` | `ExternalAuthModule` |
| 命令 | `<Name>Command` | `ExternalAuthCommand` |
| 网络 handler | `<Name>Handler` | `ExternalAuthHelloHandler` |
| 常量 | `UPPER_SNAKE_CASE` | `PASSWORD_ENV` |
| 方法 / 字段 | `camelCase` | `applyStartupIdentity()` |

### 5.3 注释与日志

- 关键类/方法写 Javadoc，解释**为什么**而不是重复代码做了什么；
- 涉及协议、线程、认证顺序的代码必须写清楚约束；
- 日志使用 `ComponentLogger`（`PluginAPI.getLogger()`），不要 `System.out`；
- **禁止**日志打印密码、accessToken、clientToken、完整配置对象；
- 认证失败要区分“配置错误 / 服务端拒绝 / 网络不可达”，不要把堆栈刷成“插件崩了”。

### 5.4 配置与文件

- 配置类字段只用基础类型 / 简单 POJO，便于 Gson 序列化；
- 保存必须原子写，并尽量设 `0600`（配置可能含密码）；
- 读配置失败不能阻止插件加载：用内存默认值继续，等用户修复文件后热重载；
- 配置字段改名/删字段要考虑旧文件兼容；破坏性变更要写迁移逻辑或版本号。

### 5.5 测试

- JUnit 5；测试放在 `src/test/java`，`shared` 的测试通过 `sourceSets` 一起执行；
- 单元测试不联网、不启动代理进程；
- 配置读写用 `@TempDir`，不要污染仓库；
- 修 bug 时优先补一个能复现的测试；
- 涉及线程/监听的测试用 `CountDownLatch` + 超时，避免无限等待。

---

## 6. 新增插件：标准步骤

1. **建目录**：`plugins-src/<plugin-id>/`；
2. **复制骨架**：从 `plugins-src/external-auth/` 复制 `gradlew`、`gradle/wrapper/`、`build.gradle.kts`、`settings.gradle.kts`；
3. **改 `gradle.properties`**：
   ```properties
   plugin_version=0.1.0
   plugin_name=MyPlugin
   plugin_id=my-plugin
   mc=26.3.0
   maven_group=ltd.ws01.zenithproxy
   ```
4. **保留 shared 源集**：
   ```kotlin
   sourceSets {
       main { java.srcDir(file("../../shared/src/main/java")) }
       test { java.srcDir(file("../../shared/src/test/java")) }
   }
   ```
5. **写入口类**：`@Plugin(id = BuildConstants.PLUGIN_ID, version = BuildConstants.VERSION, mcVersions = {BuildConstants.MC_VERSION})`；
6. **配置**：
   - 用 `PluginPaths.configFile(<id>)` + `JsonConfigFile<T>`；
   - 配置类顶层 `public boolean enabled = true;`；
   - 首次启动 `loadOrCreate` 生成默认文件；
   - `watch` 回调里先校验再 `copyInto` 稳定实例；
7. **注册模块 / 命令**：始终注册；`enabled=false` 时在动作处判断或 `module.syncEnabledFromConfig()`；
8. **命令**：至少提供 `status` / `on` / `off` / `reload`，命名与现有插件保持一致；
9. **配置模板**：`config/<plugin-id>/config.example.json`（可入库），真实 `config.json` 不入库；
10. **测试**：配置读写、开关、关键状态机；不联网；
11. **文档**：插件自己的 `README.md` + `docs/`；在根 `README.md` 插件表登记；
12. **构建验证**：`scripts/build-all.sh`、`scripts/install.sh`、本地 `./gradlew run`。

### 新插件检查清单

- [ ] `plugin_id` 与目录名、`@Plugin.id`、`config/<id>/` 完全一致
- [ ] `mc` 与 `@Plugin(mcVersions=...)` 一致（当前 `26.3.0`）
- [ ] `shared` 源集路径是 `../../shared/...`
- [ ] 配置路径走 `PluginPaths`，没有写死 `plugins/config`
- [ ] 配置有 `enabled`，且关闭时行为可逆/可解释
- [ ] 命令注册成功，`status/on/off/reload` 可用
- [ ] 配置文件保存是原子写、0600
- [ ] `config.example.json` 已提供，真实配置被 `.gitignore` 覆盖
- [ ] 单元测试通过，且不依赖网络
- [ ] 根 README 插件表与 `scripts/build-all.sh` 能发现新插件
- [ ] 若使用 Docker，构建上下文是插件目录（`plugins-src/<id>/`）

---

## 7. 修改 external-auth 的专项规则

`external-auth` 在登录关键路径上，改动必须保守：

1. **不要改变 `onLoad` 的顺序**：配置 → 会话 → 模块/命令 → 监听 → 身份 → token → 预热；
2. **身份必须在第一次 `logIn()` 前对齐**（`applyStartupIdentity`），否则本次登录用旧名字/UUID；
3. **codec priority 保持 10**，并保持 LOGIN 阶段的 inbound/outbound 两个 handler；
4. **不要给 `ExternalAuthModule.enabledSetting()` 接配置开关**：模块必须常驻；
5. **`extauth off` 必须恢复身份快照**；只关闭接管、不删 token；
6. **只有凭证字段变化才丢弃 token**（apiBaseUrl / username / password / clientToken / 代理 / persistToken）；
   单纯改 `enabled` 或日志开关不应让用户重新认证；
7. **配置预检失败时不要覆盖当前配置**：抛出错误，保留上一份可用值；
8. **保留旧路径迁移**：`plugins/config/external-auth.json` / `-token.json` → `config/external-auth/`；
9. **命令语义保持**：`status` 不发网络请求；`test`/`refresh` 异步；`reload` 是文件监听的兜底；
10. **改动后必须验证**：
    - `./gradlew test`
    - `./gradlew run` 日志出现 `Found Plugin` / `Loading Plugin` / codec 注册
    - 文件热重载、`extauth off/on` 至少手工各跑一次

---

## 8. 构建、测试、本地运行

### 8.1 构建

```bash
# 全部插件（推荐；会重建所有，确保 shared 一致）
scripts/build-all.sh

# 单个插件
cd plugins-src/external-auth
./gradlew build
```

- 默认 `GRADLE_USER_HOME=<repo>/.gradle-home`，不写 `~/.gradle`；
- 产物：`plugins-src/<id>/build/libs/<plugin_name>-<version>.jar`；
- 改了 `shared/` 必须跑 `scripts/build-all.sh`。

### 8.2 测试

```bash
cd plugins-src/external-auth
./gradlew test
# 强制重跑（避免 build cache 假通过）
./gradlew test --rerun-tasks
```

### 8.3 本地运行

```bash
cd plugins-src/external-auth
./gradlew run
```

- `run` 会生成 `run/`，并把插件 jar 复制为 `run/plugins/plugin.jar`；
- 插件配置在 `run/config/external-auth/config.json`；
- 预期日志：
  ```
  [Plugin] Found Plugin: id: external-auth
  [Plugin] Loading Plugin: external-auth
  [Module] [ExternalAuthModule] client codec 'external-auth' registered ...
  [Plugin.external-auth] ZenithProxyExternalAuth loaded. config: ... (hot reload on)
  ```
- `run/` 是本地调试目录，已被 git 忽略，不要提交。

### 8.4 安装到工作目录

```bash
scripts/install.sh /path/to/zenithproxy-workdir
```

只复制 jar 到目标 `plugins/`，不碰目标 `config.json`、`config/`、日志。

---

## 9. 配置与安全

- 真实配置：`config/<plugin-id>/config.json`；token：`config/<plugin-id>/token.json`；
- 二者已在根 `.gitignore` 排除；**绝对不要** `git add -f`；
- 只提交 `config.example.json`；
- 配置/ token 权限尽量 `0600`；日志只打印路径和“来源”（config / env），不打印值；
- 密码优先用环境变量 `ZP_EXT_AUTH_PASSWORD`；
- 新增环境变量时：
  - 命名 `ZP_<PLUGIN>_<FIELD>`；
  - 非空才覆盖，空字符串视为未设置；
  - 不把环境变量写回 JSON；
  - 在 `status` 的 `Env Overrides` 里体现。

---

## 10. Git 工作流（重要）

**默认不提交、不推送。**

- 完成改动后，先汇报 `git diff` / 测试结果，等用户明确说“提交”再 `git commit`；
- 用户没有明确要求时，**不要** `git push`、不要开 PR、不要打 tag；
- 不要 `git commit --amend` 已推送的提交，不要 `rebase` / `force-push` 共享分支；
- 提交前必须：
  1. `git status` 确认没有 `config/*/config.json`、`token.json`、`*.jar`、`run/`、`build/`；
  2. `git diff --check`；
  3. 跑相关插件的 `./gradlew test` 与 `scripts/build-all.sh`；
- 提交信息用中文或英文均可，建议：
  ```
  feat(external-auth): 简短说明
  fix(shared): 简短说明
  docs: 简短说明
  ```
- 一个提交只做一件事；不要把重构、格式化、功能混在一起。

---

## 11. 常见陷阱

1. **把 jar 放进子目录**：`plugins/foo/bar.jar` 不会被扫描，必须在 `plugins/` 本层。
2. **`mcVersions` 不匹配**：升级 MC 后只改 `gradle.properties` 不改 `@Plugin`（或反之），插件会被静默跳过。
3. **用 `registerConfig` 又想要 `config/`**：路径写死 `plugins/config/`，做不到；用 `JsonConfigFile`。
4. **以为改 JSON 会自动生效**：ZenithProxy 本体没有文件监听；只有实现了 watcher 的插件才会。
5. **拿 `plugins.enabled` 当单插件开关**：它只在启动时判断，改完要重启。
6. **想 unregister 模块/命令**：没有这个 API；开关靠 `enabled` 判断，不要动态卸载。
7. **改 `shared` 只构建一个插件**：其他插件 jar 里还是旧代码；必须 `build-all.sh`。
8. **在 `shared` 放静态可变状态**：多个 jar 同名类只加载一份，行为不可预测。
9. **提交了真实配置**：`config.json` 可能含密码，`token.json` 是 bearer token；提交前必须检查。
10. **token 失效过度**：只在凭证字段变化时 `invalidate()`；单纯开关/日志字段变化不要清 token。
11. **关闭插件不恢复身份**：`extauth off` 必须恢复接管前的 `authentication` 快照。
12. **监听器自触发**：`JsonConfigFile` 用“最近写入字节”忽略自己的写事件；新增写入路径时不要绕过它。
13. **Docker 构建上下文弄错**：根镜像在仓库根 `Dockerfile`，上下文必须是仓库根；`plugins-src/external-auth/` 的旧镜像上下文才是插件目录。
14. **`plugins/README.md` 被误删**：`plugins/` 只忽略 jar，README 是跟踪文件。
15. **在 `~/.gradle` 只读环境构建失败**：用仓库内 `.gradle-home`（脚本已默认）。

---

## 12. 关键文件速查

| 目的 | 文件 |
|---|---|
| 插件加载/配置/热重载源码结论 | `docs/plugin-loading.md` |
| 配置与开关约定 | `docs/config.md` |
| 跨插件抢占/恢复设计 | `docs/task-coordination.md` |
| 仓库结构与新增插件 | `docs/repo-layout.md` |
| 袭击农场方案（已实现） | `docs/raid-farm.md` |
| 外置登录使用说明 | `plugins-src/external-auth/README.md` |
| 外置登录设计 | `plugins-src/external-auth/docs/design.md` |
| 插件入口 | `plugins-src/external-auth/src/main/java/ltd/ws01/zenithproxy/ExternalAuthPlugin.java` |
| 认证会话 / token / 身份 | `.../auth/AuthSessionManager.java`、`.../auth/TokenStore.java` |
| 配置读写 / 迁移 / 监听 | `.../ExternalAuthConfigStore.java`、`.../ExternalAuthConfigLoader.java` |
| LOGIN codec | `.../module/ExternalAuthModule.java`、`.../network/*.java` |
| 命令 | `.../command/ExternalAuthCommand.java` |
| 配置路径约定 | `shared/src/main/java/ltd/ws01/zenithproxy/suite/config/PluginPaths.java` |
| 原子读写 + 热重载 | `shared/src/main/java/ltd/ws01/zenithproxy/suite/config/JsonConfigFile.java` |
| 配置模板 | `config/external-auth/config.example.json`、`config/raid-support/config.example.json`、`config/food-restock/config.example.json` |
| 袭击农场入口/配置/模块/命令 | `plugins-src/raid-support/src/main/java/ltd/ws01/zenithproxy/raid/` |
| 食物补给入口/配置/模块/命令 | `plugins-src/food-restock/src/main/java/ltd/ws01/zenithproxy/food/` |
| 跨插件租约 / 原生背包模块暂停 | `shared/src/main/java/ltd/ws01/zenithproxy/suite/task/TaskCoordinator.java`、`.../suite/inventory/NativeInventoryModules.java` |
| 构建 / 安装 | `scripts/build-all.sh`、`scripts/install.sh` |
| Docker 镜像 | `Dockerfile`、`docker/entrypoint.sh`、`docker-compose.yml`、`DOCKER.md` |
| 插件构建配置 | `plugins-src/external-auth/build.gradle.kts`、`plugins-src/raid-support/build.gradle.kts`、`plugins-src/food-restock/build.gradle.kts` |

---

## 13. 交付前自查清单

- [ ] 没有修改 ZenithProxy 本体；只通过 `PluginAPI` 扩展
- [ ] 新增/修改的配置路径符合 `config/<plugin-id>/config.json`
- [ ] `enabled=false` 时行为明确、可逆、有日志
- [ ] 配置文件原子写、权限尽量 0600，未提交真实配置/token
- [ ] 热重载：合法配置生效、非法配置被拒绝且保留旧值
- [ ] `./gradlew test` 通过（必要时 `--rerun-tasks`）
- [ ] `scripts/build-all.sh` 通过
- [ ] `./gradlew run` 能看到 `Loading Plugin` 与 codec 注册日志
- [ ] 命令 `status/on/off/reload` 至少手工验证一次
- [ ] 文档、根 README 插件表、`config.example.json` 已同步
- [ ] `git status` 没有意外文件；**未提交、未推送**（除非用户明确要求）
