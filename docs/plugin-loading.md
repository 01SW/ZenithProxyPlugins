# ZenithProxy 插件加载、配置与运行时开关

> 结论均来自 ZenithProxy 源码 **`3.8.2+26.3.0`**（tag，对应 MC 26.3.0）。
> 引用格式：`文件:行号`。源码路径均相对于 ZenithProxy 仓库根目录。

---

## 0. 一页结论

| 问题 | 结论 |
|---|---|
| 插件必须放 `plugins/` 吗？ | **是**。路径写死为 `Path.of("plugins")`，相对**进程工作目录**，没有配置项/系统属性可改。 |
| 能放子目录吗？ | **不能**。只扫描 `plugins/` 本层的 `*.jar`，不递归。 |
| 插件配置必须在 `plugins/config/` 吗？ | **用 `registerConfig` 时是**：路径写死 `plugins/config/<fileName>.<ext>`，不能改目录。 |
| 插件能自己选配置路径吗？ | **能**。不用 `registerConfig`，插件自己读写任意路径即可（本仓库用 `config/<id>/config.json`）。 |
| 有「单个插件」的开关吗？ | **没有**。只有全局 `plugins.enabled`，且要重启。单插件开关必须由插件自己实现。 |
| 运行期能改配置吗？ | **能，但分两种**：<br>① 命令改内存值 —— 立即生效，退出时保存；<br>② 直接改 JSON —— ZenithProxy **不监听**，需重启或插件自己实现 reload。 |
| 插件 jar 的类怎么加载？ | 启动器把 `plugins/*.jar` 全部加进一个 `SharedApplicationClassLoader`；插件之间、插件与代理之间共享类空间。 |
| 支持 mixin 吗？ | 支持。`@Plugin(mixins=...)` + 启动器里的 ClassTransform。不声明 mixin 的普通插件不需要关心。 |

---

## 1. 插件发现：只有 `plugins/` 本层

`PluginManager` 里是常量：

```java
// src/main/java/com/zenith/plugin/PluginManager.java:37
public static final Path PLUGINS_PATH = Path.of("plugins");
```

`PluginDiscovery` 扫描时只取**普通文件**且文件名以 `.jar` 结尾，**不递归**：

```java
// src/main/java/com/zenith/plugin/PluginDiscovery.java:97-118
try (var paths = Files.newDirectoryStream(
    pluginsPath,
    path -> Files.isRegularFile(path) && path.getFileName().toString().endsWith(".jar")
)) { ... }
```

由此可得：

- `<工作目录>/plugins/A.jar` ✅
- `<工作目录>/plugins/sub/A.jar` ❌（不会被发现）
- `<工作目录>/plugins/A.jar.bak` ❌（后缀不是 `.jar`）
- 工作目录不是仓库根也没关系，`plugins/` 永远相对进程 CWD；本仓库的 `config/` 同理。

