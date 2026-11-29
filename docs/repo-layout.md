# 仓库结构与构建方式

## 1. 为什么是「单仓库 + 每插件独立 Gradle 工程」

| 方案 | 结论 |
|---|---|
| 每插件一个仓库 | 版本、wrapper、CI、README 重复 N 份；升级 MC 要开 N 个 PR |
| 单仓库 + Gradle 多模块 | `zenithproxy.plugin.dev` 按**单项目**设计（`runDirectory` / `buildConstants`），多项目下 `run` 任务和产物路径要自己调，未验证，容易浪费时间 |
| **单仓库 + 每插件独立工程** | 每个子目录都像官方模板一样独立构建，零兼容风险；仍是一个仓库 |

本仓库选第三种。

## 2. 目录

```text
ZenithProxyPlugins/
├── plugins-src/                   # 所有插件源码（根目录不逐个堆插件）
│   ├── external-auth/             # 插件：独立 Gradle 工程
│   │   ├── build.gradle.kts       # 引入 ../../shared 源码
│   │   ├── gradle.properties      # plugin_name / plugin_id / plugin_version / mc
│   │   ├── gradlew, gradle/wrapper/  # 每个插件自带（约 60 KB）
│   │   ├── src/main/java/ltd/ws01/...
│   │   ├── src/test/java/...
│   │   ├── docs/                  # 插件自己的文档
│   │   └── Dockerfile ...         # 插件自己的容器化文件（可选）
│   ├── raid-support/              # 插件：袭击农场
│   │   ├── build.gradle.kts
│   │   ├── gradle.properties
│   │   └── src/main/java/ltd/ws01/zenithproxy/raid/...
│   └── food-restock/              # 插件：食物补给
│       ├── build.gradle.kts
│       ├── gradle.properties
│       └── src/main/java/ltd/ws01/zenithproxy/food/...
├── shared/
│   └── src/main/java/ltd/ws01/zenithproxy/suite/config/
│       ├── PluginPaths.java       # config/<id>/ 路径
│       └── JsonConfigFile.java    # 原子读写 + WatchService
├── config/                        # 运行期配置（一个插件一个子目录）
├── plugins/                       # 运行期 jar（git 忽略）
├── scripts/
│   ├── build-all.sh
│   └── install.sh
└── docs/
```

## 3. `shared/` 怎么工作

每个插件的 `build.gradle.kts` 都加了：

```kotlin
sourceSets {
    main { java.srcDir(file("../../shared/src/main/java")) }
    test { java.srcDir(file("../../shared/src/test/java")) }
}
```

即：**共享源码在构建时编译进每个插件 jar**。

优点：

- 部署仍然是一个插件一个 jar，不需要额外安装 `shared.jar`；
- 不依赖发布 maven / `includeBuild`，离线也能构建；
- 每个插件单独 `./gradlew build` 就能自包含。

代价：

- 同一份 `shared` 代码会出现在多个 jar 里。ZenithProxy 把所有插件 jar 放进同一个
  `SharedApplicationClassLoader`，同名类只会加载一份，**所以运行期不会冲突**；
- 修改 `shared/` 后必须**重建所有插件**，否则不同 jar 里的同名类版本会漂移。
  `scripts/build-all.sh` 就是为此存在的；
- `shared` 里不要放可变静态状态（单例、缓存），否则「由哪个 jar 的那份类提供」
  会变得不可预测。当前只有无状态的工具类。

## 4. 构建

```bash
scripts/build-all.sh                 # 所有插件
scripts/build-all.sh --offline       # 透传 Gradle 参数
cd plugins-src/external-auth && ./gradlew build  # 单个
```

脚本默认：

```bash
export GRADLE_USER_HOME="$ROOT/.gradle-home"
```

这样不会写 `~/.gradle`，适合只读家目录 / 容器 / CI。

产物：

```text
plugins-src/<plugin>/build/libs/<plugin_name>-<plugin_version>.jar
```

## 5. 安装

```bash
scripts/install.sh /path/to/zenithproxy-workdir
```

脚本会：

1. 构建所有插件（如果还没有 jar）；
2. 把每个 `build/libs/*.jar` 复制到目标 `plugins/`；
3. 不删除目标目录里已有的其他 jar（避免误删）。

安装后的目录布局见根 [README](../README.md#部署)。

## 6. 版本与发布约定

| 项 | 约定 |
|---|---|
| 插件版本 | 各插件 `gradle.properties` 的 `plugin_version`，语义化 |
| Git tag | `<plugin-id>-v<version>`，例如 `external-auth-v0.7.0` |
| jar 名 | 由 `plugin_name` 决定，例如 `ZenithProxyExternalAuth-0.7.0.jar` |
| MC 版本 | `gradle.properties` 的 `mc` 与 `@Plugin(mcVersions=...)` 必须一致 |
| 发布 | Release 附 jar + 一句「适配 MC / 是否需要重启」 |

升级 ZenithProxy 的检查清单：

1. `com.zenith:ZenithProxy:<新版本>-SNAPSHOT` 已发布；
2. 各插件 `gradle.properties` 改 `mc`；
3. `@Plugin(mcVersions = BuildConstants.MC_VERSION)` 不用手改（由 `mc` 生成）；
4. `scripts/build-all.sh`；
5. 本地 `./gradlew run` 看日志有 `Loading Plugin`、没有 `incompatible MC version`；
6. 打 tag、发 Release、替换线上 jar、重启。

## 7. 什么时候该拆仓库

| 场景 | 拆？ |
|---|---|
| 要单独开源 / 给别人用 / 上架 | 拆 |
| 绑定不同 MC 版本线 | 拆 |
| 有独立维护者 / 发布节奏 | 拆 |
| 只是功能不同、想分开看 | 不拆 |