jar 内必须有 `zenithproxy.plugin.json`（旧名 `plugin.json` 仍兼容但会告警），
由 [`zenithproxy.plugin.dev`](https://maven.2b2t.vc/releases) Gradle 插件在构建时生成。
`mcVersions` 与当前 `MC_VERSION` 不匹配的 jar 会被跳过，日志里是
`Skipping plugin ...: incompatible MC version`。

同一 id 出现多个 jar 时，`PluginDiscovery.select()` 保留版本号更高的那个。

---

## 2. 类加载：所有插件共享一个类加载器

启动入口是 `com.zenith.ProxyLaunchWrapper`（`build.gradle.kts:151`）：

```java
// src/main/java/com/zenith/ProxyLaunchWrapper.java:32-45
List<DiscoveredPlugin> plugins = pluginsEnabled()
    ? PluginDiscovery.discover(Path.of("plugins"), parent, minecraftVersion(parent), ...)
    : Collections.emptyList();
var urls = new LinkedHashSet<URL>();
for (var entry : System.getProperty("java.class.path").split(File.pathSeparator)) { ... }
for (var plugin : plugins) {
    urls.add(plugin.path().toAbsolutePath().toUri().toURL());
}
var loader = new SharedApplicationClassLoader(urls.toArray(URL[]::new), parent);
```

含义：

- 所有插件 jar 都在**同一个** `SharedApplicationClassLoader` 里；
- 插件 A 可以引用插件 B jar 里的类（只要 B 也在 `plugins/`）；
- 同名类只加载一次，**先出现在 classpath 里的那份生效**；
- 因此多个插件各自打包一份同名工具类时，运行期实际共用其中一份。
  本仓库的 `shared/` 就是利用这一点：同一份源码编译进每个插件，构建时一起升级。

如果从旧入口 `com.zenith.Proxy.main` 启动（native/legacy），每个 jar 会各自有
`URLClassLoader`，插件之间不共享类；本仓库不依赖跨插件类，所以两种模式都能用。

---

## 3. 配置路径：`registerConfig` 固定 `plugins/config`

`PluginAPI` 的注释写得很明确：

```java
// src/main/java/com/zenith/plugin/api/PluginAPI.java:10-16
/**
 * @param fileName The name of the file to save and load. Example: "example-config"
 *                 would have its config at: "plugins/config/example-config.json"
 */
<T> T registerConfig(String fileName, Class<T> configClass);
```

实现里路径也是拼死的：

```java
// src/main/java/com/zenith/plugin/PluginManager.java:346-348
private File resolveConfigFile(String fileName, String fileExtension) {
    return PLUGINS_PATH.resolve("config").resolve(fileName + "." + fileExtension).toFile();
}
```

`registerConfig(fileName, clazz, serializer)` 的第三个参数是 `ConfigSerializer`，
只负责**格式**（GSON / NBT / YAML / TOML）和文件扩展名，**不能改目录**。

### 3.1 想用 `config/<id>/config.json` 怎么办

两种做法：

| 做法 | 结果 | 代价 |
|---|---|---|
| 继续用 `registerConfig` | 配置在 `plugins/config/<id>.json` | 与「所有插件配置集中在 `config/`」冲突 |
| 不用 `registerConfig`，插件自己读写 | 想去哪去哪（本仓库选 `config/<id>/config.json`） | 插件要自己做：建目录、默认值、原子写、权限、热重载、保存 |

**本仓库选后者。** 具体实现见：
- `shared/src/main/java/ltd/ws01/zenithproxy/suite/config/PluginPaths.java`
- `shared/src/main/java/ltd/ws01/zenithproxy/suite/config/JsonConfigFile.java`

副作用：ZenithProxy 退出时的 `PLUGIN_MANAGER.saveConfigs(...)` 不会保存这份配置
（它只认识 `registerConfig` 注册过的实例）。所以插件必须在**每次修改后立即保存**，
本仓库的 `JsonConfigFile.save()` 用「临时文件 + 原子 move + 0600」实现。

---

## 4. 开关：只有全局，没有单插件

### 4.1 全局开关

`config.json` 里：

```json
{ "plugins": { "enabled": true } }
```

启动时读一次：

```java
// src/main/java/com/zenith/Proxy.java:200
if (CONFIG.plugins.enabled) PLUGIN_MANAGER.initialize();
```

运行期命令 `.plugins on/off` 只改内存值，并明确提示：

```java
// src/main/java/com/zenith/command/impl/PluginsCommand.java:64-68
CONFIG.plugins.enabled = getToggle(c, "toggle");
...
.description(appendWarningToDescription("Restart ZenithProxy for changes to take effect: `restart`"))
```

所以全局开关**不适合**作为日常的单插件开关。

### 4.2 单插件开关

`PluginManager` 里没有 enable/disable 插件实例的 API；`PluginBootstrap.disabledIds`
只用于「mixin 转换器不可用」时的降级（`PluginManager.java:190-200`），不是给用户用的。

可行做法（本仓库采用）：

1. 插件**始终加载**，模块/命令**始终注册**（ZenithProxy 没有 unregister API，注册了撤不掉）；
2. 配置里放 `enabled`；
3. 在真正执行动作的地方检查 `enabled`，或在配置变化时调用
   `module.syncEnabledFromConfig()` / `module.setEnabled(...)`（`Module.java:129-131`）；
4. 用一个命令 + 文件监听修改 `enabled`，实现运行期开关。

对「拦截数据包」型插件（如 external-auth），最稳的是 **codec 常驻 + 每个包检查开关**：
codec 一旦撤掉，重新开启就得重启；常驻则只做 passthrough，代价可以忽略。

---

## 5. 运行期修改配置：两种语义

### 5.1 命令改内存（ZenithProxy 本体的做法）

所有内置模块命令（`.killAura on`、`.autoOmen mode ...`）都是直接改 `CONFIG` 对象的字段，
模块在下一次 tick 读到的就是新值，所以**立即生效**。
保存发生在退出时：

```java
// src/main/java/com/zenith/Globals.java:179-186
public static void saveConfigAsync() {
    Thread.ofVirtual().name("Async Config Save").start(Globals::saveConfig);
}
public static void saveConfig() {
    saveConfig(CONFIG_FILE, CONFIG, DefaultGsonConfigSerializer.INSTANCE);
    PLUGIN_MANAGER.saveConfigs(Globals::saveConfig);
}
```

### 5.2 直接改 JSON（默认不生效）

ZenithProxy **没有** `WatchService` / 文件监听（全仓库搜索 `WatchService` 无结果）。
`config.json` 和 `registerConfig` 的插件配置都是启动时读一次。
直接编辑文件后必须：

- 重启；或
- 执行插件/本体提供的 reload 命令（如果有）；或
- 由插件自己监听文件。

本仓库的插件选择「自己监听」：保存文件后 0.2–0.5 秒自动重载，
同时保留命令式 reload 作为兜底。

---

## 6. 本仓库的落地约定

```text
<工作目录>/
├── config.json                     # ZenithProxy 本体（zenith.config.file 可改，默认这个）
├── plugins/                        # 只能这里，不能再改
│   └── ZenithProxyExternalAuth-0.7.0.jar
└── config/                         # 本仓库约定（插件自己读写）
    └── external-auth/
        ├── config.json             # enabled + 认证参数
        └── token.json              # 可选 token 缓存
```

- `config` 根目录可用环境变量 `ZP_PLUGIN_CONFIG_DIR` 整体覆盖（便于容器/测试）；
- 每个插件的配置改动 → `JsonConfigFile.save()` 原子落盘 → 监听线程重载；
- 文件里写错 JSON → 监听线程拒绝本次变更并告警，**保留上一份可用配置**；
- 插件命令（如 `extauth on/off`）改内存后**立即保存**，不依赖退出时统一保存。

---

## 7. 升级 ZenithProxy 时要注意

1. `mcVersions` 必须等于新版本的 `MC_VERSION`（来自 jar 内 `zenith_mc_version.txt`），
   否则插件会被**静默跳过**（只在日志里一行）；
2. `gradle.properties` 的 `mc` 与 `@Plugin(mcVersions=...)` 必须一致；
3. `com.zenith:ZenithProxy:<mc>-SNAPSHOT` 坐标随版本变，必须同步改；
4. 升级后先看启动日志有没有 `Found Plugin` / `Loading Plugin`，再看
   `incompatible MC version`；
5. 类加载/API 变化主要看 `PluginAPI`、`Module`、`Command` 三个包，本仓库的插件只依赖这些。

---

## 8. 源码索引

| 事实 | 位置（3.8.2+26.3.0） |
|---|---|
| 插件目录常量 | `src/main/java/com/zenith/plugin/PluginManager.java:37` |
| 只扫描本层 jar | `src/main/java/com/zenith/plugin/PluginDiscovery.java:97-118` |
| 插件元数据 / 版本兼容 | `src/main/java/com/zenith/plugin/PluginDiscovery.java:145-170` |
| 同 id 选高版本 | `src/main/java/com/zenith/plugin/PluginDiscovery.java:173-195` |
| 全部 jar 进共享类加载器 | `src/main/java/com/zenith/ProxyLaunchWrapper.java:32-45` |
| 全局开关启动时判断 | `src/main/java/com/zenith/Proxy.java:200` |
| `.plugins on/off` 需重启 | `src/main/java/com/zenith/command/impl/PluginsCommand.java:64-68` |
| `registerConfig` 路径 | `src/main/java/com/zenith/plugin/PluginManager.java:302-348` |
| 本体配置路径 | `src/main/java/com/zenith/Globals.java:67` |
| 配置保存 | `src/main/java/com/zenith/Globals.java:179-186` |
| 模块注册即 sync | `src/main/java/com/zenith/module/ModuleManager.java:66-71` |
| `Module#syncEnabledFromConfig` | `src/main/java/com/zenith/module/api/Module.java:129-131` |
